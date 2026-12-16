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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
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
         * Returns the cached [DailyPlan] for [dateIso] from memory or Room,
         * populating [plansByDate] if warmed from disk.
         */
        suspend fun loadCachedPlan(dateIso: String): DailyPlan? {
            _plansByDate.value[dateIso]?.let { return it }
            val raw = cacheStore.read(planCacheKey(dateIso)) ?: return null
            val decoded =
                runCatching { json.decodeFromString<DailyPlanViewDto>(raw).toDomain() }
                    .getOrNull()
                    ?: run {
                        cacheStore.delete(planCacheKey(dateIso))
                        return null
                    }
            _plansByDate.update { current ->
                if (current.containsKey(dateIso)) current else current + (dateIso to decoded)
            }
            return decoded
        }

        /** Fetches the authoritative [DailyPlan] for [dateIso] and updates both memory and Room. */
        suspend fun refreshPlan(dateIso: String): DailyPlan {
            val fresh = api.habitPlan(date = dateIso).toDomain()
            _plansByDate.update { it + (dateIso to fresh) }
            persistPlan(dateIso, fresh)
            return fresh
        }

        /**
         * Returns cached [HabitHeatmap] cards from memory or Room, populating
         * [heatmaps] if warmed from disk.
         */
        suspend fun loadCachedHeatmaps(days: Int = DEFAULT_HEATMAP_DAYS): List<HabitHeatmap>? {
            _heatmaps.value?.let { return it }
            val raw = cacheStore.read(heatmapCacheKey(days)) ?: return null
            val decoded =
                runCatching {
                    json.decodeFromString<HabitHeatmapResponseDto>(raw).habits.map { it.toDomain() }
                }.getOrNull()
                    ?: run {
                        cacheStore.delete(heatmapCacheKey(days))
                        return null
                    }
            _heatmaps.update { current -> current ?: decoded }
            return decoded
        }

        /** Fetches authoritative habit heatmaps for the last [days] days and updates cache. */
        suspend fun refreshHeatmaps(days: Int = DEFAULT_HEATMAP_DAYS): List<HabitHeatmap> {
            val fresh = api.habitsHeatmap(days = days).habits.map { it.toDomain() }
            _heatmaps.value = fresh
            persistHeatmaps(days, fresh)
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
         * its log (`targetDone = false`) for [dateIso]. Reverts only [habitId]'s
         * entry if the backend call fails, preserving concurrent sibling edits.
         */
        suspend fun toggleHabitDone(
            habitId: String,
            dateIso: String,
            targetDone: Boolean,
        ) {
            val prevStatus =
                _plansByDate.value[dateIso]
                    ?.items
                    ?.firstOrNull { it.habit.id == habitId }
                    ?.status
            val prevCellState =
                _heatmaps.value
                    ?.firstOrNull { it.habit.id == habitId }
                    ?.cells
                    ?.firstOrNull { it.date == dateIso }
                    ?.state

            val newStatus = if (targetDone) HabitLogStatus.Done else null
            val newCellState = if (targetDone) HabitCellStateDomain.Done else HabitCellStateDomain.Missed

            _plansByDate.update { map ->
                val current = map[dateIso] ?: return@update map
                map + (dateIso to current.withItemStatus(habitId, newStatus))
            }
            _heatmaps.update { list ->
                list?.withCellUpdated(habitId = habitId, dateIso = dateIso, newState = newCellState)
            }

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
                _plansByDate.value[dateIso]?.let { persistPlan(dateIso, it) }
                _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
            } catch (exc: CancellationException) {
                rollbackHabitStatus(habitId, dateIso, prevStatus, prevCellState)
                throw exc
            } catch (exc: Exception) {
                rollbackHabitStatus(habitId, dateIso, prevStatus, prevCellState)
                runCatching {
                    _plansByDate.value[dateIso]?.let { persistPlan(dateIso, it) }
                    _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
                }
                throw exc
            }
        }

        /**
         * Optimistically marks [habitId] as skipped for [dateIso] without
         * deleting the habit rule. Reverts only [habitId]'s entry on failure.
         */
        suspend fun skipHabit(
            habitId: String,
            dateIso: String,
        ) {
            val prevStatus =
                _plansByDate.value[dateIso]
                    ?.items
                    ?.firstOrNull { it.habit.id == habitId }
                    ?.status
            val prevCellState =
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

            try {
                api.upsertHabitLog(
                    habitId = habitId,
                    logDate = dateIso,
                    body = HabitLogUpsertRequestDto(status = HabitLogStatus.Skipped.wireValue),
                )
                _plansByDate.value[dateIso]?.let { persistPlan(dateIso, it) }
                _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
            } catch (exc: CancellationException) {
                rollbackHabitStatus(habitId, dateIso, prevStatus, prevCellState)
                throw exc
            } catch (exc: Exception) {
                rollbackHabitStatus(habitId, dateIso, prevStatus, prevCellState)
                runCatching {
                    _plansByDate.value[dateIso]?.let { persistPlan(dateIso, it) }
                    _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
                }
                throw exc
            }
        }

        /**
         * Optimistically pauses (soft-archives) [habitId] across all cached
         * plans and heatmaps, preserving server-side history. Reverts only
         * [habitId] on error so concurrent edits to sibling habits survive.
         */
        suspend fun pauseHabit(habitId: String) {
            val removedPlanItems: Map<String, Pair<Int, DailyPlanItem>> =
                _plansByDate.value.mapNotNull { (dateIso, plan) ->
                    val idx = plan.items.indexOfFirst { it.habit.id == habitId }
                    if (idx >= 0) dateIso to (idx to plan.items[idx]) else null
                }.toMap()
            val removedHeatmap: Pair<Int, HabitHeatmap>? =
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

            try {
                api.archiveHabit(habitId)
                _plansByDate.value.forEach { (dateIso, plan) -> persistPlan(dateIso, plan) }
                _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
            } catch (exc: CancellationException) {
                rollbackPausedHabit(habitId, removedPlanItems, removedHeatmap)
                throw exc
            } catch (exc: Exception) {
                rollbackPausedHabit(habitId, removedPlanItems, removedHeatmap)
                runCatching {
                    _plansByDate.value.forEach { (dateIso, plan) -> persistPlan(dateIso, plan) }
                    _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
                }
                throw exc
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
        ): Habit {
            val updated = api.updateHabit(habitId, draft.toUpdateRequestDto()).toDomain()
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
            _plansByDate.value.forEach { (dateIso, plan) -> persistPlan(dateIso, plan) }
            _heatmaps.value?.let { persistHeatmaps(DEFAULT_HEATMAP_DAYS, it) }
            return updated
        }

        /** Lists active routines from the backend and updates the local cache. */
        suspend fun refreshRoutines(includeArchived: Boolean = false): List<Routine> {
            val fresh = api.listRoutines(includeArchived = includeArchived)
            val domain = fresh.map { it.toDomain() }
            if (!includeArchived) {
                _routines.value = domain
                cacheStore.write(
                    ROUTINES_CACHE_KEY,
                    json.encodeToString(ListSerializer(RoutineViewDto.serializer()), fresh),
                )
            }
            return domain
        }

        /** Creates a named routine group on the backend. */
        suspend fun createRoutine(
            name: String,
            icon: String? = null,
            sortOrder: Int = 0,
        ): Routine {
            val created = api.createRoutine(RoutineCreateRequestDto(name, icon, sortOrder)).toDomain()
            _routines.update { it + created }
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
            val updated =
                api.updateRoutine(
                    routineId,
                    RoutineUpdateRequestDto(name, icon, sortOrder, archived),
                ).toDomain()
            _routines.update { current ->
                if (archived == true) {
                    current.filterNot { it.id == routineId }
                } else {
                    current.map { if (it.id == routineId) updated else it }
                }
            }
            return updated
        }

        /** Clears in-memory and Room caches (e.g. on sign-out). */
        suspend fun clearCache() {
            _plansByDate.value = emptyMap()
            _heatmaps.value = null
            _routines.value = emptyList()
            cacheStore.clearAll()
        }

        private fun rollbackHabitStatus(
            habitId: String,
            dateIso: String,
            prevStatus: HabitLogStatus?,
            prevCellState: HabitCellStateDomain?,
        ) {
            _plansByDate.update { map ->
                val current = map[dateIso] ?: return@update map
                map + (dateIso to current.withItemStatus(habitId, prevStatus))
            }
            if (prevCellState != null) {
                _heatmaps.update { list ->
                    list?.withCellUpdated(habitId = habitId, dateIso = dateIso, newState = prevCellState)
                }
            }
        }

        private fun rollbackPausedHabit(
            habitId: String,
            removedPlanItems: Map<String, Pair<Int, DailyPlanItem>>,
            removedHeatmap: Pair<Int, HabitHeatmap>?,
        ) {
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
        }

        private suspend fun persistPlan(
            dateIso: String,
            plan: DailyPlan,
        ) {
            cacheStore.write(planCacheKey(dateIso), json.encodeToString(plan.toDto()))
        }

        private suspend fun persistHeatmaps(
            days: Int,
            heatmaps: List<HabitHeatmap>,
        ) {
            val envelope = HabitHeatmapResponseDto(habits = heatmaps.map { it.toDto() })
            cacheStore.write(heatmapCacheKey(days), json.encodeToString(envelope))
        }

        companion object {
            const val DEFAULT_HEATMAP_DAYS = 42
            private const val ROUTINES_CACHE_KEY = "routines"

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
