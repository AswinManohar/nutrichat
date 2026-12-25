package app.mealsy.data.api

import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.BodySite
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.PatchValue
import app.mealsy.domain.SeverityBand
import app.mealsy.domain.SymptomLog
import app.mealsy.domain.SymptomSuggestion
import app.mealsy.domain.SymptomSuggestions
import app.mealsy.domain.SymptomUpdate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.LocalTime

// ---------------------------------------------------------------------------
// /symptoms DTOs
// ---------------------------------------------------------------------------

/** Wire representation of a body region matching `BodyRegion` in `src/backend/agent/tools/symptoms.py`. */
@Serializable
enum class BodyRegionDto {
    @SerialName("head")
    HEAD,

    @SerialName("face")
    FACE,

    @SerialName("neck")
    NECK,

    @SerialName("shoulder")
    SHOULDER,

    @SerialName("arm")
    ARM,

    @SerialName("hand")
    HAND,

    @SerialName("chest")
    CHEST,

    @SerialName("abdomen")
    ABDOMEN,

    @SerialName("pelvis")
    PELVIS,

    @SerialName("upper_back")
    UPPER_BACK,

    @SerialName("lower_back")
    LOWER_BACK,

    @SerialName("hip")
    HIP,

    @SerialName("leg")
    LEG,

    @SerialName("knee")
    KNEE,

    @SerialName("foot")
    FOOT,

    @SerialName("whole_body")
    WHOLE_BODY,
}

/** Wire representation of a body side matching `BodySide` in `src/backend/agent/tools/symptoms.py`. */
@Serializable
enum class BodySideDto {
    @SerialName("front")
    FRONT,

    @SerialName("back")
    BACK,

    @SerialName("left")
    LEFT,

    @SerialName("right")
    RIGHT,

    @SerialName("center")
    CENTER,
}

/** One body location (`region` + `side`) matching `BodySite` in `src/backend/agent/tools/symptoms.py`. */
@Serializable
data class BodySiteDto(
    val region: BodyRegionDto,
    val side: BodySideDto = BodySideDto.CENTER,
)

/**
 * A `symptom_log` row returned by `GET/POST/PATCH /symptoms`.
 *
 * Matches `SymptomLogOut` in `src/backend/api/symptoms.py`.
 */
@Serializable
data class SymptomLogDto(
    @SerialName("symptom_id") val symptomId: String,
    @SerialName("symptom_slug") val symptomSlug: String,
    val label: String,
    val severity: Int? = null,
    @SerialName("severity_band") val severityBand: String? = null,
    @SerialName("logged_on") val loggedOn: String,
    @SerialName("logged_at_time") val loggedAtTime: String? = null,
    @SerialName("duration_min") val durationMin: Int? = null,
    @SerialName("body_sites") val bodySites: List<BodySiteDto> = emptyList(),
    val note: String? = null,
    val source: String,
)

/** Request body for `POST /symptoms`. `source` is hardcoded server-side to `"app"`. */
@Serializable
data class CreateSymptomRequest(
    val label: String,
    val severity: Int? = null,
    @SerialName("logged_on") val loggedOn: String? = null,
    @SerialName("logged_at_time") val loggedAtTime: String? = null,
    @SerialName("duration_min") val durationMin: Int? = null,
    @SerialName("body_sites") val bodySites: List<BodySiteDto>? = null,
    val note: String? = null,
)

/** One quick-pick symptom suggestion matching `SuggestionItem` in `src/backend/api/symptoms.py`. */
@Serializable
data class SymptomSuggestionItemDto(
    val slug: String,
    val label: String,
)

/** Server-owned severity band range matching `SeverityBandOut` in `src/backend/api/symptoms.py`. */
@Serializable
data class SeverityBandDto(
    val band: String,
    val min: Int,
    val max: Int,
)

/** Response body for `GET /symptoms/suggestions`. */
@Serializable
data class SymptomSuggestionsDto(
    val recent: List<SymptomSuggestionItemDto> = emptyList(),
    val catalog: Map<String, List<SymptomSuggestionItemDto>> = emptyMap(),
    @SerialName("severity_bands") val severityBands: List<SeverityBandDto> = emptyList(),
)

