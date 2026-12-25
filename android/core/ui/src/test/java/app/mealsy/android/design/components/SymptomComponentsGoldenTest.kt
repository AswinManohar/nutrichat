package app.mealsy.android.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.ScreenshotTestBase
import org.junit.Test

/**
 * Light and dark Roborazzi goldens for symptom logging `:core:ui` primitives:
 * [SeverityCapsuleSlider], [SeverityConcentricBadge], and [SymptomSummaryCard].
 */
class SymptomComponentsGoldenTest : ScreenshotTestBase() {
    @Test
    fun severityCapsuleSlider_light() =
        captureMealsy("SeverityCapsuleSlider", darkTheme = false) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SeverityCapsuleSlider(value = 2, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 5, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 8, onValueChange = {}, contentDescription = "Severity")
            }
        }

    @Test
    fun severityCapsuleSlider_dark() =
        captureMealsy("SeverityCapsuleSlider", darkTheme = true) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SeverityCapsuleSlider(value = 2, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 5, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 8, onValueChange = {}, contentDescription = "Severity")
            }
        }

    @Test
    fun severityConcentricBadge_light() =
        captureMealsy("SeverityConcentricBadge", darkTheme = false) {
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                SeverityConcentricBadge(severity = null)
                SeverityConcentricBadge(severity = 3)
                SeverityConcentricBadge(severity = 8)
            }
        }

    @Test
    fun severityConcentricBadge_dark() =
        captureMealsy("SeverityConcentricBadge", darkTheme = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                SeverityConcentricBadge(severity = null)
                SeverityConcentricBadge(severity = 3)
                SeverityConcentricBadge(severity = 8)
            }
        }

    @Test
    fun symptomSummaryCard_light() =
        captureMealsy("SymptomSummaryCard", darkTheme = false) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Headache",
                    severity = null,
                    statusText = "Today · No severity",
                    primaryLabel = "Rate 1–10",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Acid reflux",
                    severity = 8,
                    statusText = "8/10 · Severe",
                    primaryLabel = "View symptoms",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
            }
        }

    @Test
    fun symptomSummaryCard_dark() =
        captureMealsy("SymptomSummaryCard", darkTheme = true) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Headache",
                    severity = null,
                    statusText = "Today · No severity",
                    primaryLabel = "Rate 1–10",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
                SymptomSummaryCard(
                    eyebrow = "Symptom undone",
                    label = "Headache",
                    severity = null,
                    statusText = "Removed",
                    undone = true,
                )
            }
        }
}
