package app.mealsy.data.repo

import app.mealsy.data.api.DailyPlanViewDto
import app.mealsy.data.api.HabitHeatmapResponseDto
import app.mealsy.data.api.HabitLogUpsertRequestDto
import app.mealsy.data.api.MealsyApi
import app.mealsy.data.api.RoutineCreateRequestDto
import app.mealsy.data.api.RoutineUpdateRequestDto
import app.mealsy.data.api.RoutineViewDto
import app.mealsy.data.api.toCreateRequestDto
import app.mealsy.data.api.toDomain
import app.mealsy.data.api.toDto
import app.mealsy.data.api.toUpdateRequestDto
import app.mealsy.data.local.HabitCacheStore
import app.mealsy.domain.DailyPlan
import app.mealsy.domain.DailyPlanItem
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitDraft
import app.mealsy.domain.HabitHeatmap
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.HabitUpdateDraft
import app.mealsy.domain.Routine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stale-while-revalidate repository for `/habits` and `/routines` endpoints.
 *
 * Keeps an in-memory [StateFlow] snapshot for 0ms tab switches backed by
 * [HabitCacheStore] (Room) across cold restarts. Check-offs, skips, and pauses
 * apply optimistically to both the daily plan and consistency heatmaps and
 * roll back cleanly if the backend request fails.
 */
