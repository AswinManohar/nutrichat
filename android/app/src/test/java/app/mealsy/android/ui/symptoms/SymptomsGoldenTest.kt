package app.mealsy.android.ui.symptoms

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import app.mealsy.android.ui.AppScreenshotTestBase
import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.BodySite
import app.mealsy.domain.SeverityBand
import app.mealsy.domain.SymptomLog
import app.mealsy.domain.SymptomSuggestion
import app.mealsy.domain.SymptomSuggestions
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Light and dark Roborazzi goldens for [SymptomsContent] and [LogSymptomSheetContent]. */
class SymptomsGoldenTest : AppScreenshotTestBase() {
    private val fixedToday = LocalDate.of(2026, 12, 25)
    private val fixedTime = LocalTime.of(13, 35)

    private val sampleBands =
        listOf(
            SeverityBand("mild", 1, 3),
            SeverityBand("moderate", 4, 6),
            SeverityBand("severe", 7, 10),
        )

    private val sampleSuggestions =
        SymptomSuggestions(
            recent = listOf(SymptomSuggestion("bloating", "Bloating"), SymptomSuggestion("headache", "Headache")),
            catalog =
                mapOf(
                    "General" to
                        listOf(
                            SymptomSuggestion("fatigue", "Fatigue"),
                            SymptomSuggestion("nausea", "Nausea"),
                            SymptomSuggestion("acid_reflux", "Acid reflux"),
                            SymptomSuggestion("brain_fog", "Brain fog"),
                        ),
                ),
            severityBands = sampleBands,
        )

    private val sampleLogs =
        listOf(
            SymptomLog(
                symptomId = "1",
                symptomSlug = "headache",
                label = "Headache",
                severity = null,
                severityBand = null,
                loggedOn = fixedToday,
                loggedAtTime = LocalTime.of(12, 40),
                durationMin = null,
                bodySites = listOf(BodySite(BodyRegion.Head, BodySide.Center)),
                note = null,
                source = "coach",
            ),
            SymptomLog(
                symptomId = "2",
                symptomSlug = "bloating",
                label = "Bloating",
                severity = 6,
                severityBand = "moderate",
                loggedOn = fixedToday,
                loggedAtTime = LocalTime.of(9, 15),
                durationMin = 45,
                bodySites = listOf(BodySite(BodyRegion.Abdomen, BodySide.Front)),
                note = null,
                source = "app",
            ),
            SymptomLog(
                symptomId = "3",
                symptomSlug = "acid_reflux",
                label = "Acid reflux",
                severity = 8,
                severityBand = "severe",
                loggedOn = fixedToday.minusDays(2),
                loggedAtTime = LocalTime.of(21, 10),
                durationMin = 30,
                bodySites = listOf(BodySite(BodyRegion.Chest, BodySide.Center)),
                note = null,
                source = "app",
            ),
        )

    private fun loadedState() =
        SymptomsUiState(
            loading = false,
            logs = sampleLogs,
            today = fixedToday,
            nowTime = fixedTime,
            suggestions = sampleSuggestions,
        )

    private fun emptyState() =
        SymptomsUiState(
            loading = false,
            logs = emptyList(),
            today = fixedToday,
            nowTime = fixedTime,
            suggestions = sampleSuggestions,
        )

    @Test
    fun symptomsLoaded_light() =
        captureMealsy("Symptoms_loaded", false) {
            SymptomsContent(
                state = loadedState(),
                onBack = {},
                onAddClick = {},
                onSelectDate = {},
                onEditLog = {},
                onRateLog = {},
                onDeleteLog = {},
                onRetry = {},
                modifier = Modifier.fillMaxSize(),
            )
        }

    @Test
    fun symptomsLoaded_dark() =
        captureMealsy("Symptoms_loaded", true) {
            SymptomsContent(
                state = loadedState(),
                onBack = {},
                onAddClick = {},
                onSelectDate = {},
                onEditLog = {},
                onRateLog = {},
                onDeleteLog = {},
                onRetry = {},
                modifier = Modifier.fillMaxSize(),
            )
        }

    @Test
    fun symptomsEmpty_light() =
        captureMealsy("Symptoms_empty", false) {
            SymptomsContent(
                state = emptyState(),
                onBack = {},
                onAddClick = {},
                onSelectDate = {},
                onEditLog = {},
                onRateLog = {},
                onDeleteLog = {},
                onRetry = {},
                modifier = Modifier.fillMaxSize(),
            )
        }

    @Test
    fun symptomsEmpty_dark() =
        captureMealsy("Symptoms_empty", true) {
            SymptomsContent(
                state = emptyState(),
                onBack = {},
                onAddClick = {},
                onSelectDate = {},
                onEditLog = {},
                onRateLog = {},
                onDeleteLog = {},
                onRetry = {},
                modifier = Modifier.fillMaxSize(),
            )
        }

    @Test
    fun logSymptomSheet_light() =
        captureMealsy("LogSymptomSheet", false) {
            LogSymptomSheetContent(
                editing = null,
                today = fixedToday,
                nowTime = fixedTime,
                suggestions = sampleSuggestions,
                saving = false,
                saveError = null,
                onCreate = {},
                onUpdate = { _, _ -> },
                onClearError = {},
                onCancel = {},
            )
        }

    @Test
    fun logSymptomSheet_dark() =
        captureMealsy("LogSymptomSheet", true) {
            LogSymptomSheetContent(
                editing = null,
                today = fixedToday,
                nowTime = fixedTime,
                suggestions = sampleSuggestions,
                saving = false,
                saveError = null,
                onCreate = {},
                onUpdate = { _, _ -> },
                onClearError = {},
                onCancel = {},
            )
        }
}
