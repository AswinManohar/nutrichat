package app.mealsy.android.design.components

import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral, hit-testing, and TalkBack semantics tests for the PR-4 habit and
 * routine `:core:ui` primitives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class HabitComponentsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun hitTestHeatmapCellIndex_mapsColumnMajorCornersAndBounds() {
        val topLeft =
            hitTestHeatmapCellIndex(
                tapX = 5f,
                tapY = 5f,
                canvasWidth = 300f,
                tileSizePx = 10f,
                rowStepPx = 14f,
                rows = 3,
                columns = 14,
                cellCount = 42,
            )
        assertEquals(0, topLeft)

        val bottomRight =
            hitTestHeatmapCellIndex(
                tapX = 295f,
                tapY = 33f,
                canvasWidth = 300f,
                tileSizePx = 10f,
                rowStepPx = 14f,
                rows = 3,
                columns = 14,
                cellCount = 42,
            )
        assertEquals(41, bottomRight)

        val empty =
            hitTestHeatmapCellIndex(
                tapX = 5f,
                tapY = 5f,
                canvasWidth = 300f,
                tileSizePx = 10f,
                rowStepPx = 14f,
                rows = 3,
                columns = 14,
                cellCount = 0,
            )
        assertNull(empty)
    }

    @Test
    fun habitPlanRow_exposesCheckboxRoleAndToggleableState() {
        var completed by mutableStateOf(false)
        var rowClicks = 0

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    HabitPlanRow(
                        title = "Morning water",
                        scheduleLabel = "Daily · 07:00",
                        icon = MealsyIcons.Droplet,
                        tone = TagTone.Powder,
                        completed = completed,
                        onToggleCompleted = { completed = !completed },
                        onClick = { rowClicks += 1 },
                        toggleContentDescription = "Toggle Morning water",
                        onClickLabel = "Open Morning water options",
                    )
                }
            }
        }

        val checkboxNode =
            composeRule.onNodeWithContentDescription("Toggle Morning water").fetchSemanticsNode()
        assertEquals(Role.Checkbox, checkboxNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(
            ToggleableState.Off,
            checkboxNode.config.getOrNull(SemanticsProperties.ToggleableState),
        )

        composeRule.onNodeWithContentDescription("Toggle Morning water").performClick()
        composeRule.waitForIdle()
        assertTrue(completed)

        val checkedNode =
            composeRule.onNodeWithContentDescription("Toggle Morning water").fetchSemanticsNode()
        assertEquals(
            ToggleableState.On,
            checkedNode.config.getOrNull(SemanticsProperties.ToggleableState),
        )

        composeRule.onNodeWithText("Morning water").performClick()
        assertEquals(1, rowClicks)
    }

    @Test
    fun planWeekStrip_exposesTabRoleSelectedStateAndInvokesCallback() {
        val days =
            listOf(
                PlanWeekDay("Mo", 14, "2026-12-14", isToday = true),
                PlanWeekDay("Tu", 15, "2026-12-15", isToday = false),
                PlanWeekDay("We", 16, "2026-12-16", isToday = false),
            )
        var selectedIso by mutableStateOf("2026-12-14")

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    PlanWeekStrip(
                        days = days,
                        selectedDateIso = selectedIso,
                        onSelectDay = { selectedIso = it.dateIso },
                        dayContentDescription = { "Day ${it.shortLabel} ${it.dayNumber}" },
                    )
                }
            }
        }

        val mondayNode = composeRule.onNodeWithContentDescription("Day Mo 14").fetchSemanticsNode()
        assertEquals(Role.Tab, mondayNode.config.getOrNull(SemanticsProperties.Role))
        composeRule.onNodeWithContentDescription("Day Mo 14").assertIsSelected()
        composeRule.onNodeWithContentDescription("Day Tu 15").assertIsNotSelected()

        composeRule.onNodeWithContentDescription("Day Tu 15").performClick()
        composeRule.waitForIdle()
        assertEquals("2026-12-15", selectedIso)
        composeRule.onNodeWithContentDescription("Day Tu 15").assertIsSelected()
    }

    @Test
    fun habitConsistencyCard_supportsCustomVisualSlotAndFadingActions() {
        var adjusted = 0
        var paused = 0
        var headerTapped = 0

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    HabitConsistencyCard(
                        title = "Screens off",
                        rhythmLabel = "Quiet for the last 10 days",
                        frequencyLabel = "Daily",
                        icon = MealsyIcons.Moon,
                        tone = TagTone.Pink,
                        cells = emptyList(),
                        startCaption = "Nov 3",
                        endCaption = "Dec 14",
                        gridContentDescription = "Screens off grid",
                        pulse =
                            HabitPulseUi(
                                kind = HabitPulseKind.Fading,
                                message = "Still want to keep this?",
                            ),
                        onHeaderClick = { headerTapped += 1 },
                        adjustWithOlliLabel = "Adjust with Olli",
                        onAdjustWithOlli = { adjusted += 1 },
                        pauseHabitLabel = "Pause habit",
                        onPauseHabit = { paused += 1 },
                        visual = { Text("Custom organic rhythm") },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Custom organic rhythm").assertExists()
        composeRule.onNodeWithText("Screens off").performClick()
        composeRule.onNodeWithText("Adjust with Olli").performClick()
        composeRule.onNodeWithText("Pause habit").performClick()

        assertEquals(1, headerTapped)
        assertEquals(1, adjusted)
        assertEquals(1, paused)
    }

    @Test
    fun routineSummaryCard_uppercasesEyebrowAndInvokesActions() {
        var opened = 0
        var undone = 0

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    RoutineSummaryCard(
                        eyebrow = "Routine saved · 2 habits",
                        items =
                            listOf(
                                RoutineSummaryItem("Morning water", "Daily · 07:00"),
                                RoutineSummaryItem("Evening walk", "Every other day"),
                            ),
                        openPlanLabel = "Open Plan",
                        onOpenPlan = { opened += 1 },
                        undoLabel = "Undo",
                        onUndo = { undone += 1 },
                    )
                }
            }
        }

        composeRule.onNodeWithText("ROUTINE SAVED · 2 HABITS").assertExists()
        composeRule.onNodeWithText("Open Plan").performClick()
        composeRule.onNodeWithText("Undo").performClick()

        assertEquals(1, opened)
        assertEquals(1, undone)
    }

    @Test
    fun habitActionSheetContent_switchesDoneLabelAndFiresAllCallbacks() {
        val labels =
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
        var completed by mutableStateOf(false)
        val events = mutableListOf<String>()

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    HabitActionSheetContent(
                        title = "Screens off",
                        scheduleLabel = "Daily · 22:00",
                        icon = MealsyIcons.Moon,
                        tone = TagTone.Pink,
                        completedToday = completed,
                        timeLabel = "22:00",
                        labels = labels,
                        onClose = { events += "close" },
                        onToggleCompleted = {
                            completed = !completed
                            events += "toggle"
                        },
                        onChangeTime = { events += "time" },
                        onTalkToOlli = { events += "olli" },
                        onEditHabit = { events += "edit" },
                        onSkipToday = { events += "skip" },
                        onPauseOrRemove = { events += "pause" },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Mark as done").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unmark today").assertExists()

        composeRule.onNodeWithText("Change time").performClick()
        composeRule.onNodeWithText("Talk to Olli about it").performClick()
        composeRule.onNodeWithText("Edit habit and frequency").performClick()
        composeRule.onNodeWithText("Skip today").performClick()
        composeRule.onNodeWithText("Pause or remove habit").performClick()
        composeRule.onNodeWithContentDescription("Close").performClick()

        assertEquals(listOf("toggle", "time", "olli", "edit", "skip", "pause", "close"), events)
    }

    @Test
    fun habitHeatmapGrid_exposesSemanticsAndDispatchesCellTap() {
        val cells =
            List(42) { idx ->
                HabitHeatmapCell(
                    dateIso = "2026-11-${(idx + 1).toString().padStart(2, '0')}",
                    label = "Day ${idx + 1}",
                    state = if (idx % 2 == 0) HabitCellState.Done else HabitCellState.Rest,
                )
            }
        var selectedCell: HabitHeatmapCell? = null

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    HabitHeatmapGrid(
                        cells = cells,
                        startCaption = "Nov 3",
                        endCaption = "Dec 14",
                        contentDescription = "Morning water 42-day grid",
                        onSelectCell = { selectedCell = it },
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Morning water 42-day grid").performTouchInput {
            click(topLeft)
        }
        composeRule.waitForIdle()
        assertEquals(cells.first(), selectedCell)
    }
}
