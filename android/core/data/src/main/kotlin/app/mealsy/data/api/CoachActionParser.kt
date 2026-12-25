package app.mealsy.data.api

import app.mealsy.domain.CoachAction
import app.mealsy.domain.RoutineHabitSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Resiliently parses raw `POST /meals/log` `actions` JSON objects into typed
 * [CoachAction] values.
 *
 * Known `kind` values map onto their domain variants; unrecognized non-blank
 * `kind` strings map to [CoachAction.Unknown] so older Android builds stay
 * forward-compatible with new backend capabilities. Malformed objects (missing
 * required fields or wrong JSON types) are skipped without throwing.
 */
fun parseCoachActions(raw: List<JsonObject>?): List<CoachAction> {
    if (raw.isNullOrEmpty()) return emptyList()
    return raw.mapNotNull(::parseSingleCoachAction)
}

private fun parseSingleCoachAction(obj: JsonObject): CoachAction? {
    val kind = obj.nonBlankStringOrNull("kind") ?: return null
    return when (kind) {
        "routine_saved" -> parseRoutineSaved(obj)
        "habit_logged" -> parseHabitLogged(obj)
        "habit_archived" -> parseHabitArchived(obj)
        "symptom_logged" -> parseSymptomLogged(obj)
        "symptom_proposed" -> parseSymptomProposed(obj)
        "memory_saved" -> parseMemorySaved(obj)
        "memory_removed" -> parseMemoryRemoved(obj)
        "diet_setting_changed" -> parseDietSettingChanged(obj)
        else -> CoachAction.Unknown(kind)
    }
}

private fun parseRoutineSaved(obj: JsonObject): CoachAction.RoutineSaved? {
    val habitsArray = obj["habits"] as? JsonArray ?: return null
    val habits =
        habitsArray.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val habitId = item.nonBlankStringOrNull("habit_id") ?: return@mapNotNull null
            val title = item.nonBlankStringOrNull("title") ?: return@mapNotNull null
            val scheduleLabel = item.nonBlankStringOrNull("schedule_label") ?: return@mapNotNull null
            val entryKind = item.nonBlankStringOrNull("entry_kind") ?: return@mapNotNull null
            val category = item.nonBlankStringOrNull("category") ?: return@mapNotNull null
            RoutineHabitSummary(
                habitId = habitId,
                title = title,
                scheduleLabel = scheduleLabel,
                entryKind = entryKind,
                category = category,
            )
        }
    if (habits.isEmpty()) return null
    val routineName = obj.nonBlankStringOrNull("routine_name")
    return CoachAction.RoutineSaved(
        routineName = routineName,
        habits = habits,
    )
}

private fun parseHabitLogged(obj: JsonObject): CoachAction.HabitLogged? {
    val habitId = obj.nonBlankStringOrNull("habit_id") ?: return null
    val title = obj.nonBlankStringOrNull("title") ?: return null
    val logDate = obj.nonBlankStringOrNull("log_date") ?: return null
    val status = obj.nonBlankStringOrNull("status") ?: return null
    return CoachAction.HabitLogged(
        habitId = habitId,
        title = title,
        logDate = logDate,
        status = status,
    )
}

private fun parseHabitArchived(obj: JsonObject): CoachAction.HabitArchived? {
    val habitId = obj.nonBlankStringOrNull("habit_id") ?: return null
    val title = obj.nonBlankStringOrNull("title") ?: return null
    return CoachAction.HabitArchived(
        habitId = habitId,
        title = title,
    )
}

private fun parseSymptomLogged(obj: JsonObject): CoachAction.SymptomLogged? {
    val symptomId = obj.nonBlankStringOrNull("symptom_id") ?: return null
    val label = obj.nonBlankStringOrNull("label") ?: return null
    return CoachAction.SymptomLogged(
        symptomId = symptomId,
        label = label,
    )
}

private fun parseSymptomProposed(obj: JsonObject): CoachAction.SymptomProposed =
    CoachAction.SymptomProposed(
        label = obj.nonBlankStringOrNull("label"),
        severity = obj.intOrNull("severity")?.takeIf { it in 1..10 },
        durationMin = obj.intOrNull("duration_min")?.takeIf { it in 1..10080 },
        bodyRegion = obj.nonBlankStringOrNull("body_region"),
        bodySide = obj.nonBlankStringOrNull("body_side"),
        note = obj.nonBlankStringOrNull("note"),
    )

private fun parseMemorySaved(obj: JsonObject): CoachAction.MemorySaved? {
    val fact = obj.nonBlankStringOrNull("fact") ?: return null
    val factKind = obj.nonBlankStringOrNull("fact_kind") ?: return null
    return CoachAction.MemorySaved(
        fact = fact,
        factKind = factKind,
    )
}

private fun parseMemoryRemoved(obj: JsonObject): CoachAction.MemoryRemoved? {
    val fact = obj.nonBlankStringOrNull("fact") ?: return null
    return CoachAction.MemoryRemoved(fact = fact)
}

private fun parseDietSettingChanged(obj: JsonObject): CoachAction.DietSettingChanged? {
    val setting = obj.nonBlankStringOrNull("setting") ?: return null
    val onPrim = obj["on"] as? JsonPrimitive ?: return null
    if (onPrim.isString) return null
    val on = onPrim.booleanOrNull ?: return null
    return CoachAction.DietSettingChanged(
        setting = setting,
        on = on,
    )
}

private fun JsonObject.nonBlankStringOrNull(key: String): String? {
    val prim = this[key] as? JsonPrimitive ?: return null
    if (!prim.isString) return null
    return prim.contentOrNull?.takeIf { it.isNotBlank() }
}

private fun JsonObject.intOrNull(key: String): Int? {
    val prim = this[key] as? JsonPrimitive ?: return null
    if (prim.isString) return null
    return prim.intOrNull
}
