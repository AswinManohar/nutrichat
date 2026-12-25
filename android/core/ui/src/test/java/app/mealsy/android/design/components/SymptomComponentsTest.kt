package app.mealsy.android.design.components

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.mealsy.android.design.theme.MealsyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Behavioral and TalkBack semantics tests for symptom `:core:ui` components. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class SymptomComponentsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun severityStepForPosition_clampsEndsAndRoundsInterior() {
        assertEquals(1, severityStepForPosition(xPx = 0f, widthPx = 400f, thumbRadiusPx = 20f))
        assertEquals(1, severityStepForPosition(xPx = 20f, widthPx = 400f, thumbRadiusPx = 20f))
        assertEquals(10, severityStepForPosition(xPx = 380f, widthPx = 400f, thumbRadiusPx = 20f))
        assertEquals(10, severityStepForPosition(xPx = 500f, widthPx = 400f, thumbRadiusPx = 20f))
        assertEquals(6, severityStepForPosition(xPx = 200f, widthPx = 400f, thumbRadiusPx = 20f))
    }

    @Test
    fun severityCapsuleSlider_exposesRangeInfoAndUpdatesViaSetProgress() {
        var severity by mutableIntStateOf(5)

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    SeverityCapsuleSlider(
                        value = severity,
                        onValueChange = { severity = it },
                        contentDescription = "Symptom severity",
                    )
                }
            }
        }

        val node = composeRule.onNodeWithContentDescription("Symptom severity").fetchSemanticsNode()
        assertEquals(
            ProgressBarRangeInfo(current = 5f, range = 1f..10f, steps = 8),
            node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo),
        )
        assertEquals("5 of 10", node.config.getOrNull(SemanticsProperties.StateDescription))

        composeRule.onNodeWithContentDescription("Symptom severity").performSemanticsAction(
            SemanticsActions.SetProgress,
        ) { setProgress ->
            assertTrue(setProgress(8.2f))
        }
        composeRule.waitForIdle()
        assertEquals(8, severity)
    }

    @Test
    fun symptomSummaryCard_uppercasesEyebrowAndInvokesPrimaryAndUndo() {
        var primaryClicks = 0
        var undoClicks = 0

        composeRule.setContent {
            MealsyTheme {
                Surface {
                    SymptomSummaryCard(
                        eyebrow = "Symptom logged by Olli",
                        label = "Headache",
                        severity = null,
                        statusText = "Today · No severity",
                        primaryLabel = "Rate 1–10",
                        onPrimaryClick = { primaryClicks++ },
                        undoLabel = "Undo",
                        onUndo = { undoClicks++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText("SYMPTOM LOGGED BY OLLI").assertExists()
        composeRule.onNodeWithText("Rate 1–10").performClick()
        composeRule.onNodeWithText("Undo").performClick()

        assertEquals(1, primaryClicks)
        assertEquals(1, undoClicks)
    }
}
