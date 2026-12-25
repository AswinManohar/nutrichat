package app.mealsy.android.ui.symptoms

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mealsy.android.di.ApplicationScope
import app.mealsy.android.ui.common.ErrorKind
import app.mealsy.data.repo.SymptomsRepository
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.PatchValue
import app.mealsy.domain.SymptomLog
import app.mealsy.domain.SymptomSuggestions
import app.mealsy.domain.SymptomUpdate
import app.mealsy.domain.severityBandFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.math.roundToInt

/** How long a swiped-away symptom stays recoverable before `DELETE /symptoms/{id}` fires. */
internal var symptomUndoWindowMs: Long = 4_000L

private const val WEEK_STRIP_DAYS = 7

/** One day entry in the Symptoms screen's 7-day strip. */
@Immutable
internal data class SymptomWeekDay(
    val shortInitial: String,
    val dayNumber: Int,
    val date: LocalDate,
    val count: Int,
    val isToday: Boolean,
)

/** Transient error variant for [LogSymptomSheet] or [RateSeverityDialog]. */
enum class SymptomSaveError {
    BlankLabel,
    SaveFailed,
}

/** One-shot toast event emitted by [SymptomsViewModel]. */
sealed interface SymptomToast {
    data object Saved : SymptomToast

    data object Updated : SymptomToast

    data object Rated : SymptomToast

    data object DeleteFailed : SymptomToast

    data object ActionFailed : SymptomToast
}

/** Active undo banner for the most recently swiped symptom row. */
@Immutable
data class SymptomUndoBanner(
    val symptomId: String,
    val label: String,
)

/** Rendering state for [SymptomsScreen]. */
@Immutable
data class SymptomsUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: ErrorKind? = null,
    val logs: List<SymptomLog> = emptyList(),
    val hiddenIds: Set<String> = emptySet(),
    val today: LocalDate = LocalDate.now(),
    val nowTime: LocalTime = LocalTime.now(),
    val selectedDate: LocalDate? = null,
    val suggestions: SymptomSuggestions? = null,
    val suggestionsLoading: Boolean = false,
    val saving: Boolean = false,
    val saveError: SymptomSaveError? = null,
    val undoBanner: SymptomUndoBanner? = null,
    val toast: SymptomToast? = null,
) {
    /** Visible symptom rows (excluding those pending soft-delete inside the undo window). */
    val visibleLogs: List<SymptomLog>
        get() = if (hiddenIds.isEmpty()) logs else logs.filterNot { it.symptomId in hiddenIds }

    /** Rows logged for [today]. */
    val todayLogs: List<SymptomLog>
        get() = visibleLogs.filter { it.loggedOn == today }

    /** Rows logged before [today]. */
    val recentLogs: List<SymptomLog>
        get() = visibleLogs.filter { it.loggedOn != today }

    /** Rows matching [selectedDate], or empty when no day filter is active. */
    val selectedDayLogs: List<SymptomLog>
        get() = selectedDate?.let { d -> visibleLogs.filter { it.loggedOn == d } }.orEmpty()

    /** Count of today's coach-logged entries still missing a 1–10 severity rating. */
    val todayUnratedCount: Int
        get() = todayLogs.count { it.isFromCoach && it.severity == null }

    /** Average severity across today's rated entries, or `null` if none are rated. */
    val todayAverageSeverity: Double?
        get() {
            val rated = todayLogs.mapNotNull { it.severity }
            return if (rated.isEmpty()) null else rated.average()
        }

    /** Resolved band label for today's rounded average severity using server-owned bands. */
    val todayAverageBand: String?
        get() {
            val avg = todayAverageSeverity ?: return null
            val rounded = avg.roundToInt().coerceIn(1, 10)
            return formatSeverityBand(
                severityBandFor(rounded, suggestions?.severityBands.orEmpty()),
            )
        }

    /** Last 7 calendar days ending [today], oldest first, annotated with visible log counts. */
    internal val weekDays: List<SymptomWeekDay>
        get() {
            val countsByDate = visibleLogs.groupingBy { it.loggedOn }.eachCount()
            val start = today.minusDays((WEEK_STRIP_DAYS - 1).toLong())
            return (0 until WEEK_STRIP_DAYS).map { offset ->
                val date = start.plusDays(offset.toLong())
                val initial =
                    date.dayOfWeek.name.take(1).uppercase(Locale.getDefault())
                SymptomWeekDay(
                    shortInitial = initial,
                    dayNumber = date.dayOfMonth,
                    date = date,
                    count = countsByDate[date] ?: 0,
                    isToday = date == today,
                )
            }
        }
}

/**
 * ViewModel for `SymptomsScreen`: loads symptom logs and server suggestions,
 * handles create/edit/rate mutations, and runs swipe-to-delete with an undo
 * window on [appScope] so pending deletes survive back navigation.
 */
