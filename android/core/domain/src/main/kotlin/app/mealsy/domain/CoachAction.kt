package app.mealsy.domain

/**
 * Compact summary of one habit saved in a [CoachAction.RoutineSaved] action.
 *
 * Matches `RoutineHabitItem` in `src/backend/agent/actions.py`.
 */
data class RoutineHabitSummary(
    val habitId: String,
    val title: String,
    val scheduleLabel: String,
    val entryKind: String,
    val category: String,
)

/**
 * Typed side-effect action emitted by a backend coaching tool on `POST /meals/log`.
 *
 * Matches the `CoachAction` discriminated union in `src/backend/agent/actions.py`,
 * with [Unknown] providing forward compatibility so unrecognized future `kind`
 * values degrade safely without breaking older Android builds.
 */
sealed interface CoachAction {
    /** One or more habits or daily-plan items were created or updated. */
    data class RoutineSaved(
        val routineName: String?,
        val habits: List<RoutineHabitSummary>,
    ) : CoachAction

    /** A habit completion or skip was recorded for a specific date. */
    data class HabitLogged(
        val habitId: String,
        val title: String,
        val logDate: String,
        val status: String,
    ) : CoachAction

    /** A habit was paused/archived while preserving its log history. */
    data class HabitArchived(
        val habitId: String,
        val title: String,
    ) : CoachAction

    /** A symptom occurrence was logged during the turn. */
    data class SymptomLogged(
        val symptomId: String,
        val label: String,
    ) : CoachAction

    /** A symptom was detected and proposed for user confirmation before saving. */
    data class SymptomProposed(
        val label: String?,
        val severity: Int?,
        val durationMin: Int?,
        val bodyRegion: String?,
        val bodySide: String?,
        val note: String?,
    ) : CoachAction

    /** A preference fact was saved to the user's profile. */
    data class MemorySaved(
        val fact: String,
        val factKind: String,
    ) : CoachAction

    /** A preference fact was removed from the user's profile. */
    data class MemoryRemoved(
        val fact: String,
    ) : CoachAction

    /** A diet setting chip was toggled on or off. */
    data class DietSettingChanged(
        val setting: String,
        val on: Boolean,
    ) : CoachAction

    /** Forward-compatible fallback for unrecognized future backend action kinds. */
    data class Unknown(
        val kind: String,
    ) : CoachAction
}