@Singleton
class HabitsRepository
    @Inject
    constructor(
        private val api: MealsyApi,
        private val cacheStore: HabitCacheStore,
        private val json: Json,
    ) {
        private val _plansByDate = MutableStateFlow<Map<String, DailyPlan>>(emptyMap())

        /** Cached daily plans keyed by ISO date (`YYYY-MM-DD`). */
        val plansByDate: StateFlow<Map<String, DailyPlan>> = _plansByDate.asStateFlow()

        private val _heatmaps = MutableStateFlow<List<HabitHeatmap>?>(null)

        /** Cached active habit heatmaps, or `null` before the first load. */
        val heatmaps: StateFlow<List<HabitHeatmap>?> = _heatmaps.asStateFlow()

        private val _routines = MutableStateFlow<List<Routine>>(emptyList())

        /** Cached optional routine groups. */
        val routines: StateFlow<List<Routine>> = _routines.asStateFlow()

        /**
         * Monotonic generation incremented whenever the cache is cleared or
         * rebound to a different user. Every async read/refresh/mutation captures
         * the epoch before suspending on I/O and drops its write if the epoch
         * moved, so an in-flight User A call can never repopulate after sign-out.
         */
        private val cacheEpoch = AtomicLong(0L)

        /** Serializes all memory/Room cache reads, writes, clears, and user-owner transitions. */
        private val cacheMutex = Mutex()

        /** Per-habit mutex serializing overlapping mutations on the same `habitId`. */
        private val habitMutexes = ConcurrentHashMap<String, Mutex>()

        /** Currently bound user id (guarded by [cacheMutex]); `null` when signed out or unbound. */
        private var boundUserId: String? = null

        private fun mutexForHabit(habitId: String): Mutex = habitMutexes.computeIfAbsent(habitId) { Mutex() }

        /**
         * Binds the cache to [userId] on sign-in / cold launch. If the Room
         * `cache_owner` entry does not match [userId] (for example, a process
         * crash during a previous user's sign-out or a direct account switch),
         * wipes both in-memory flows and Room `habit_cache` before recording
         * [userId] as the owner.
         */
        suspend fun bindUser(userId: String) {
            cacheMutex.withLock {
                val diskOwner = cacheStore.read(CACHE_OWNER_KEY)
                if (boundUserId != userId || diskOwner != userId) {
                    cacheEpoch.incrementAndGet()
                    _plansByDate.value = emptyMap()
                    _heatmaps.value = null
                    _routines.value = emptyList()
                    if (diskOwner != userId) {
                        cacheStore.clearAll()
                        cacheStore.write(CACHE_OWNER_KEY, userId)
                    }
                    boundUserId = userId
                }
            }
        }

        /**
         * Returns the cached [DailyPlan] for [dateIso] from memory or Room,
         * populating [plansByDate] if warmed from disk.
         */
        suspend fun loadCachedPlan(dateIso: String): DailyPlan? {
            val epoch = cacheEpoch.get()
            return cacheMutex.withLock {
                if (cacheEpoch.get() != epoch) return@withLock null
                _plansByDate.value[dateIso]?.let { return@withLock it }
                if (!ensureDiskOwnerMatchesLocked()) return@withLock null
                val raw = cacheStore.read(planCacheKey(dateIso)) ?: return@withLock null
                val decoded =
                    runCatching { json.decodeFromString<DailyPlanViewDto>(raw).toDomain() }
                        .getOrNull()
                        ?: run {
                            cacheStore.delete(planCacheKey(dateIso))
                            return@withLock null
                        }
                _plansByDate.update { current ->
                    if (current.containsKey(dateIso)) current else current + (dateIso to decoded)
                }
                decoded
            }
        }

        /** Fetches the authoritative [DailyPlan] for [dateIso] and updates both memory and Room. */
        suspend fun refreshPlan(dateIso: String): DailyPlan {
            val epoch = cacheEpoch.get()
            val fresh = api.habitPlan(date = dateIso).toDomain()
            cacheMutex.withLock {
                if (cacheEpoch.get() != epoch) return@withLock
                _plansByDate.update { it + (dateIso to fresh) }
                persistPlanLocked(dateIso, fresh)
            }
            return fresh
        }

        /**
         * Returns cached [HabitHeatmap] cards from memory or Room, populating
         * [heatmaps] if warmed from disk.
         */
        suspend fun loadCachedHeatmaps(days: Int = DEFAULT_HEATMAP_DAYS): List<HabitHeatmap>? {
            val epoch = cacheEpoch.get()
            return cacheMutex.withLock {
                if (cacheEpoch.get() != epoch) return@withLock null
                _heatmaps.value?.let { return@withLock it }
                if (!ensureDiskOwnerMatchesLocked()) return@withLock null
                val raw = cacheStore.read(heatmapCacheKey(days)) ?: return@withLock null
                val decoded =
                    runCatching {
                        json.decodeFromString<HabitHeatmapResponseDto>(raw).habits.map { it.toDomain() }
                    }.getOrNull()
                        ?: run {
                            cacheStore.delete(heatmapCacheKey(days))
                            return@withLock null
                        }
                _heatmaps.update { current -> current ?: decoded }
                decoded
            }
        }

        /** Fetches authoritative habit heatmaps for the last [days] days and updates cache. */
        suspend fun refreshHeatmaps(days: Int = DEFAULT_HEATMAP_DAYS): List<HabitHeatmap> {
            val epoch = cacheEpoch.get()
            val fresh = api.habitsHeatmap(days = days).habits.map { it.toDomain() }
            cacheMutex.withLock {
                if (cacheEpoch.get() != epoch) return@withLock
                _heatmaps.value = fresh
                persistHeatmapsLocked(days, fresh)
            }
            return fresh
        }

        /**
         * Refreshes the daily plan for [dateIso] and active habit heatmaps in
         * parallel so the Plan tab reflects mutations made outside PlanScreen
         * (for example, habits created or checked off in Chat).
         */
        suspend fun refreshAll(dateIso: String = LocalDate.now().toString()) {
            coroutineScope {
                val planDeferred = async { refreshPlan(dateIso) }
                val heatmapsDeferred = async { refreshHeatmaps() }
                planDeferred.await()
                heatmapsDeferred.await()
            }
        }

        /**
         * Clears a previously recorded completion or skip for [habitId] on [dateIso]
         * (for example, when undoing a [app.mealsy.domain.CoachAction.HabitLogged] card).
         */
        suspend fun uncheckHabit(
            habitId: String,
            dateIso: String,
        ) = toggleHabitDone(habitId = habitId, dateIso = dateIso, targetDone = false)

        /**
         * Optimistically marks [habitId] as done (`targetDone = true`) or clears
         * its log (`targetDone = false`) for [dateIso]. Serialized per [habitId]
         * so rapid double-taps cannot corrupt rollback state, while sibling
         * habits run concurrently and Room persistence is serialized under
         * [cacheMutex].
         */
        suspend fun toggleHabitDone(
            habitId: String,
            dateIso: String,
            targetDone: Boolean,
        ) {
            val epoch = cacheEpoch.get()
            mutexForHabit(habitId).withLock {
                val newStatus = if (targetDone) HabitLogStatus.Done else null
                val newCellState = if (targetDone) HabitCellStateDomain.Done else HabitCellStateDomain.Missed
                var prevStatus: HabitLogStatus? = null
                var prevCellState: HabitCellStateDomain? = null
                var stale = false

                cacheMutex.withLock {
                    if (cacheEpoch.get() != epoch) {
                        stale = true
                        return@withLock
                    }
                    prevStatus =
                        _plansByDate.value[dateIso]
                            ?.items
                            ?.firstOrNull { it.habit.id == habitId }
                            ?.status
                    prevCellState =
                        _heatmaps.value
                            ?.firstOrNull { it.habit.id == habitId }
                            ?.cells
                            ?.firstOrNull { it.date == dateIso }
                            ?.state
                    _plansByDate.update { map ->
                        val current = map[dateIso] ?: return@update map
                        map + (dateIso to current.withItemStatus(habitId, newStatus))
                    }
                    _heatmaps.update { list ->
                        list?.withCellUpdated(habitId = habitId, dateIso = dateIso, newState = newCellState)
                    }
                }
                if (stale) return

                try {
                    if (targetDone) {
                        api.upsertHabitLog(
                            habitId = habitId,
                            logDate = dateIso,
                            body = HabitLogUpsertRequestDto(status = HabitLogStatus.Done.wireValue),
                        )
                    } else {
                        api.deleteHabitLog(habitId = habitId, logDate = dateIso)
                    }
                    persistLiveDateAndHeatmaps(dateIso, epoch)
                } catch (exc: CancellationException) {
                    withContext(NonCancellable) {
                        rollbackHabitStatusAndPersist(habitId, dateIso, prevStatus, prevCellState, epoch)
                    }
                    throw exc
                } catch (exc: Exception) {
                    rollbackHabitStatusAndPersist(habitId, dateIso, prevStatus, prevCellState, epoch)
                    throw exc
                }
            }
        }

        /**
         * Optimistically marks [habitId] as skipped for [dateIso] without
         * deleting the habit rule. Serialized per [habitId] and reverts only
         * [habitId]'s entry on failure or cancellation.
         */
        suspend fun skipHabit(
            habitId: String,
            dateIso: String,
        ) {
            val epoch = cacheEpoch.get()
            mutexForHabit(habitId).withLock {
                var prevStatus: HabitLogStatus? = null
                var prevCellState: HabitCellStateDomain? = null
                var stale = false

                cacheMutex.withLock {
                    if (cacheEpoch.get() != epoch) {
                        stale = true
                        return@withLock
                    }
                    prevStatus =
                        _plansByDate.value[dateIso]
                            ?.items
                            ?.firstOrNull { it.habit.id == habitId }
                            ?.status
                    prevCellState =
                        _heatmaps.value
                            ?.firstOrNull { it.habit.id == habitId }
                            ?.cells
                            ?.firstOrNull { it.date == dateIso }
                            ?.state
                    _plansByDate.update { map ->
                        val current = map[dateIso] ?: return@update map
                        map + (dateIso to current.withItemStatus(habitId, HabitLogStatus.Skipped))
                    }
                    _heatmaps.update { list ->
                        list?.withCellUpdated(
                            habitId = habitId,
                            dateIso = dateIso,
                            newState = HabitCellStateDomain.Missed,
                        )
                    }
                }
                if (stale) return

                try {
                    api.upsertHabitLog(
                        habitId = habitId,
                        logDate = dateIso,
                        body = HabitLogUpsertRequestDto(status = HabitLogStatus.Skipped.wireValue),
                    )
                    persistLiveDateAndHeatmaps(dateIso, epoch)
                } catch (exc: CancellationException) {
                    withContext(NonCancellable) {
                        rollbackHabitStatusAndPersist(habitId, dateIso, prevStatus, prevCellState, epoch)
                    }
                    throw exc
                } catch (exc: Exception) {
                    rollbackHabitStatusAndPersist(habitId, dateIso, prevStatus, prevCellState, epoch)
                    throw exc
                }
            }
        }

        /**
         * Optimistically pauses (soft-archives) [habitId] across all cached
         * plans and heatmaps, preserving server-side history. Reverts only
         * [habitId] on error or cancellation so concurrent edits to sibling
         * habits survive.
         */
        suspend fun pauseHabit(habitId: String) {
            val epoch = cacheEpoch.get()
            mutexForHabit(habitId).withLock {
                var removedPlanItems: Map<String, Pair<Int, DailyPlanItem>> = emptyMap()
                var removedHeatmap: Pair<Int, HabitHeatmap>? = null
                var stale = false

                cacheMutex.withLock {
                    if (cacheEpoch.get() != epoch) {
                        stale = true
                        return@withLock
                    }
                    removedPlanItems =
                        _plansByDate.value.mapNotNull { (dateIso, plan) ->
                            val idx = plan.items.indexOfFirst { it.habit.id == habitId }
                            if (idx >= 0) dateIso to (idx to plan.items[idx]) else null
                        }.toMap()
                    removedHeatmap =
                        _heatmaps.value?.let { list ->
                            val idx = list.indexOfFirst { it.habit.id == habitId }
                            if (idx >= 0) idx to list[idx] else null
                        }
                    _plansByDate.update { map ->
                        map.mapValues { (_, plan) -> plan.withoutHabit(habitId) }
                    }
                    _heatmaps.update { list ->
                        list?.filterNot { it.habit.id == habitId }
                    }
                }
                if (stale) return

                try {
                    api.archiveHabit(habitId)
                    persistAllLivePlansAndHeatmaps(epoch)
                } catch (exc: CancellationException) {
                    withContext(NonCancellable) {
                        rollbackPausedHabitAndPersist(habitId, removedPlanItems, removedHeatmap, epoch)
                    }
                    throw exc
                } catch (exc: Exception) {
                    rollbackPausedHabitAndPersist(habitId, removedPlanItems, removedHeatmap, epoch)
                    throw exc
                }
            }
        }

        /** Creates a new habit or daily-plan item on the backend. */
        suspend fun createHabit(draft: HabitDraft): Habit = api.createHabit(draft.toCreateRequestDto()).toDomain()

        /**
         * Updates [habitId] on the backend and immediately patches any cached
         * plan or heatmap rows holding that habit.
         */
        suspend fun updateHabit(
            habitId: String,
            draft: HabitUpdateDraft,
        ): Habit =
            mutexForHabit(habitId).withLock {
                val epoch = cacheEpoch.get()
                val updated = api.updateHabit(habitId, draft.toUpdateRequestDto()).toDomain()
                cacheMutex.withLock {
                    if (cacheEpoch.get() != epoch) return@withLock
                    _plansByDate.update { map ->
                        map.mapValues { (_, plan) ->
                            if (plan.items.any { it.habit.id == habitId }) {
                                plan.copy(
                                    items =
                                        plan.items.map { item ->
                                            if (item.habit.id == habitId) item.copy(habit = updated) else item
                                        },
                                )
                            } else {
                                plan
                            }
                        }
                    }
                    _heatmaps.update { list ->
                        list?.map { hm ->
                            if (hm.habit.id == habitId) hm.copy(habit = updated) else hm
                        }
                    }
                    _plansByDate.value.forEach { (dateIso, plan) -> persistPlanLocked(dateIso, plan) }
                    _heatmaps.value?.let { persistHeatmapsLocked(DEFAULT_HEATMAP_DAYS, it) }
                }
                updated
            }

        /** Lists active routines from the backend and updates the local cache. */
        suspend fun refreshRoutines(includeArchived: Boolean = false): List<Routine> {
            val epoch = cacheEpoch.get()
            val fresh = api.listRoutines(includeArchived = includeArchived)
            val domain = fresh.map { it.toDomain() }
            if (!includeArchived) {
                cacheMutex.withLock {
                    if (cacheEpoch.get() != epoch) return@withLock
                    _routines.value = domain
                    boundUserId?.let { cacheStore.write(CACHE_OWNER_KEY, it) }
                    cacheStore.write(
                        ROUTINES_CACHE_KEY,
                        json.encodeToString(ListSerializer(RoutineViewDto.serializer()), fresh),
                    )
                }
            }
            return domain
        }

        /** Creates a named routine group on the backend. */
        suspend fun createRoutine(
            name: String,
            icon: String? = null,
            sortOrder: Int = 0,
        ): Routine {
            val epoch = cacheEpoch.get()
            val created = api.createRoutine(RoutineCreateRequestDto(name, icon, sortOrder)).toDomain()
            cacheMutex.withLock {
                if (cacheEpoch.get() == epoch) {
                    _routines.update { it + created }
                }
            }
            return created
        }

        /** Updates a named routine group on the backend. */
        suspend fun updateRoutine(
            routineId: String,
            name: String? = null,
            icon: String? = null,
            sortOrder: Int? = null,
            archived: Boolean? = null,
        ): Routine {
            val epoch = cacheEpoch.get()
            val updated =
                api.updateRoutine(
                    routineId,
                    RoutineUpdateRequestDto(name, icon, sortOrder, archived),
                ).toDomain()
            cacheMutex.withLock {
                if (cacheEpoch.get() == epoch) {
                    _routines.update { current ->
                        if (archived == true) {
                            current.filterNot { it.id == routineId }
                        } else {
                            current.map { if (it.id == routineId) updated else it }
                        }
                    }
                }
            }
            return updated
        }

        /** Clears in-memory and Room caches (e.g. on sign-out) and advances [cacheEpoch]. */
        suspend fun clearCache() {
            cacheEpoch.incrementAndGet()
            cacheMutex.withLock {
                boundUserId = null
                _plansByDate.value = emptyMap()
                _heatmaps.value = null
                _routines.value = emptyList()
                cacheStore.clearAll()
            }
        }

        private suspend fun ensureDiskOwnerMatchesLocked(): Boolean {
            val owner = boundUserId ?: return true
            val diskOwner = cacheStore.read(CACHE_OWNER_KEY)
            if (diskOwner != owner) {
                cacheStore.clearAll()
                cacheStore.write(CACHE_OWNER_KEY, owner)
                return false
            }
            return true
        }

        private suspend fun persistLiveDateAndHeatmaps(
            dateIso: String,
            expectedEpoch: Long,
        ) {
            cacheMutex.withLock {
                if (cacheEpoch.get() != expectedEpoch) return
                _plansByDate.value[dateIso]?.let { persistPlanLocked(dateIso, it) }
                _heatmaps.value?.let { persistHeatmapsLocked(DEFAULT_HEATMAP_DAYS, it) }
            }
        }

        private suspend fun persistAllLivePlansAndHeatmaps(expectedEpoch: Long) {
            cacheMutex.withLock {
                if (cacheEpoch.get() != expectedEpoch) return
                _plansByDate.value.forEach { (dateIso, plan) -> persistPlanLocked(dateIso, plan) }
                _heatmaps.value?.let { persistHeatmapsLocked(DEFAULT_HEATMAP_DAYS, it) }
            }
        }

        private suspend fun rollbackHabitStatusAndPersist(
            habitId: String,
            dateIso: String,
            prevStatus: HabitLogStatus?,
            prevCellState: HabitCellStateDomain?,
            expectedEpoch: Long,
        ) {
            cacheMutex.withLock {
                if (cacheEpoch.get() != expectedEpoch) return
                _plansByDate.update { map ->
                    val current = map[dateIso] ?: return@update map
                    map + (dateIso to current.withItemStatus(habitId, prevStatus))
                }
                if (prevCellState != null) {
                    _heatmaps.update { list ->
                        list?.withCellUpdated(habitId = habitId, dateIso = dateIso, newState = prevCellState)
                    }
                }
                runCatching {
                    _plansByDate.value[dateIso]?.let { persistPlanLocked(dateIso, it) }
                    _heatmaps.value?.let { persistHeatmapsLocked(DEFAULT_HEATMAP_DAYS, it) }
                }
            }
        }

        private suspend fun rollbackPausedHabitAndPersist(
            habitId: String,
            removedPlanItems: Map<String, Pair<Int, DailyPlanItem>>,
            removedHeatmap: Pair<Int, HabitHeatmap>?,
            expectedEpoch: Long,
        ) {
            cacheMutex.withLock {
                if (cacheEpoch.get() != expectedEpoch) return
                if (removedPlanItems.isNotEmpty()) {
                    _plansByDate.update { map ->
                        map.mapValues { (dateIso, plan) ->
                            val removed = removedPlanItems[dateIso] ?: return@mapValues plan
                            if (plan.items.any { it.habit.id == habitId }) {
                                plan
                            } else {
                                val restored = plan.items.toMutableList()
                                restored.add(removed.first.coerceIn(0, restored.size), removed.second)
                                plan.copy(
                                    items = restored,
                                    completedCount = restored.count { it.status == HabitLogStatus.Done },
                                    skippedCount = restored.count { it.status == HabitLogStatus.Skipped },
                                    totalCount = restored.size,
                                )
                            }
                        }
                    }
                }
                if (removedHeatmap != null) {
                    _heatmaps.update { list ->
                        if (list == null || list.any { it.habit.id == habitId }) {
                            list
                        } else {
                            val restored = list.toMutableList()
                            restored.add(removedHeatmap.first.coerceIn(0, restored.size), removedHeatmap.second)
                            restored
                        }
                    }
                }
                runCatching {
                    _plansByDate.value.forEach { (dateIso, plan) -> persistPlanLocked(dateIso, plan) }
                    _heatmaps.value?.let { persistHeatmapsLocked(DEFAULT_HEATMAP_DAYS, it) }
                }
            }
        }

        private suspend fun persistPlanLocked(
            dateIso: String,
            plan: DailyPlan,
        ) {
            boundUserId?.let { cacheStore.write(CACHE_OWNER_KEY, it) }
            cacheStore.write(planCacheKey(dateIso), json.encodeToString(plan.toDto()))
        }

        private suspend fun persistHeatmapsLocked(
            days: Int,
            heatmaps: List<HabitHeatmap>,
        ) {
            boundUserId?.let { cacheStore.write(CACHE_OWNER_KEY, it) }
            val envelope = HabitHeatmapResponseDto(habits = heatmaps.map { it.toDto() })
            cacheStore.write(heatmapCacheKey(days), json.encodeToString(envelope))
        }

        companion object {
            const val DEFAULT_HEATMAP_DAYS = 42
            private const val ROUTINES_CACHE_KEY = "routines"
            internal const val CACHE_OWNER_KEY = "cache_owner"

            internal fun planCacheKey(dateIso: String): String = "plan:$dateIso"

            internal fun heatmapCacheKey(days: Int): String = "heatmap:$days"
        }
    }