@HiltViewModel
class SymptomsViewModel
    @Inject
    constructor(
        private val repository: SymptomsRepository,
        @ApplicationScope private val appScope: CoroutineScope,
        private val clock: Clock,
    ) : ViewModel() {
        private val _uiState =
            MutableStateFlow(
                SymptomsUiState(
                    today = LocalDate.now(clock),
                    nowTime = LocalTime.now(clock),
                ),
            )
        val uiState: StateFlow<SymptomsUiState> = _uiState.asStateFlow()

        private data class PendingDelete(
            val job: Job,
            val epoch: Long,
        )

        private val pendingDeletes = mutableMapOf<String, PendingDelete>()
        private val inFlightDeletes: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private var loadGeneration = 0L
        private var loadJob: Job? = null
        private var initialLoadCompleted = false

        /** Exposed so unit tests can [Job.join] the initial load deterministically. */
        val readyJob: Job = load(showLoading = true)

        /** Loads the symptom list (and refreshes suggestions opportunistically). */
        fun load(showLoading: Boolean = true): Job {
            val today = LocalDate.now(clock)
            val nowTime = LocalTime.now(clock)
            val gen = ++loadGeneration
            loadJob?.cancel()
            if (showLoading) {
                _uiState.update { it.copy(loading = true, error = null, today = today, nowTime = nowTime) }
            }
            val job =
                viewModelScope.launch {
                    try {
                        val rows = repository.list()
                        if (gen != loadGeneration) return@launch
                        _uiState.update {
                            it.copy(
                                loading = false,
                                refreshing = false,
                                error = null,
                                logs = rows,
                                today = today,
                                nowTime = nowTime,
                            )
                        }
                        loadSuggestionsIfNeeded()
                    } catch (exc: CancellationException) {
                        throw exc
                    } catch (_: IOException) {
                        if (gen != loadGeneration) return@launch
                        _uiState.update { it.copy(loading = false, refreshing = false, error = ErrorKind.Offline) }
                    } catch (_: Exception) {
                        if (gen != loadGeneration) return@launch
                        _uiState.update { it.copy(loading = false, refreshing = false, error = ErrorKind.LoadFailed) }
                    } finally {
                        if (gen == loadGeneration) initialLoadCompleted = true
                    }
                }
            loadJob = job
            return job
        }

        /** Pull-to-refresh or `ON_RESUME` silent reload. Skips double-fetching while initial load is active. */
        fun refresh(): Job {
            val existing = loadJob
            if (!initialLoadCompleted && existing?.isActive == true) {
                return existing
            }
            _uiState.update { it.copy(refreshing = true) }
            return load(showLoading = false)
        }

        /** Retries the initial load after an error state. */
        fun retry(): Job = load(showLoading = true)

        /** Toggles the 7-day filter chip for [date]; tapping the selected date clears the filter. */
        fun selectDate(date: LocalDate) {
            _uiState.update { state ->
                state.copy(selectedDate = if (state.selectedDate == date) null else date)
            }
        }

        /** Loads picker suggestions and server severity bands if not already loaded. */
        fun loadSuggestionsIfNeeded(): Job? {
            if (_uiState.value.suggestions != null || _uiState.value.suggestionsLoading) return null
            return fetchSuggestions()
        }

        private fun refreshSuggestions(): Job? {
            if (_uiState.value.suggestionsLoading) return null
            return fetchSuggestions()
        }

        private fun fetchSuggestions(): Job {
            _uiState.update { it.copy(suggestionsLoading = true) }
            return viewModelScope.launch {
                try {
                    val loaded = repository.suggestions()
                    _uiState.update { it.copy(suggestions = loaded, suggestionsLoading = false) }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _uiState.update { it.copy(suggestionsLoading = false) }
                }
            }
        }

        /** Clears any inline save error banner inside the sheet or rate dialog. */
        fun clearSaveError() {
            _uiState.update { it.copy(saveError = null) }
        }

        /** Clears the currently displayed one-shot toast. */
        fun consumeToast() {
            _uiState.update { it.copy(toast = null) }
        }

        /** Creates a new manual symptom log via `POST /symptoms`. */
        fun createSymptom(
            entry: NewSymptomLog,
            onSuccess: () -> Unit = {},
        ): Job {
            if (entry.label.isBlank()) {
                _uiState.update { it.copy(saveError = SymptomSaveError.BlankLabel) }
                return Job().apply { complete() }
            }
            _uiState.update { it.copy(saving = true, saveError = null) }
            return viewModelScope.launch {
                try {
                    val created = repository.create(entry)
                    loadGeneration++
                    loadJob?.cancel()
                    _uiState.update { state ->
                        val merged = sortSymptoms(listOf(created) + state.logs)
                        state.copy(
                            saving = false,
                            saveError = null,
                            logs = merged,
                            toast = SymptomToast.Saved,
                        )
                    }
                    refreshSuggestions()
                    onSuccess()
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _uiState.update { it.copy(saving = false, saveError = SymptomSaveError.SaveFailed) }
                }
            }
        }

        /** Partially updates an existing symptom log via `PATCH /symptoms/{id}`. */
        fun updateSymptom(
            symptomId: String,
            patch: SymptomUpdate,
            isRatingOnly: Boolean = false,
            onSuccess: () -> Unit = {},
        ): Job {
            _uiState.update { it.copy(saving = true, saveError = null) }
            return viewModelScope.launch {
                try {
                    val updated = repository.update(symptomId, patch)
                    loadGeneration++
                    loadJob?.cancel()
                    _uiState.update { state ->
                        val replaced =
                            sortSymptoms(
                                state.logs.map { if (it.symptomId == symptomId) updated else it },
                            )
                        state.copy(
                            saving = false,
                            saveError = null,
                            logs = replaced,
                            toast = if (isRatingOnly) SymptomToast.Rated else SymptomToast.Updated,
                        )
                    }
                    onSuccess()
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _uiState.update { it.copy(saving = false, saveError = SymptomSaveError.SaveFailed) }
                }
            }
        }

        /** Convenience helper for filling in or changing only severity on a symptom row. */
        fun rateSymptom(
            symptomId: String,
            severity: Int,
            onSuccess: () -> Unit = {},
        ): Job =
            updateSymptom(
                symptomId = symptomId,
                patch = SymptomUpdate(severity = PatchValue.Set(severity.coerceIn(1, 10))),
                isRatingOnly = true,
                onSuccess = onSuccess,
            )

        /** Hides [log] immediately and schedules soft-delete after [symptomUndoWindowMs]. */
        fun deleteWithUndo(log: SymptomLog) {
            val id = log.symptomId
            val epoch = repository.currentCacheEpoch()
            pendingDeletes.remove(id)?.job?.cancel()
            _uiState.update { state ->
                state.copy(
                    hiddenIds = state.hiddenIds + id,
                    undoBanner = SymptomUndoBanner(symptomId = id, label = log.label),
                )
            }
            val job =
                appScope.launch {
                    delay(symptomUndoWindowMs)
                    commitDelete(id, epoch)
                }
            pendingDeletes[id] = PendingDelete(job = job, epoch = epoch)
        }

        /** Cancels a pending delete inside the undo window and restores the row. */
        fun undoDelete(symptomId: String) {
            pendingDeletes.remove(symptomId)?.job?.cancel()
            _uiState.update { state ->
                val banner = if (state.undoBanner?.symptomId == symptomId) null else state.undoBanner
                state.copy(
                    hiddenIds = state.hiddenIds - symptomId,
                    undoBanner = banner,
                )
            }
        }

        /** Hides the undo toast without cancelling the scheduled delete. */
        fun dismissUndoBanner() {
            _uiState.update { it.copy(undoBanner = null) }
        }

        override fun onCleared() {
            super.onCleared()
            val snapshot = pendingDeletes.toList()
            pendingDeletes.clear()
            for ((id, pending) in snapshot) {
                pending.job.cancel()
                if (repository.currentCacheEpoch() == pending.epoch && id !in inFlightDeletes) {
                    appScope.launch { commitDelete(id, pending.epoch) }
                }
            }
        }

        private suspend fun commitDelete(
            id: String,
            expectedEpoch: Long,
        ) {
            if (repository.currentCacheEpoch() != expectedEpoch) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (pendingDeletes[id]?.epoch == expectedEpoch) pendingDeletes.remove(id)
                }
                return
            }
            if (!inFlightDeletes.add(id)) return
            try {
                withContext(NonCancellable) {
                    val deleted =
                        try {
                            repository.delete(id)
                            true
                        } catch (exc: CancellationException) {
                            throw exc
                        } catch (exc: HttpException) {
                            exc.code() == 404
                        } catch (_: Exception) {
                            false
                        }
                    withContext(Dispatchers.Main.immediate) {
                        if (pendingDeletes[id]?.epoch == expectedEpoch) pendingDeletes.remove(id)
                        inFlightDeletes.remove(id)
                        if (repository.currentCacheEpoch() != expectedEpoch) return@withContext
                        if (!deleted) {
                            _uiState.update { state ->
                                val banner = if (state.undoBanner?.symptomId == id) null else state.undoBanner
                                state.copy(
                                    hiddenIds = state.hiddenIds - id,
                                    undoBanner = banner,
                                    toast = SymptomToast.DeleteFailed,
                                )
                            }
                            return@withContext
                        }
                        loadGeneration++
                        loadJob?.cancel()
                        _uiState.update { state ->
                            val banner = if (state.undoBanner?.symptomId == id) null else state.undoBanner
                            state.copy(
                                logs = state.logs.filterNot { it.symptomId == id },
                                hiddenIds = state.hiddenIds - id,
                                undoBanner = banner,
                            )
                        }
                        try {
                            repository.refreshTodayCount(_uiState.value.today)
                        } catch (exc: CancellationException) {
                            throw exc
                        } catch (_: Exception) {
                            // Best-effort badge refresh; Home also refreshes on resume.
                        }
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (pendingDeletes[id]?.epoch == expectedEpoch) pendingDeletes.remove(id)
                    inFlightDeletes.remove(id)
                }
            }
        }

        private fun sortSymptoms(rows: List<SymptomLog>): List<SymptomLog> =
            rows.sortedWith(
                compareByDescending<SymptomLog> { it.loggedOn }
                    .thenByDescending { it.loggedAtTime ?: LocalTime.MIN },
            )
    }
