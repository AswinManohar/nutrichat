package app.mealsy.domain

import java.time.LocalDate
import java.time.LocalTime

/**
 * Three-state field wrapper for partial-update (`PATCH`) payloads: left
 * untouched ([Absent]), explicitly cleared to JSON `null` ([Clear]), or set to
 * a new value ([Set]).
 *
 * Shared across `:core:domain` and `:core:data` because the backend's
 * `PATCH /symptoms/{symptom_id}` distinguishes absent from explicit `null`,
 * while the shared `Json` config sets `explicitNulls = false`.
 */
sealed interface PatchValue<out T> {
    /** Omit the field from the request body so the server leaves it untouched. */
    data object Absent : PatchValue<Nothing>

    /** Send explicit JSON `null` so the server clears the field. */
    data object Clear : PatchValue<Nothing>

    /** Send [value] so the server updates the field. */
    data class Set<T>(val value: T) : PatchValue<T>
}

/**
 * Closed set of body regions where a symptom can be felt.
 *
 * Wire values match `BodyRegion` in `src/backend/agent/tools/symptoms.py`.
 */
enum class BodyRegion(val wireValue: String) {
    Head("head"),
    Face("face"),
    Neck("neck"),
    Shoulder("shoulder"),
    Arm("arm"),
    Hand("hand"),
    Chest("chest"),
    Abdomen("abdomen"),
    Pelvis("pelvis"),
    UpperBack("upper_back"),
    LowerBack("lower_back"),
    Hip("hip"),
    Leg("leg"),
    Knee("knee"),
    Foot("foot"),
    WholeBody("whole_body"),
    ;

    companion object {
        /** Returns the region matching [value], or `null` if unknown. */
        fun fromWire(value: String): BodyRegion? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * Which aspect of a [BodyRegion] a symptom was felt on.
 *
 * Wire values match `BodySide` in `src/backend/agent/tools/symptoms.py`.
 */
enum class BodySide(val wireValue: String) {
    Front("front"),
    Back("back"),
    Left("left"),
    Right("right"),
    Center("center"),
    ;

    companion object {
        /** Returns the side matching [value], or `null` if unknown. */
        fun fromWire(value: String): BodySide? = entries.firstOrNull { it.wireValue == value }
    }
}

/** One body location pairing a [BodyRegion] with its [BodySide]. */
data class BodySite(
    val region: BodyRegion,
    val side: BodySide = BodySide.Center,
)

/**
 * Server-owned severity band threshold range from `GET /symptoms/suggestions`.
 *
 * Clients map a 1–10 slider value through these ranges instead of duplicating
 * thresholds locally.
 */
data class SeverityBand(
    val band: String,
    val min: Int,
    val max: Int,
)

/**
 * Returns the server-owned band label covering [severity] within [bands], or
 * `null` when [severity] is null or no range matches.
 */
fun severityBandFor(
    severity: Int?,
    bands: List<SeverityBand>,
): String? {
    if (severity == null) return null
    return bands.firstOrNull { severity in it.min..it.max }?.band
}

/** One quick-pick symptom suggestion (`slug` + display `label`). */
data class SymptomSuggestion(
    val slug: String,
    val label: String,
)

/** Two-section symptom picker response from `GET /symptoms/suggestions`. */
data class SymptomSuggestions(
    val recent: List<SymptomSuggestion>,
    val catalog: Map<String, List<SymptomSuggestion>>,
    val severityBands: List<SeverityBand> = emptyList(),
)

/** One logged symptom occurrence matching `SymptomLogOut` in `src/backend/api/symptoms.py`. */
data class SymptomLog(
    val symptomId: String,
    val symptomSlug: String,
    val label: String,
    val severity: Int?,
    val severityBand: String?,
    val loggedOn: LocalDate,
    val loggedAtTime: LocalTime?,
    val durationMin: Int?,
    val bodySites: List<BodySite>,
    val note: String?,
    val source: String,
) {
    /** True when this occurrence was recorded by Olli in chat rather than the manual sheet. */
    val isFromCoach: Boolean get() = source == "coach"
}

/** Request payload for creating a manual symptom log via `POST /symptoms`. */
data class NewSymptomLog(
    val label: String,
    val severity: Int? = null,
    val loggedOn: LocalDate? = null,
    val loggedAtTime: LocalTime? = null,
    val durationMin: Int? = null,
    val bodySites: List<BodySite> = emptyList(),
    val note: String? = null,
)

/**
 * Partial update for `PATCH /symptoms/{symptom_id}`.
 *
 * Every field defaults to [PatchValue.Absent] (left untouched server-side).
 * [label] and [loggedOn] must never be [PatchValue.Clear]; the backend rejects
 * null values for them with HTTP 422.
 */
data class SymptomUpdate(
    val label: PatchValue<String> = PatchValue.Absent,
    val severity: PatchValue<Int> = PatchValue.Absent,
    val loggedOn: PatchValue<LocalDate> = PatchValue.Absent,
    val loggedAtTime: PatchValue<LocalTime> = PatchValue.Absent,
    val durationMin: PatchValue<Int> = PatchValue.Absent,
    val bodySites: PatchValue<List<BodySite>> = PatchValue.Absent,
    val note: PatchValue<String> = PatchValue.Absent,
)
