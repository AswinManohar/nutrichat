package app.mealsy.android.ui.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.data.repo.HabitsRepository
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.HabitUpdateDraft
import app.mealsy.domain.ScheduleKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

private data class PlanLocalState(
    val tab: PlanTab = PlanTab.Today,
    val today: LocalDate,
    val selectedDate: LocalDate,
    val planLoading: Boolean = false,
    val planError: Boolean = false,
    val heatmapsLoading: Boolean = false,
    val heatmapsError: Boolean = false,
    val refreshing: Boolean = false,
    val inspectedCell: InspectedHeatmapCell? = null,
    val actionSheetHabit: Habit? = null,
    val actionSheetDateIso: String? = null,
    val timePickerHabit: Habit? = null,
    val editorState: HabitEditorState? = null,
)

/**
 * ViewModel driving [PlanScreen]: Variant A `Today`/`Habits` tabs, week strip
 * selection, stale-while-revalidate caching, optimistic check-offs with clean
 * rollback, Juno-inspired action sheet, quick time change, and manual habit
 * editor across all 7 recurrence kinds.
 */
@HiltViewModel
class PlanViewModel
    internal constructor(
        private val repository: HabitsRepository,
        private val todayProvider: () -> LocalDate,
    ) : ViewModel() {
        @Inject
        constructor(repository: HabitsRepository) : this(repository, { LocalDate.now() })

        private val initialToday: LocalDate = todayProvider()
        private val localState =
            MutableStateFlow(
                PlanLocalState(
                    today = initialToday,
                    selectedDate = initialToday,
                ),
            )

        private val _toasts = Channel<PlanToast>(Channel.BUFFERED)

        /** One-shot feedback toasts displayed by [PlanScreen]. */
        val toasts: Flow<PlanToast> = _toasts.receiveAsFlow()

        val uiState: StateFlow<PlanUiState> =
            combine(
                localState,
                repository.plansByDate,
                repository.heatmaps,
            ) { local, plansByDate, heatmaps ->
                val dateIso = local.selectedDate.toString()
                val plan = plansByDate[dateIso]
                val actionTarget =
                    local.actionSheetHabit?.let { habit ->
                        val targetDate = local.actionSheetDateIso ?: dateIso
                        val targetPlan = plansByDate[targetDate]
                        val liveHabit =
                            targetPlan?.items?.firstOrNull { it.habit.id == habit.id }?.habit
                                ?: heatmaps?.firstOrNull { it.habit.id == habit.id }?.habit
                                ?: habit
                        val completed =
                            targetPlan?.items?.firstOrNull { it.habit.id == habit.id }?.status == HabitLogStatus.Done
                        HabitActionTarget(
                            habit = liveHabit,
                            dateIso = targetDate,
                            completed = completed,
                        )
                    }

                PlanUiState(
                    tab = local.tab,
                    today = local.today,
                    selectedDate = local.selectedDate,
                    weekDays = buildPlanWeekDays(local.selectedDate, local.today),
                    plan = plan,
                    planLoading = local.planLoading && plan == null,
                    planError = local.planError && plan == null,
                    heatmaps = heatmaps,
                    heatmapsLoading = local.heatmapsLoading && heatmaps == null,
                    heatmapsError = local.heatmapsError && heatmaps == null,
                    refreshing = local.refreshing,
                    inspectedCell = local.inspectedCell,
                    actionSheetTarget = actionTarget,
                    timePickerHabit = local.timePickerHabit,
                    editorState = local.editorState,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue =
                    PlanUiState(
                        today = initialToday,
                        selectedDate = initialToday,
                        weekDays = buildPlanWeekDays(initialToday, initialToday),
                    ),
            )

        init {
            loadInitial()
        }

        private fun loadInitial() {
            val dateIso = localState.value.selectedDate.toString()
            loadPlanForDate(dateIso)
            loadHeatmaps()
        }

        /** Switches between the Variant A `Today` and `Habits` tabs. */
        fun selectTab(tab: PlanTab) {
            if (localState.value.tab == tab) return
            localState.update { it.copy(tab = tab, inspectedCell = null) }
            when (tab) {
                PlanTab.Today -> loadPlanForDate(localState.value.selectedDate.toString())
                PlanTab.Habits -> loadHeatmaps()
            }
        }

        /** Selects a day from [app.mealsy.android.design.components.PlanWeekStrip] and loads its cached/fresh schedule. */
        fun selectDate(dateIso: String) {
            val parsed = parseIsoDateOrNull(dateIso) ?: return
            if (parsed == localState.value.selectedDate) return
            localState.update {
                it.copy(
                    selectedDate = parsed,
                    planError = false,
                )
            }
            loadPlanForDate(parsed.toString())
        }

        /** Pull-to-refresh or lifecycle resume refresh without clearing cached content. */
        fun refresh(showIndicator: Boolean = false) {
            val currentToday = todayProvider()
            val dateIso = localState.value.selectedDate.toString()
            localState.update { it.copy(today = currentToday, refreshing = showIndicator) }
            viewModelScope.launch {
                val planDeferred = async { runCatching { repository.refreshPlan(dateIso) } }
                val heatmapDeferred = async { runCatching { repository.refreshHeatmaps() } }
                val planResult = planDeferred.await()
                val heatmapResult = heatmapDeferred.await()
                localState.update { state ->
                    state.copy(
                        refreshing = false,
                        planLoading = false,
                        planError = planResult.isFailure && repository.plansByDate.value[dateIso] == null,
                        heatmapsLoading = false,
                        heatmapsError = heatmapResult.isFailure && repository.heatmaps.value == null,
                    )
                }
            }
        }

        /** Retries the active tab's initial load after an error. */
        fun retry() {
            when (localState.value.tab) {
                PlanTab.Today -> loadPlanForDate(localState.value.selectedDate.toString())
                PlanTab.Habits -> loadHeatmaps()
            }
        }

        /** Optimistically checks off or unchecks [habitId] for the currently selected date. */
        fun toggleHabit(
            habitId: String,
            currentlyDone: Boolean,
            dateIso: String = localState.value.selectedDate.toString(),
        ) {
            viewModelScope.launch {
                try {
                    repository.toggleHabitDone(
                        habitId = habitId,
                        dateIso = dateIso,
                        targetDone = !currentlyDone,
                    )
                    // Quietly refresh heatmaps so rhythmLabel and HabitPulse reflect the latest log.
                    runCatching { repository.refreshHeatmaps() }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _toasts.trySend(PlanToast.ToggleFailed)
                }
            }
        }

        /** Opens the Juno-inspired Habit Action Sheet for [habit]. */
        fun openActionSheet(habit: Habit) {
            val targetDateIso =
                if (localState.value.tab == PlanTab.Today) {
                    localState.value.selectedDate.toString()
                } else {
                    localState.value.today.toString()
                }
            localState.update {
                it.copy(
                    actionSheetHabit = habit,
                    actionSheetDateIso = targetDateIso,
                )
            }
        }

        /** Dismisses the Habit Action Sheet. */
        fun dismissActionSheet() {
            localState.update { it.copy(actionSheetHabit = null, actionSheetDateIso = null) }
        }

        /** Toggles completion for the habit open in the action sheet and closes the sheet. */
        fun toggleFromActionSheet() {
            val target = resolveActionSheetTarget() ?: return
            dismissActionSheet()
            toggleHabit(
                habitId = target.habit.id,
                currentlyDone = target.completed,
                dateIso = target.dateIso,
            )
        }

        /** Marks the habit open in the action sheet as skipped for its target date. */
        fun skipFromActionSheet() {
            val target = resolveActionSheetTarget() ?: return
            dismissActionSheet()
            viewModelScope.launch {
                try {
                    repository.skipHabit(target.habit.id, target.dateIso)
                    _toasts.trySend(PlanToast.HabitSkipped)
                    runCatching { repository.refreshHeatmaps() }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _toasts.trySend(PlanToast.ActionFailed)
                }
            }
        }

        private fun resolveActionSheetTarget(): HabitActionTarget? {
            val local = localState.value
            val habit = local.actionSheetHabit ?: return null
            val targetDate = local.actionSheetDateIso ?: local.selectedDate.toString()
            val targetPlan = repository.plansByDate.value[targetDate]
            val completed =
                targetPlan?.items?.firstOrNull { it.habit.id == habit.id }?.status == HabitLogStatus.Done
            return HabitActionTarget(habit = habit, dateIso = targetDate, completed = completed)
        }

        /** Soft-archives (pauses) [habitId] optimistically without erasing historical blocks. */
        fun pauseHabit(habitId: String) {
            if (localState.value.actionSheetHabit?.id == habitId) {
                dismissActionSheet()
            }
            viewModelScope.launch {
                try {
                    repository.pauseHabit(habitId)
                    _toasts.trySend(PlanToast.HabitPaused)
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _toasts.trySend(PlanToast.ActionFailed)
                }
            }
        }

        /** Opens the quick time-picker sheet for [habit]. */
        fun openTimePicker(habit: Habit) {
            localState.update {
                it.copy(
                    actionSheetHabit = null,
                    actionSheetDateIso = null,
                    timePickerHabit = habit,
                )
            }
        }

        /** Dismisses the quick time-picker sheet. */
        fun dismissTimePicker() {
            localState.update { it.copy(timePickerHabit = null) }
        }

        /** Updates or clears [habitId]'s scheduled time (`HH:MM` or `null` for anytime). */
        fun saveTimeChange(
            habitId: String,
            newTimeHHmm: String?,
        ) {
            val cleaned = newTimeHHmm?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned != null && !isValidTimeHHmm(cleaned)) return
            dismissTimePicker()
            viewModelScope.launch {
                try {
                    val draft =
                        if (cleaned == null) {
                            HabitUpdateDraft(clearScheduledTime = true)
                        } else {
                            HabitUpdateDraft(scheduledTime = cleaned)
                        }
                    repository.updateHabit(habitId, draft)
                    _toasts.trySend(PlanToast.TimeUpdated)
                    refreshPlanAndHeatmapsQuietly()
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    _toasts.trySend(PlanToast.ActionFailed)
                }
            }
        }

        /** Opens the manual Habit Editor Sheet in create mode. */
        fun openCreateEditor() {
            val defaultDate = localState.value.selectedDate.toString()
            localState.update {
                it.copy(
                    actionSheetHabit = null,
                    actionSheetDateIso = null,
                    editorState = HabitEditorState.forCreate(defaultDate),
                )
            }
        }

        /** Opens the Habit Editor Sheet pre-populated with [habit]. */
        fun openEditEditor(habit: Habit) {
            val defaultDate = localState.value.selectedDate.toString()
            localState.update {
                it.copy(
                    actionSheetHabit = null,
                    actionSheetDateIso = null,
                    editorState = HabitEditorState.forEdit(habit, defaultDate),
                )
            }
        }

        /** Dismisses the Habit Editor Sheet. */
        fun dismissEditor() {
            localState.update { it.copy(editorState = null) }
        }

        /** Updates the active [HabitEditorState] form fields, clearing any stale error. */
        fun updateEditor(transform: (HabitEditorState) -> HabitEditorState) {
            localState.update { state ->
                val editor = state.editorState ?: return@update state
                state.copy(editorState = transform(editor).copy(error = null))
            }
        }

        /** Validates and persists the current [HabitEditorState] (create or patch). */
        fun saveEditor() {
            val editor = localState.value.editorState ?: return
            if (editor.saving) return

            val trimmedTitle = editor.title.trim()
            if (trimmedTitle.isEmpty()) {
                setEditorError(HabitEditorError.TitleBlank)
                return
            }
            if (editor.scheduleKind == ScheduleKind.CustomDays && editor.daysOfWeek.isEmpty()) {
                setEditorError(HabitEditorError.DaysEmpty)
                return
            }
            val parsedOnceDate =
                if (editor.scheduleKind == ScheduleKind.Once) {
                    parseIsoDateOrNull(editor.scheduledDate) ?: run {
                        setEditorError(HabitEditorError.DateInvalid)
                        return
                    }
                } else {
                    null
                }
            val trimmedTime = editor.scheduledTime.trim()
            val validTime =
                if (trimmedTime.isEmpty()) {
                    null
                } else if (isValidTimeHHmm(trimmedTime)) {
                    trimmedTime
                } else {
                    setEditorError(HabitEditorError.TimeInvalid)
                    return
                }

            localState.update { state ->
                state.copy(editorState = state.editorState?.copy(saving = true, error = null))
            }

            viewModelScope.launch {
                try {
                    when (val mode = editor.mode) {
                        HabitEditorMode.Create -> {
                            val draft =
                                buildCreateHabitDraft(editor, trimmedTitle, parsedOnceDate?.toString(), validTime)
                            repository.createHabit(draft)
                            localState.update { it.copy(editorState = null) }
                            _toasts.trySend(PlanToast.HabitSaved)
                            refreshPlanAndHeatmapsQuietly()
                        }

                        is HabitEditorMode.Edit -> {
                            val draft =
                                buildUpdateHabitDraft(
                                    editor = editor,
                                    trimmedTitle = trimmedTitle,
                                    onceDateIso = parsedOnceDate?.toString(),
                                    validTime = validTime,
                                    previousHabit = mode.habit,
                                )
                            repository.updateHabit(mode.habit.id, draft)
                            localState.update { it.copy(editorState = null) }
                            _toasts.trySend(PlanToast.HabitUpdated)
                            refreshPlanAndHeatmapsQuietly()
                        }
                    }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    localState.update { state ->
                        state.copy(
                            editorState = state.editorState?.copy(saving = false, error = HabitEditorError.SaveFailed),
                        )
                    }
                }
            }
        }

        /** Records a tapped heatmap cell for the inline inspection banner on the Habits tab. */
        fun inspectCell(
            habitTitle: String,
            cell: HabitHeatmapCell,
        ) {
            localState.update {
                it.copy(inspectedCell = InspectedHeatmapCell(habitTitle = habitTitle, cell = cell))
            }
        }

        /** Dismisses the inline heatmap cell inspection banner. */
        fun dismissInspectedCell() {
            localState.update { it.copy(inspectedCell = null) }
        }

        private fun setEditorError(error: HabitEditorError) {
            localState.update { state ->
                state.copy(editorState = state.editorState?.copy(error = error))
            }
        }

        private fun loadPlanForDate(dateIso: String) {
            viewModelScope.launch {
                val cached = repository.loadCachedPlan(dateIso)
                if (cached == null) {
                    localState.update { it.copy(planLoading = true, planError = false) }
                }
                try {
                    repository.refreshPlan(dateIso)
                    localState.update { it.copy(planLoading = false, planError = false) }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    localState.update {
                        it.copy(
                            planLoading = false,
                            planError = repository.plansByDate.value[dateIso] == null,
                        )
                    }
                }
            }
        }

        private fun loadHeatmaps() {
            viewModelScope.launch {
                val cached = repository.loadCachedHeatmaps()
                if (cached == null) {
                    localState.update { it.copy(heatmapsLoading = true, heatmapsError = false) }
                }
                try {
                    repository.refreshHeatmaps()
                    localState.update { it.copy(heatmapsLoading = false, heatmapsError = false) }
                } catch (exc: CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    localState.update {
                        it.copy(
                            heatmapsLoading = false,
                            heatmapsError = repository.heatmaps.value == null,
                        )
                    }
                }
            }
        }

        private suspend fun refreshPlanAndHeatmapsQuietly() {
            val dateIso = localState.value.selectedDate.toString()
            runCatching { repository.refreshPlan(dateIso) }
            runCatching { repository.refreshHeatmaps() }
        }
    }
