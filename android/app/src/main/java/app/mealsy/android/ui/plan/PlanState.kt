package app.mealsy.android.ui.plan

import androidx.compose.runtime.Immutable
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.android.design.components.PlanWeekDay
import app.mealsy.domain.DailyPlan
import app.mealsy.domain.EntryKind
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.HabitDraft
import app.mealsy.domain.HabitHeatmap
import app.mealsy.domain.HabitUpdateDraft
import app.mealsy.domain.ScheduleKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Top-level Variant A segmented tabs on the Plan screen. */
enum class PlanTab {
    Today,
    Habits,
}

/** Selected heatmap block surfaced in the inline Habits-tab inspector banner. */
@Immutable
data class InspectedHeatmapCell(
    val habitTitle: String,
    val cell: HabitHeatmapCell,
)

/** Target habit and calendar date currently shown in the Habit Action Sheet. */
@Immutable
data class HabitActionTarget(
    val habit: Habit,
    val dateIso: String,
    val completed: Boolean,
)

/** Whether [HabitEditorSheet] is creating a new habit or editing an existing one. */
@Immutable
sealed interface HabitEditorMode {
    data object Create : HabitEditorMode

    @Immutable
    data class Edit(val habit: Habit) : HabitEditorMode
}

/** Monthly recurrence mode inside [HabitEditorState]. */
enum class MonthlyMode {
    DayOfMonth,
    TimesPerMonth,
}

/** Localized validation or save error key inside [HabitEditorState]. */
enum class HabitEditorError {
    TitleBlank,
    DaysEmpty,
    DateInvalid,
    TimeInvalid,
    SaveFailed,
}

/** Full immutable form state for [HabitEditorSheet]. */
@Immutable
data class HabitEditorState(
    val mode: HabitEditorMode,
    val title: String = "",
    val category: HabitCategory = HabitCategory.Hydration,
    val scheduleKind: ScheduleKind = ScheduleKind.Daily,
    val intervalDays: Int = 2,
    val daysOfWeek: Set<Int> = setOf(1, 3, 5),
    val weeklyTarget: Int = 3,
    val monthlyMode: MonthlyMode = MonthlyMode.DayOfMonth,
    val dayOfMonth: Int = 1,
    val monthlyTarget: Int = 2,
    val scheduledDate: String = "",
    val scheduledTime: String = "",
    val saving: Boolean = false,
    val error: HabitEditorError? = null,
) {
    companion object {
        fun forCreate(defaultDateIso: String): HabitEditorState =
            HabitEditorState(
                mode = HabitEditorMode.Create,
                scheduledDate = defaultDateIso,
            )

        fun forEdit(
            habit: Habit,
            defaultDateIso: String,
        ): HabitEditorState {
            val isMonthlyTarget =
                habit.scheduleKind == ScheduleKind.Monthly && habit.dayOfMonth == null && habit.targetPerPeriod != null
            return HabitEditorState(
                mode = HabitEditorMode.Edit(habit),
                title = habit.title,
                category = habit.category,
                scheduleKind = habit.scheduleKind,
                intervalDays = (habit.intervalDays ?: 2).coerceIn(2, 30),
                daysOfWeek = habit.daysOfWeek?.toSet()?.takeIf { it.isNotEmpty() } ?: setOf(1, 3, 5),
                weeklyTarget =
                    if (habit.scheduleKind == ScheduleKind.WeeklyTarget) {
                        (habit.targetPerPeriod ?: 3).coerceIn(1, 7)
                    } else {
                        3
                    },
                monthlyMode = if (isMonthlyTarget) MonthlyMode.TimesPerMonth else MonthlyMode.DayOfMonth,
                dayOfMonth = (habit.dayOfMonth ?: 1).coerceIn(1, 31),
                monthlyTarget =
                    if (isMonthlyTarget) {
                        (habit.targetPerPeriod ?: 2).coerceIn(1, 31)
                    } else {
                        2
                    },
                scheduledDate = habit.scheduledDate ?: defaultDateIso,
                scheduledTime = habit.scheduledTimeHHmm().orEmpty(),
            )
        }
    }
}

/** One-shot toast notifications emitted by [PlanViewModel]. */
enum class PlanToast {
    HabitSaved,
    HabitUpdated,
    HabitPaused,
    HabitSkipped,
    TimeUpdated,
    ToggleFailed,
    ActionFailed,
}

/** Complete UI snapshot rendered by [PlanContent]. */
@Immutable
data class PlanUiState(
    val tab: PlanTab = PlanTab.Today,
    val today: LocalDate = LocalDate.now(),
    val selectedDate: LocalDate = today,
    val weekDays: List<PlanWeekDay> = buildPlanWeekDays(selectedDate, today),
    val plan: DailyPlan? = null,
    val planLoading: Boolean = false,
    val planError: Boolean = false,
    val heatmaps: List<HabitHeatmap>? = null,
    val heatmapsLoading: Boolean = false,
    val heatmapsError: Boolean = false,
    val refreshing: Boolean = false,
    val inspectedCell: InspectedHeatmapCell? = null,
    val actionSheetTarget: HabitActionTarget? = null,
    val timePickerHabit: Habit? = null,
    val editorState: HabitEditorState? = null,
) {
    val selectedDateIso: String get() = selectedDate.toString()
    val isSelectedToday: Boolean get() = selectedDate == today
}

