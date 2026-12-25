package app.mealsy.data.api

import app.mealsy.domain.CoachAction
import app.mealsy.domain.RoutineHabitSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for resilient forward-compatible [parseCoachActions] parsing. */
class CoachActionParserTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    private fun obj(raw: String): JsonObject = json.parseToJsonElement(raw).jsonObject

    @Test
    fun `parses null and empty lists to empty`() {
        assertTrue(parseCoachActions(null).isEmpty())
        assertTrue(parseCoachActions(emptyList()).isEmpty())
    }

    @Test
    fun `parses routine_saved with routine_name and multiple habits`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "routine_saved",
                      "routine_name": "Morning anchors",
                      "habits": [
                        {
                          "habit_id": "h-1",
                          "title": "Morning water",
                          "schedule_label": "Daily · 07:00",
                          "entry_kind": "habit",
                          "category": "hydration"
                        },
                        {
                          "habit_id": "h-2",
                          "title": "Evening walk",
                          "schedule_label": "Every other day",
                          "entry_kind": "habit",
                          "category": "movement"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

        val parsed = parseCoachActions(raw)

        assertEquals(
            listOf(
                CoachAction.RoutineSaved(
                    routineName = "Morning anchors",
                    habits =
                        listOf(
                            RoutineHabitSummary(
                                habitId = "h-1",
                                title = "Morning water",
                                scheduleLabel = "Daily · 07:00",
                                entryKind = "habit",
                                category = "hydration",
                            ),
                            RoutineHabitSummary(
                                habitId = "h-2",
                                title = "Evening walk",
                                scheduleLabel = "Every other day",
                                entryKind = "habit",
                                category = "movement",
                            ),
                        ),
                ),
            ),
            parsed,
        )
    }

    @Test
    fun `parses routine_saved with null routine_name`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "routine_saved",
                      "routine_name": null,
                      "habits": [
                        {
                          "habit_id": "h-1",
                          "title": "Pantry reset",
                          "schedule_label": "Monthly · 1st",
                          "entry_kind": "habit",
                          "category": "custom"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

        val parsed = parseCoachActions(raw)

        assertEquals(1, parsed.size)
        val saved = parsed.single() as CoachAction.RoutineSaved
        assertEquals(null, saved.routineName)
        assertEquals(1, saved.habits.size)
        assertEquals("Pantry reset", saved.habits.single().title)
    }

    @Test
    fun `parses habit_logged`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "habit_logged",
                      "habit_id": "h-42",
                      "title": "Morning water",
                      "log_date": "2026-12-14",
                      "status": "done"
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(
            listOf(
                CoachAction.HabitLogged(
                    habitId = "h-42",
                    title = "Morning water",
                    logDate = "2026-12-14",
                    status = "done",
                ),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `parses habit_archived`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "habit_archived",
                      "habit_id": "h-99",
                      "title": "Evening walk"
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(
            listOf(
                CoachAction.HabitArchived(
                    habitId = "h-99",
                    title = "Evening walk",
                ),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `parses symptom_logged and drops malformed variants`() {
        val raw =
            listOf(
                obj("""{"kind": "symptom_logged", "symptom_id": "sym-1", "label": "Headache"}"""),
                obj("""{"kind": "symptom_logged", "symptom_id": "sym-2"}"""),
                obj("""{"kind": "symptom_logged", "label": "   "}"""),
            )

        assertEquals(
            listOf(
                CoachAction.SymptomLogged(
                    symptomId = "sym-1",
                    label = "Headache",
                ),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `parses symptom_proposed with full fields and minimal null fallback`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "symptom_proposed",
                      "label": "Burpy",
                      "severity": 3,
                      "duration_min": 45,
                      "body_region": "abdomen",
                      "body_side": "front",
                      "note": "Started after chips"
                    }
                    """.trimIndent(),
                ),
                obj(
                    """
                    {
                      "kind": "symptom_proposed",
                      "label": null,
                      "severity": null,
                      "duration_min": null,
                      "body_region": null,
                      "body_side": null,
                      "note": null
                    }
                    """.trimIndent(),
                ),
                obj(
                    """
                    {
                      "kind": "symptom_proposed",
                      "label": "  ",
                      "severity": 15,
                      "duration_min": 0,
                      "body_region": "",
                      "body_side": 123,
                      "note": "still keeps proposal"
                    }
                    """.trimIndent(),
                ),
            )

        assertEquals(
            listOf(
                CoachAction.SymptomProposed(
                    label = "Burpy",
                    severity = 3,
                    durationMin = 45,
                    bodyRegion = "abdomen",
                    bodySide = "front",
                    note = "Started after chips",
                ),
                CoachAction.SymptomProposed(
                    label = null,
                    severity = null,
                    durationMin = null,
                    bodyRegion = null,
                    bodySide = null,
                    note = null,
                ),
                CoachAction.SymptomProposed(
                    label = null,
                    severity = null,
                    durationMin = null,
                    bodyRegion = null,
                    bodySide = null,
                    note = "still keeps proposal",
                ),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `parses symptom_proposed numeric boundaries and rejects non-int values`() {
        val raw =
            listOf(
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": 0, "duration_min": 1}"""),
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": 1, "duration_min": 10080}"""),
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": 10, "duration_min": 10081}"""),
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": 11, "duration_min": null}"""),
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": "3", "duration_min": "30"}"""),
                obj("""{"kind": "symptom_proposed", "label": "Pain", "severity": 3.0, "duration_min": 15.0}"""),
            )

        assertEquals(
            listOf(
                CoachAction.SymptomProposed("Pain", severity = null, durationMin = 1, null, null, null),
                CoachAction.SymptomProposed("Pain", severity = 1, durationMin = 10080, null, null, null),
                CoachAction.SymptomProposed("Pain", severity = 10, durationMin = null, null, null, null),
                CoachAction.SymptomProposed("Pain", severity = null, durationMin = null, null, null, null),
                CoachAction.SymptomProposed("Pain", severity = null, durationMin = null, null, null, null),
                CoachAction.SymptomProposed("Pain", severity = null, durationMin = null, null, null, null),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `parses memory_saved, memory_removed, and diet_setting_changed`() {
        val raw =
            listOf(
                obj("""{"kind": "memory_saved", "fact": "Prefers oats for breakfast", "fact_kind": "preference"}"""),
                obj("""{"kind": "memory_removed", "fact": "No caffeine after 2pm"}"""),
                obj("""{"kind": "diet_setting_changed", "setting": "vegetarian", "on": true}"""),
            )

        assertEquals(
            listOf(
                CoachAction.MemorySaved(fact = "Prefers oats for breakfast", factKind = "preference"),
                CoachAction.MemoryRemoved(fact = "No caffeine after 2pm"),
                CoachAction.DietSettingChanged(setting = "vegetarian", on = true),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `maps unknown future kind to CoachAction Unknown without throwing`() {
        val raw =
            listOf(
                obj("""{"kind": "sleep_logged", "hours": 8.0, "quality": "good"}"""),
            )

        assertEquals(
            listOf(CoachAction.Unknown("sleep_logged")),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `drops malformed entries while preserving valid sibling actions`() {
        val raw =
            listOf(
                // Missing kind
                obj("""{"habit_id": "h-1", "title": "No kind"}"""),
                // Non-string kind
                obj("""{"kind": 123}"""),
                // routine_saved with missing habits array
                obj("""{"kind": "routine_saved", "routine_name": "Broken"}"""),
                // routine_saved with empty habits array
                obj("""{"kind": "routine_saved", "habits": []}"""),
                // habit_logged missing required log_date
                obj("""{"kind": "habit_logged", "habit_id": "h-1", "title": "Water", "status": "done"}"""),
                // diet_setting_changed with string instead of boolean
                obj("""{"kind": "diet_setting_changed", "setting": "vegan", "on": "yes"}"""),
                // Valid action survives
                obj("""{"kind": "habit_archived", "habit_id": "h-7", "title": "Stretch"}"""),
                // Unknown future kind survives
                obj("""{"kind": "workout_logged", "minutes": 45}"""),
            )

        assertEquals(
            listOf(
                CoachAction.HabitArchived(habitId = "h-7", title = "Stretch"),
                CoachAction.Unknown("workout_logged"),
            ),
            parseCoachActions(raw),
        )
    }

    @Test
    fun `routine_saved skips malformed habit item but keeps valid items`() {
        val raw =
            listOf(
                obj(
                    """
                    {
                      "kind": "routine_saved",
                      "habits": [
                        {"habit_id": "h-bad", "title": "Missing schedule"},
                        {
                          "habit_id": "h-good",
                          "title": "Morning water",
                          "schedule_label": "Daily",
                          "entry_kind": "habit",
                          "category": "hydration"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )

        val parsed = parseCoachActions(raw)
        assertEquals(1, parsed.size)
        val saved = parsed.single() as CoachAction.RoutineSaved
        assertEquals(listOf("h-good"), saved.habits.map { it.habitId })
    }
}
