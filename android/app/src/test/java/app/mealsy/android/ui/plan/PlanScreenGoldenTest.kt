package app.mealsy.android.ui.plan

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.mealsy.android.design.components.HabitCellState
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.android.ui.AppScreenshotTestBase
import app.mealsy.domain.DailyPlan
import app.mealsy.domain.DailyPlanItem
import app.mealsy.domain.EntryKind
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitHeatmap
import app.mealsy.domain.HabitHeatmapCellDomain
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.HabitPulseDomain
import app.mealsy.domain.HabitPulseKindDomain
import app.mealsy.domain.ScheduleKind
import org.junit.Test
import java.time.LocalDate

/**
 * Light and dark Roborazzi screenshot goldens for [PlanScreen] (Variant A:
 * Today active, Today empty, Habits consistency cards with steady /
 * alternate-day / fading pulses) and [HabitEditorSheetContent].
 */
class PlanScreenGoldenTest : AppScreenshotTestBase() {
    private val fixedToday = LocalDate.of(2026, 12, 14)

    private val waterHabit =
        Habit(
            id = "h-water",
            entryKind = EntryKind.Habit,
            title = "Morning water",
            category = HabitCategory.Hydration,
            scheduleKind = ScheduleKind.Daily,
            scheduleLabel = "Daily · 07:00",
            scheduledTime = "07:00:00",
            activeFrom = "2026-11-01",
        )

    private val walkHabit =
        Habit(
            id = "h-walk",
            entryKind = EntryKind.Habit,
            title = "Evening walk",
            category = HabitCategory.Movement,
            scheduleKind = ScheduleKind.EveryNDays,
            scheduleLabel = "Every other day · 19:30",
            intervalDays = 2,
            scheduledTime = "19:30:00",
            activeFrom = "2026-11-01",
        )

    private val screensHabit =
        Habit(
            id = "h-screens",
            entryKind = EntryKind.Habit,
            title = "Screens off",
            category = HabitCategory.Sleep,
            scheduleKind = ScheduleKind.Daily,
            scheduleLabel = "Daily · 22:00",
            scheduledTime = "22:00:00",
            activeFrom = "2026-11-01",
        )

    private fun sampleCells(pattern: String): List<HabitHeatmapCellDomain> {
        val start = fixedToday.minusDays(41)
        return (0 until 42).map { idx ->
            val date = start.plusDays(idx.toLong())
            val state =
                when (pattern) {
                    "alternate" ->
                        when {
                            idx % 2 == 1 -> HabitCellStateDomain.Rest
                            idx % 6 == 0 -> HabitCellStateDomain.Missed
                            else -> HabitCellStateDomain.Done
                        }

                    "fading" ->
                        when {
                            idx >= 31 -> HabitCellStateDomain.Missed
                            idx % 3 == 0 -> HabitCellStateDomain.Missed
                            else -> HabitCellStateDomain.Done
                        }

                    else ->
                        when {
                            idx % 7 == 4 -> HabitCellStateDomain.Missed
                            else -> HabitCellStateDomain.Done
                        }
                }
            HabitHeatmapCellDomain(date = date.toString(), state = state)
        }
    }

    private fun todayActiveState(): PlanUiState =
        PlanUiState(
            tab = PlanTab.Today,
            today = fixedToday,
            selectedDate = fixedToday,
            weekDays = buildPlanWeekDays(fixedToday, fixedToday),
            plan =
                DailyPlan(
                    date = fixedToday.toString(),
                    timezone = "Europe/Berlin",
                    items =
                        listOf(
                            DailyPlanItem(habit = waterHabit, status = HabitLogStatus.Done),
                            DailyPlanItem(habit = walkHabit, status = null),
                            DailyPlanItem(habit = screensHabit, status = null),
                        ),
                    completedCount = 1,
                    skippedCount = 0,
                    totalCount = 3,
                ),
        )