private val WEEKDAY_SHORT_LABELS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
private val TIME_HH_MM_REGEX = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")

/** Builds the Monday–Sunday [PlanWeekDay] strip containing [anchorDate]. */
internal fun buildPlanWeekDays(
    anchorDate: LocalDate,
    today: LocalDate,
): List<PlanWeekDay> {
    val monday = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return List(7) { offset ->
        val date = monday.plusDays(offset.toLong())
        PlanWeekDay(
            shortLabel = WEEKDAY_SHORT_LABELS[offset],
            dayNumber = date.dayOfMonth,
            dateIso = date.toString(),
            isToday = date == today,
        )
    }
}

/** Returns true when [raw] is a valid 24-hour `HH:MM` time string. */
internal fun isValidTimeHHmm(raw: String): Boolean = TIME_HH_MM_REGEX.matches(raw.trim())

/** Parses an ISO date (`YYYY-MM-DD`), returning `null` if malformed. */
internal fun parseIsoDateOrNull(raw: String): LocalDate? = runCatching { LocalDate.parse(raw.trim()) }.getOrNull()

/** Converts a validated [HabitEditorState] into a create-habit API draft. */
internal fun buildCreateHabitDraft(
    editor: HabitEditorState,
    trimmedTitle: String,
    onceDateIso: String?,
    validTime: String?,
): HabitDraft {
    val entryKind = if (editor.scheduleKind == ScheduleKind.Once) EntryKind.DailyPlan else EntryKind.Habit
    return HabitDraft(
        title = trimmedTitle,
        scheduleKind = editor.scheduleKind,
        entryKind = entryKind,
        category = editor.category,
        intervalDays = if (editor.scheduleKind == ScheduleKind.EveryNDays) editor.intervalDays else null,
        daysOfWeek =
            if (editor.scheduleKind == ScheduleKind.CustomDays) {
                editor.daysOfWeek.sorted()
            } else {
                null
            },
        dayOfMonth =
            if (editor.scheduleKind == ScheduleKind.Monthly && editor.monthlyMode == MonthlyMode.DayOfMonth) {
                editor.dayOfMonth
            } else {
                null
            },
        targetPerPeriod =
            when {
                editor.scheduleKind == ScheduleKind.WeeklyTarget -> editor.weeklyTarget
                editor.scheduleKind == ScheduleKind.Monthly && editor.monthlyMode == MonthlyMode.TimesPerMonth ->
                    editor.monthlyTarget
                else -> null
            },
        scheduledDate = onceDateIso,
        scheduledTime = validTime,
    )
}

/** Converts a validated [HabitEditorState] into a patch-habit API draft relative to [previousHabit]. */
internal fun buildUpdateHabitDraft(
    editor: HabitEditorState,
    trimmedTitle: String,
    onceDateIso: String?,
    validTime: String?,
    previousHabit: Habit,
): HabitUpdateDraft {
    val entryKind = if (editor.scheduleKind == ScheduleKind.Once) EntryKind.DailyPlan else EntryKind.Habit
    val clearTime = validTime == null && previousHabit.scheduledTime != null
    val isMonthlyFixed =
        editor.scheduleKind == ScheduleKind.Monthly && editor.monthlyMode == MonthlyMode.DayOfMonth
    val isMonthlyFlex =
        editor.scheduleKind == ScheduleKind.Monthly && editor.monthlyMode == MonthlyMode.TimesPerMonth

    return HabitUpdateDraft(
        title = trimmedTitle,
        entryKind = entryKind,
        category = editor.category,
        scheduleKind = editor.scheduleKind,
        intervalDays = if (editor.scheduleKind == ScheduleKind.EveryNDays) editor.intervalDays else null,
        daysOfWeek =
            if (editor.scheduleKind == ScheduleKind.CustomDays) {
                editor.daysOfWeek.sorted()
            } else {
                null
            },
        dayOfMonth = if (isMonthlyFixed) editor.dayOfMonth else null,
        clearDayOfMonth = isMonthlyFlex && previousHabit.dayOfMonth != null,
        targetPerPeriod =
            when {
                editor.scheduleKind == ScheduleKind.WeeklyTarget -> editor.weeklyTarget
                isMonthlyFlex -> editor.monthlyTarget
                else -> null
            },
        clearTargetPerPeriod = isMonthlyFixed && previousHabit.targetPerPeriod != null,
        scheduledDate = onceDateIso,
        scheduledTime = validTime,
        clearScheduledTime = clearTime,
    )
}
