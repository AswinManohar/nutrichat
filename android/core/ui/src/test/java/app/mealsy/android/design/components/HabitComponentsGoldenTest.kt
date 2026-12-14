package app.mealsy.android.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.ScreenshotTestBase
import app.mealsy.android.design.icons.MealsyIcons
import org.junit.Test

/**
 * Light and dark Roborazzi goldens for PR-4's habit, routine, and daily-plan
 * components: [HabitHeatmapGrid], [HabitConsistencyCard], [HabitPlanRow],
 * [PlanWeekStrip], [RoutineSummaryCard], and [HabitActionSheetContent].
 */
class HabitComponentsGoldenTest : ScreenshotTestBase() {
    private val dailySteadyCells =
        List(42) { idx ->
            val state =
                when {
                    idx == 4 || idx == 18 || idx == 29 -> HabitCellState.Missed
                    else -> HabitCellState.Done
                }
            HabitHeatmapCell(
                dateIso = "2026-11-${(idx + 1).toString().padStart(2, '0')}",
                label = "Day ${idx + 1}",
                state = state,
            )
        }

    private val alternateDayCells =
        List(42) { idx ->
            val state =
                when {
                    idx == 41 -> HabitCellState.Future
                    idx % 2 == 1 -> HabitCellState.Rest
                    idx == 6 || idx == 24 -> HabitCellState.Missed
                    else -> HabitCellState.Done
                }
            HabitHeatmapCell(
                dateIso = "2026-11-${(idx + 1).toString().padStart(2, '0')}",
                label = "Day ${idx + 1}",
                state = state,
            )
        }

    private val fadingCells =
        List(42) { idx ->
            val state =
                when {
                    idx >= 31 -> HabitCellState.Missed
                    idx % 3 == 0 -> HabitCellState.Missed
                    else -> HabitCellState.Done
                }
            HabitHeatmapCell(
                dateIso = "2026-11-${(idx + 1).toString().padStart(2, '0')}",
                label = "Day ${idx + 1}",
                state = state,
            )
        }

    private val weekDays =
        listOf(
            PlanWeekDay("Mo", 14, "2026-12-14", isToday = true),
            PlanWeekDay("Tu", 15, "2026-12-15", isToday = false),
            PlanWeekDay("We", 16, "2026-12-16", isToday = false),
            PlanWeekDay("Th", 17, "2026-12-17", isToday = false),
            PlanWeekDay("Fr", 18, "2026-12-18", isToday = false),
            PlanWeekDay("Sa", 19, "2026-12-19", isToday = false),
            PlanWeekDay("Su", 20, "2026-12-20", isToday = false),
        )

    private val routineItems =
        listOf(
            RoutineSummaryItem("Morning water", "Daily · 07:00"),
            RoutineSummaryItem("Evening walk", "Every other day"),
            RoutineSummaryItem("Screens off", "Daily · 22:00"),
            RoutineSummaryItem("Pantry reset", "Monthly · 1st"),
        )

    private val actionSheetLabels =
        HabitActionSheetLabels(
            closeContentDescription = "Close",
            markDoneLabel = "Mark as done",
            unmarkTodayLabel = "Unmark today",
            changeTimeLabel = "Change time",
            talkToOlliLabel = "Talk to Olli about it",
            editHabitLabel = "Edit habit and frequency",
            skipTodayLabel = "Skip today",
            pauseOrRemoveLabel = "Pause or remove habit",
        )

    // --- HabitConsistencyCard: daily steady ---------------------------------

    @Composable
    private fun DailySteadyCard() {
        HabitConsistencyCard(
            title = "Morning water",
            rhythmLabel = "6 of 7 days this week",
            frequencyLabel = "Daily",
            icon = MealsyIcons.Droplet,
            tone = TagTone.Powder,
            cells = dailySteadyCells,
            startCaption = "Nov 3",
            endCaption = "Last 42 days · Dec 14",
            gridContentDescription = "Morning water, 42-day consistency grid",
            pulse =
                HabitPulseUi(
                    kind = HabitPulseKind.Steady,
                    message = "You are keeping this up well. Morning water is sticking.",
                ),
            onHeaderClick = {},
        )
    }

    @Test
    fun habitConsistencyCard_dailySteady_light() {
        captureMealsy("HabitConsistencyCard_dailySteady", darkTheme = false) { DailySteadyCard() }
    }

    @Test
    fun habitConsistencyCard_dailySteady_dark() {
        captureMealsy("HabitConsistencyCard_dailySteady", darkTheme = true) { DailySteadyCard() }
    }

    // --- HabitConsistencyCard: alternate day with rest dots + future cell ---

    @Composable
    private fun AlternateDayCard() {
        HabitConsistencyCard(
            title = "Evening walk",
            rhythmLabel = "On rhythm this week",
            frequencyLabel = "Every other day",
            icon = MealsyIcons.Walk,
            tone = TagTone.Leaf,
            cells = alternateDayCells,
            startCaption = "Nov 3",
            endCaption = "Last 42 days · Dec 14",
            gridContentDescription = "Evening walk, 42-day consistency grid",
            pulse =
                HabitPulseUi(
                    kind = HabitPulseKind.Building,
                    message = "Steady alternate-day rhythm. Today is a walk day.",
                ),
            onHeaderClick = {},
        )
    }

