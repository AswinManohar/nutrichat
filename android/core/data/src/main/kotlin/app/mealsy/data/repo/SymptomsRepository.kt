package app.mealsy.data.repo

import app.mealsy.data.api.MealsyApi
import app.mealsy.data.api.toDomain
import app.mealsy.data.api.toRequest
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.SymptomLog
import app.mealsy.domain.SymptomSuggestions
import app.mealsy.domain.SymptomUpdate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository for `/symptoms` and `/symptoms/suggestions`.
 *
 * Tracks an epoch-guarded in-memory [todayCount] so Home can display today's
 * badge without refetching on every frame and without leaking a signed-out
 * user's count into a new session.
 */
@Singleton
class SymptomsRepository
    @Inject
    constructor(
        private val api: MealsyApi,
        private val clock: Clock = Clock.systemDefaultZone(),
    ) {
        private val cacheEpoch = AtomicLong(0L)

        private val _todayCount = MutableStateFlow<Int?>(null)

        /** Cached count of symptoms logged for today, or `null` before the first load. */
        val todayCount: StateFlow<Int?> = _todayCount.asStateFlow()

        /** Current session-cache epoch; increments on [clearCache] to invalidate stale in-flight writes. */
        fun currentCacheEpoch(): Long = cacheEpoch.get()

        /** Lists the caller's symptom logs, newest first; `null` bounds use server defaults. */
        suspend fun list(
            start: LocalDate? = null,
            end: LocalDate? = null,
        ): List<SymptomLog> {
            val epoch = cacheEpoch.get()
            val rows = api.listSymptoms(start?.toString(), end?.toString()).map { it.toDomain() }
            val today = LocalDate.now(clock)
            if (start == null && end == null && cacheEpoch.get() == epoch) {
                _todayCount.value = rows.count { it.loggedOn == today }
            } else if (start != null && end != null && start == end && cacheEpoch.get() == epoch) {
                if (start == today) {
                    _todayCount.value = rows.size
                }
            }
            return rows
        }

        /** Fetches today's symptom logs and updates [todayCount]. */
        suspend fun refreshTodayCount(today: LocalDate = LocalDate.now(clock)): Int {
            val epoch = cacheEpoch.get()
            val count = api.listSymptoms(today.toString(), today.toString()).size
            if (cacheEpoch.get() == epoch) {
                _todayCount.value = count
            }
            return count
        }

        /** Logs a new symptom entry manually (`source = "app"` server-side). */
        suspend fun create(entry: NewSymptomLog): SymptomLog {
            val epoch = cacheEpoch.get()
            val created = api.createSymptom(entry.toRequest()).toDomain()
            val today = LocalDate.now(clock)
            _todayCount.update { current ->
                if (current != null && created.loggedOn == today && cacheEpoch.get() == epoch) {
                    current + 1
                } else {
                    current
                }
            }
            return created
        }

        /** Partially updates an existing symptom log using absent/clear/set semantics. */
        suspend fun update(
            symptomId: String,
            patch: SymptomUpdate,
        ): SymptomLog = api.updateSymptom(symptomId, patch.toRequest()).toDomain()

        /** Soft-deletes a symptom log on the server. */
        suspend fun delete(symptomId: String) {
            api.deleteSymptom(symptomId)
        }

        /** Returns the user's recent symptoms, catalog groups, and server-owned severity bands. */
        suspend fun suggestions(): SymptomSuggestions = api.symptomSuggestions().toDomain()

        /** Clears cached user state on sign-out or account switch and invalidates in-flight updates. */
        fun clearCache() {
            cacheEpoch.incrementAndGet()
            _todayCount.value = null
        }
    }