private fun DailyPlan.withItemStatus(
    habitId: String,
    newStatus: HabitLogStatus?,
): DailyPlan {
    val updatedItems =
        items.map { item ->
            if (item.habit.id == habitId) {
                item.copy(status = newStatus)
            } else {
                item
            }
        }
    return copy(
        items = updatedItems,
        completedCount = updatedItems.count { it.status == HabitLogStatus.Done },
        skippedCount = updatedItems.count { it.status == HabitLogStatus.Skipped },
        totalCount = updatedItems.size,
    )
}

private fun DailyPlan.withoutHabit(habitId: String): DailyPlan {
    val remaining = items.filterNot { it.habit.id == habitId }
    if (remaining.size == items.size) return this
    return copy(
        items = remaining,
        completedCount = remaining.count { it.status == HabitLogStatus.Done },
        skippedCount = remaining.count { it.status == HabitLogStatus.Skipped },
        totalCount = remaining.size,
    )
}

private fun List<HabitHeatmap>.withCellUpdated(
    habitId: String,
    dateIso: String,
    newState: HabitCellStateDomain,
): List<HabitHeatmap> =
    map { hm ->
        if (hm.habit.id != habitId) {
            hm
        } else {
            hm.copy(
                cells =
                    hm.cells.map { cell ->
                        if (cell.date == dateIso) {
                            cell.copy(state = newState)
                        } else {
                            cell
                        }
                    },
            )
        }
    }