    @Test
    fun habitConsistencyCard_alternateDay_light() =
        captureMealsy("HabitConsistencyCard_alternateDay", darkTheme = false) { AlternateDayCard() }

    @Test
    fun habitConsistencyCard_alternateDay_dark() =
        captureMealsy("HabitConsistencyCard_alternateDay", darkTheme = true) { AlternateDayCard() }

    // --- HabitConsistencyCard: fading with gentle actions -------------------

    @Composable
    private fun FadingCard() {
        HabitConsistencyCard(
            title = "Screens off",
            rhythmLabel = "Quiet for the last 10 days",
            frequencyLabel = "Daily",
            icon = MealsyIcons.Moon,
            tone = TagTone.Pink,
            cells = fadingCells,
            startCaption = "Nov 3",
            endCaption = "Last 42 days · Dec 14",
            gridContentDescription = "Screens off, 42-day consistency grid",
            pulse =
                HabitPulseUi(
                    kind = HabitPulseKind.Fading,
                    message = "Skipped for 10 days. Still want to keep this, or shift the time?",
                ),
            onHeaderClick = {},
            adjustWithOlliLabel = "Adjust with Olli",
            onAdjustWithOlli = {},
            pauseHabitLabel = "Pause habit",
            onPauseHabit = {},
        )
    }

    @Test
    fun habitConsistencyCard_fading_light() {
        captureMealsy("HabitConsistencyCard_fading", darkTheme = false) { FadingCard() }
    }

    @Test
    fun habitConsistencyCard_fading_dark() {
        captureMealsy("HabitConsistencyCard_fading", darkTheme = true) { FadingCard() }
    }

    @Test
    fun habitConsistencyCard_fading_font130_light() {
        captureMealsy("HabitConsistencyCard_fading", darkTheme = false, fontScale = 1.3f) {
            FadingCard()
        }
    }

    // --- HabitPlanRow: completed + open -------------------------------------

    @Composable
    private fun PlanRows() {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HabitPlanRow(
                title = "Morning water",
                scheduleLabel = "Daily · 07:00",
                icon = MealsyIcons.Droplet,
                tone = TagTone.Powder,
                completed = true,
                onToggleCompleted = {},
                onClick = {},
                toggleContentDescription = "Unmark Morning water",
            )
            HabitPlanRow(
                title = "Evening walk",
                scheduleLabel = "Every other day · 19:30",
                icon = MealsyIcons.Walk,
                tone = TagTone.Leaf,
                completed = false,
                onToggleCompleted = {},
                onClick = {},
                toggleContentDescription = "Mark Evening walk as done",
            )
        }
    }

    @Test
    fun habitPlanRow_states_light() {
        captureMealsy("HabitPlanRow_states", darkTheme = false) { PlanRows() }
    }

    @Test
    fun habitPlanRow_states_dark() {
        captureMealsy("HabitPlanRow_states", darkTheme = true) { PlanRows() }
    }

    // --- PlanWeekStrip: selected day + today marker -------------------------

    @Test
    fun planWeekStrip_selectedToday_light() =
        captureMealsy("PlanWeekStrip_selectedToday", darkTheme = false) {
            PlanWeekStrip(
                days = weekDays,
                selectedDateIso = "2026-12-14",
                onSelectDay = {},
                dayContentDescription = { "${it.shortLabel} ${it.dayNumber}" },
            )
        }

    @Test
    fun planWeekStrip_selectedOtherDay_dark() =
        captureMealsy("PlanWeekStrip_selectedOtherDay", darkTheme = true) {
            PlanWeekStrip(
                days = weekDays,
                selectedDateIso = "2026-12-16",
                onSelectDay = {},
                dayContentDescription = { "${it.shortLabel} ${it.dayNumber}" },
            )
        }

    // --- RoutineSummaryCard -------------------------------------------------

    @Composable
    private fun SummaryCard() {
        RoutineSummaryCard(
            eyebrow = "Routine saved · 4 habits",
            items = routineItems,
            openPlanLabel = "Open Plan",
            onOpenPlan = {},
            undoLabel = "Undo",
            onUndo = {},
        )
    }

    @Test
    fun routineSummaryCard_light() {
        captureMealsy("RoutineSummaryCard", darkTheme = false) { SummaryCard() }
    }

    @Test
    fun routineSummaryCard_dark() {
        captureMealsy("RoutineSummaryCard", darkTheme = true) { SummaryCard() }
    }

    // --- HabitActionSheetContent --------------------------------------------

    @Composable
    private fun ActionSheet(completedToday: Boolean) {
        HabitActionSheetContent(
            title = "Screens off",
            scheduleLabel = "Daily · 22:00",
            icon = MealsyIcons.Moon,
            tone = TagTone.Pink,
            completedToday = completedToday,
            timeLabel = "22:00",
            labels = actionSheetLabels,
            onClose = {},
            onToggleCompleted = {},
            onChangeTime = {},
            onTalkToOlli = {},
            onEditHabit = {},
            onSkipToday = {},
            onPauseOrRemove = {},
        )
    }

    @Test
    fun habitActionSheetContent_open_light() =
        captureMealsy("HabitActionSheetContent_open", darkTheme = false) {
            ActionSheet(completedToday = false)
        }

    @Test
    fun habitActionSheetContent_completed_dark() =
        captureMealsy("HabitActionSheetContent_completed", darkTheme = true) {
            ActionSheet(completedToday = true)
        }
}