/**
 * Partial update payload for `PATCH /symptoms/{symptom_id}`.
 *
 * Uses [UpdateSymptomRequestSerializer] so [PatchValue.Absent] omits the key,
 * [PatchValue.Clear] emits explicit JSON `null` even under `explicitNulls = false`,
 * and [PatchValue.Set] emits the new value. [label] and [loggedOn] must never be
 * [PatchValue.Clear].
 */
@Serializable(with = UpdateSymptomRequestSerializer::class)
data class UpdateSymptomRequest(
    val label: PatchValue<String> = PatchValue.Absent,
    val severity: PatchValue<Int> = PatchValue.Absent,
    val loggedOn: PatchValue<String> = PatchValue.Absent,
    val loggedAtTime: PatchValue<String> = PatchValue.Absent,
    val durationMin: PatchValue<Int> = PatchValue.Absent,
    val bodySites: PatchValue<List<BodySiteDto>> = PatchValue.Absent,
    val note: PatchValue<String> = PatchValue.Absent,
)

/** Custom JSON serializer for [UpdateSymptomRequest] preserving absent vs explicit-null clears. */
object UpdateSymptomRequestSerializer : KSerializer<UpdateSymptomRequest> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("UpdateSymptomRequest")

    override fun deserialize(decoder: Decoder): UpdateSymptomRequest =
        error("UpdateSymptomRequest is a PATCH request body; it is never decoded.")

    override fun serialize(
        encoder: Encoder,
        value: UpdateSymptomRequest,
    ) {
        val jsonEncoder =
            encoder as? JsonEncoder
                ?: error("UpdateSymptomRequestSerializer only supports JSON")

        val fields = LinkedHashMap<String, JsonElement>()
        fields.putPatch("label", value.label) { JsonPrimitive(it) }
        fields.putPatch("severity", value.severity) { JsonPrimitive(it) }
        fields.putPatch("logged_on", value.loggedOn) { JsonPrimitive(it) }
        fields.putPatch("logged_at_time", value.loggedAtTime) { JsonPrimitive(it) }
        fields.putPatch("duration_min", value.durationMin) { JsonPrimitive(it) }
        fields.putPatch("body_sites", value.bodySites) { sites ->
            JsonArray(sites.map { jsonEncoder.json.encodeToJsonElement(BodySiteDto.serializer(), it) })
        }
        fields.putPatch("note", value.note) { JsonPrimitive(it) }

        jsonEncoder.encodeJsonElement(JsonObject(fields))
    }
}

private fun <T> MutableMap<String, JsonElement>.putPatch(
    key: String,
    value: PatchValue<T>,
    encode: (T) -> JsonElement,
) {
    when (value) {
        PatchValue.Absent -> Unit
        PatchValue.Clear -> put(key, JsonNull)
        is PatchValue.Set -> put(key, encode(value.value))
    }
}

// ---------------------------------------------------------------------------
// Domain <-> DTO mappers
// ---------------------------------------------------------------------------

fun BodyRegionDto.toDomain(): BodyRegion =
    when (this) {
        BodyRegionDto.HEAD -> BodyRegion.Head
        BodyRegionDto.FACE -> BodyRegion.Face
        BodyRegionDto.NECK -> BodyRegion.Neck
        BodyRegionDto.SHOULDER -> BodyRegion.Shoulder
        BodyRegionDto.ARM -> BodyRegion.Arm
        BodyRegionDto.HAND -> BodyRegion.Hand
        BodyRegionDto.CHEST -> BodyRegion.Chest
        BodyRegionDto.ABDOMEN -> BodyRegion.Abdomen
        BodyRegionDto.PELVIS -> BodyRegion.Pelvis
        BodyRegionDto.UPPER_BACK -> BodyRegion.UpperBack
        BodyRegionDto.LOWER_BACK -> BodyRegion.LowerBack
        BodyRegionDto.HIP -> BodyRegion.Hip
        BodyRegionDto.LEG -> BodyRegion.Leg
        BodyRegionDto.KNEE -> BodyRegion.Knee
        BodyRegionDto.FOOT -> BodyRegion.Foot
        BodyRegionDto.WHOLE_BODY -> BodyRegion.WholeBody
    }