    private fun todayEmptyState(): PlanUiState =
        PlanUiState(
            tab = PlanTab.Today,
            today = fixedToday,
            selectedDate = fixedToday,
            weekDays = buildPlanWeekDays(fixedToday, fixedToday),
            plan =
                DailyPlan(
                    date = fixedToday.toString(),
                    timezone = "Europe/Berlin",
                    items = emptyList(),
                    completedCount = 0,
                    skippedCount = 0,
                    totalCount = 0,
                ),
        )

    private fun habitsListState(): PlanUiState =
        PlanUiState(
            tab = PlanTab.Habits,
            today = fixedToday,
            selectedDate = fixedToday,
            weekDays = buildPlanWeekDays(fixedToday, fixedToday),
            inspectedCell =
                InspectedHeatmapCell(
                    habitTitle = "Morning water",
                    cell = HabitHeatmapCell("2026-12-14", "Dec 14", HabitCellState.Done),
                ),
            heatmaps =
                listOf(
                    HabitHeatmap(
                        habit = walkHabit,
                        rhythmLabel = "Every other day · On rhythm",
                        pulse =
                            HabitPulseDomain(
                                kind = HabitPulseKindDomain.Building,
                                message = "Steady alternate-day rhythm. Today is a walk day.",
                            ),
                        cells = sampleCells("alternate"),
                    ),
                    HabitHeatmap(
                        habit = screensHabit,
                        rhythmLabel = "Quiet for the last 10 days",
                        pulse =
                            HabitPulseDomain(
                                kind = HabitPulseKindDomain.Fading,
                                message = "Skipped for 10 days. Still want to keep this, or shift the time?",
                                missedConsecutive = 10,
                                canAdjust = true,
                            ),
                        cells = sampleCells("fading"),
                    ),
                    HabitHeatmap(
                        habit = waterHabit,
                        rhythmLabel = "Daily · 6 of 7 this week",
                        pulse =
                            HabitPulseDomain(
                                kind = HabitPulseKindDomain.Steady,
                                message = "You are keeping this up well. Morning water is sticking.",
                            ),
                        cells = sampleCells("daily"),
                    ),
                ),
        )

    @Composable
    private fun renderPlan(state: PlanUiState) {
        PlanContent(
            state = state,
            onSelectTab = {},
            onSelectDate = {},
            onPlanWithOlli = {},
            onAddHabit = {},
            onToggleHabit = { _, _ -> },
            onOpenActionSheet = {},
            onSelectHeatmapCell = { _, _ -> },
            onDismissInspectedCell = {},
            onAdjustWithOlli = {},
            onPauseHabit = {},
            onRetry = {},
            modifier = Modifier.fillMaxSize(),
        )
    }

    @Test
    fun planTodayActive_light() = captureMealsy("Plan_today_active", false) { renderPlan(todayActiveState()) }

    @Test
    fun planTodayActive_dark() = captureMealsy("Plan_today_active", true) { renderPlan(todayActiveState()) }

    @Test
    fun planTodayEmpty_light() = captureMealsy("Plan_today_empty", false) { renderPlan(todayEmptyState()) }

    @Test
    fun planTodayEmpty_dark() = captureMealsy("Plan_today_empty", true) { renderPlan(todayEmptyState()) }

    @Test
    fun planHabitsList_light() = captureMealsy("Plan_habits_list", false) { renderPlan(habitsListState()) }

    @Test
    fun planHabitsList_dark() = captureMealsy("Plan_habits_list", true) { renderPlan(habitsListState()) }

    @Composable
    private fun renderEditor() {
        HabitEditorSheetContent(
            state =
                HabitEditorState(
                    mode = HabitEditorMode.Create,
                    title = "Evening walk",
                    category = HabitCategory.Movement,
                    scheduleKind = ScheduleKind.EveryNDays,
                    intervalDays = 2,
                    scheduledDate = fixedToday.toString(),
                    scheduledTime = "19:30",
                ),
            today = fixedToday,
            onUpdate = {},
            onSave = {},
            onDismiss = {},
        )
    }

    @Test
    fun planEditorSheet_light() = captureMealsy("Plan_editor_sheet", false) { renderEditor() }

    @Test
    fun planEditorSheet_dark() = captureMealsy("Plan_editor_sheet", true) { renderEditor() }
}