fun BodyRegion.toDto(): BodyRegionDto =
    when (this) {
        BodyRegion.Head -> BodyRegionDto.HEAD
        BodyRegion.Face -> BodyRegionDto.FACE
        BodyRegion.Neck -> BodyRegionDto.NECK
        BodyRegion.Shoulder -> BodyRegionDto.SHOULDER
        BodyRegion.Arm -> BodyRegionDto.ARM
        BodyRegion.Hand -> BodyRegionDto.HAND
        BodyRegion.Chest -> BodyRegionDto.CHEST
        BodyRegion.Abdomen -> BodyRegionDto.ABDOMEN
        BodyRegion.Pelvis -> BodyRegionDto.PELVIS
        BodyRegion.UpperBack -> BodyRegionDto.UPPER_BACK
        BodyRegion.LowerBack -> BodyRegionDto.LOWER_BACK
        BodyRegion.Hip -> BodyRegionDto.HIP
        BodyRegion.Leg -> BodyRegionDto.LEG
        BodyRegion.Knee -> BodyRegionDto.KNEE
        BodyRegion.Foot -> BodyRegionDto.FOOT
        BodyRegion.WholeBody -> BodyRegionDto.WHOLE_BODY
    }

fun BodySideDto.toDomain(): BodySide =
    when (this) {
        BodySideDto.FRONT -> BodySide.Front
        BodySideDto.BACK -> BodySide.Back
        BodySideDto.LEFT -> BodySide.Left
        BodySideDto.RIGHT -> BodySide.Right
        BodySideDto.CENTER -> BodySide.Center
    }

fun BodySide.toDto(): BodySideDto =
    when (this) {
        BodySide.Front -> BodySideDto.FRONT
        BodySide.Back -> BodySideDto.BACK
        BodySide.Left -> BodySideDto.LEFT
        BodySide.Right -> BodySideDto.RIGHT
        BodySide.Center -> BodySideDto.CENTER
    }

fun BodySiteDto.toDomain(): BodySite = BodySite(region = region.toDomain(), side = side.toDomain())

fun BodySite.toDto(): BodySiteDto = BodySiteDto(region = region.toDto(), side = side.toDto())

fun SymptomLogDto.toDomain(): SymptomLog =
    SymptomLog(
        symptomId = symptomId,
        symptomSlug = symptomSlug,
        label = label,
        severity = severity,
        severityBand = severityBand,
        loggedOn = LocalDate.parse(loggedOn),
        loggedAtTime = loggedAtTime?.let { LocalTime.parse(it) },
        durationMin = durationMin,
        bodySites = bodySites.map { it.toDomain() },
        note = note,
        source = source,
    )

fun NewSymptomLog.toRequest(): CreateSymptomRequest =
    CreateSymptomRequest(
        label = label.trim(),
        severity = severity,
        loggedOn = loggedOn?.toString(),
        loggedAtTime = loggedAtTime?.toString(),
        durationMin = durationMin,
        bodySites = bodySites.takeIf { it.isNotEmpty() }?.map { it.toDto() },
        note = note?.trim()?.takeIf { it.isNotEmpty() },
    )

fun SymptomUpdate.toRequest(): UpdateSymptomRequest =
    UpdateSymptomRequest(
        label = label.mapSet { it.trim() },
        severity = severity,
        loggedOn = loggedOn.mapSet { it.toString() },
        loggedAtTime = loggedAtTime.mapSet { it.toString() },
        durationMin = durationMin,
        bodySites = bodySites.mapSet { sites -> sites.map { it.toDto() } },
        note = note.mapSet { it.trim() },
    )

fun SymptomSuggestionsDto.toDomain(): SymptomSuggestions =
    SymptomSuggestions(
        recent = recent.map { SymptomSuggestion(it.slug, it.label) },
        catalog = catalog.mapValues { (_, items) -> items.map { SymptomSuggestion(it.slug, it.label) } },
        severityBands = severityBands.map { SeverityBand(it.band, it.min, it.max) },
    )

private fun <T, R> PatchValue<T>.mapSet(transform: (T) -> R): PatchValue<R> =
    when (this) {
        PatchValue.Absent -> PatchValue.Absent
        PatchValue.Clear -> PatchValue.Clear
        is PatchValue.Set -> PatchValue.Set(transform(value))
    }
