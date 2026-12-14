package app.mealsy.data.api

import app.mealsy.domain.DailyPlan
import app.mealsy.domain.DailyPlanItem
import app.mealsy.domain.EntryKind
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitDraft
import app.mealsy.domain.HabitHeatmap
import app.mealsy.domain.HabitHeatmapCellDomain
import app.mealsy.domain.HabitLog
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.HabitPulseDomain
import app.mealsy.domain.HabitPulseKindDomain
import app.mealsy.domain.HabitSource
import app.mealsy.domain.HabitUpdateDraft
import app.mealsy.domain.Routine
import app.mealsy.domain.ScheduleKind
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// ---------------------------------------------------------------------------
// /routines DTOs
// ---------------------------------------------------------------------------

@Serializable
data class RoutineCreateRequestDto(
    val name: String,
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@Serializable
data class RoutineUpdateRequestDto(
    val name: String? = null,
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
    val archived: Boolean? = null,
)

@Serializable
data class RoutineViewDto(
    val id: String,
    val name: String,
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
    @SerialName("archived_at") val archivedAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

// ---------------------------------------------------------------------------
// /habits DTOs
// ---------------------------------------------------------------------------

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HabitCreateRequestDto(
    val title: String,
    @EncodeDefault @SerialName("schedule_kind") val scheduleKind: String = ScheduleKind.Daily.wireValue,
    @EncodeDefault @SerialName("entry_kind") val entryKind: String = EntryKind.Habit.wireValue,
    @EncodeDefault val category: String = HabitCategory.Custom.wireValue,
    @SerialName("routine_id") val routineId: String? = null,
    @SerialName("interval_days") val intervalDays: Int? = null,
    @SerialName("days_of_week") val daysOfWeek: List<Int>? = null,
    @SerialName("day_of_month") val dayOfMonth: Int? = null,
    @SerialName("target_per_period") val targetPerPeriod: Int? = null,
    @SerialName("scheduled_date") val scheduledDate: String? = null,
    @SerialName("scheduled_time") val scheduledTime: String? = null,
    val notes: String? = null,
    @EncodeDefault val source: String = HabitSource.User.wireValue,
    @SerialName("active_from") val activeFrom: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

/**
 * Partial update payload for `PATCH /habits/{habit_id}`.
 *
 * Uses [HabitUpdateRequestSerializer] so unset properties are omitted while
 * explicitly cleared nullable fields (`clear* = true`) emit JSON `null` even
 * when the shared [kotlinx.serialization.json.Json] sets `explicitNulls = false`.
 */
@Serializable(with = HabitUpdateRequestSerializer::class)
data class HabitUpdateRequestDto(
    val title: String? = null,
    val routineId: String? = null,
    val clearRoutineId: Boolean = false,
    val entryKind: String? = null,
    val category: String? = null,
    val scheduleKind: String? = null,
    val intervalDays: Int? = null,
    val daysOfWeek: List<Int>? = null,
    val dayOfMonth: Int? = null,
    val clearDayOfMonth: Boolean = false,
    val targetPerPeriod: Int? = null,
    val clearTargetPerPeriod: Boolean = false,
    val scheduledDate: String? = null,
    val scheduledTime: String? = null,
    val clearScheduledTime: Boolean = false,
    val notes: String? = null,
    val clearNotes: Boolean = false,
    val activeFrom: String? = null,
    val sortOrder: Int? = null,
)

/** Custom JSON serializer for [HabitUpdateRequestDto] supporting explicit null clears. */
object HabitUpdateRequestSerializer : KSerializer<HabitUpdateRequestDto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("HabitUpdateRequestDto")

    override fun serialize(
        encoder: Encoder,
        value: HabitUpdateRequestDto,
    ) {
        val jsonEncoder = encoder as? JsonEncoder ?: error("HabitUpdateRequestSerializer supports JSON only")
        val obj =
            buildJsonObject {
                value.title?.let { put("title", JsonPrimitive(it)) }
                if (value.clearRoutineId) {
                    put("routine_id", JsonNull)
                } else {
                    value.routineId?.let { put("routine_id", JsonPrimitive(it)) }
                }
                value.entryKind?.let { put("entry_kind", JsonPrimitive(it)) }
                value.category?.let { put("category", JsonPrimitive(it)) }
                value.scheduleKind?.let { put("schedule_kind", JsonPrimitive(it)) }
                value.intervalDays?.let { put("interval_days", JsonPrimitive(it)) }
                value.daysOfWeek?.let { days ->
                    put("days_of_week", JsonArray(days.map { JsonPrimitive(it) }))
                }
                if (value.clearDayOfMonth) {
                    put("day_of_month", JsonNull)
                } else {
                    value.dayOfMonth?.let { put("day_of_month", JsonPrimitive(it)) }
                }
                if (value.clearTargetPerPeriod) {
                    put("target_per_period", JsonNull)
                } else {
                    value.targetPerPeriod?.let { put("target_per_period", JsonPrimitive(it)) }
                }
                value.scheduledDate?.let { put("scheduled_date", JsonPrimitive(it)) }
                if (value.clearScheduledTime) {
                    put("scheduled_time", JsonNull)
                } else {
                    value.scheduledTime?.let { put("scheduled_time", JsonPrimitive(it)) }
                }
                if (value.clearNotes) {
                    put("notes", JsonNull)
                } else {
                    value.notes?.let { put("notes", JsonPrimitive(it)) }
                }
                value.activeFrom?.let { put("active_from", JsonPrimitive(it)) }
                value.sortOrder?.let { put("sort_order", JsonPrimitive(it)) }
            }
        jsonEncoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): HabitUpdateRequestDto {
        val jsonDecoder = decoder as? JsonDecoder ?: error("HabitUpdateRequestSerializer supports JSON only")
        val obj: JsonObject = jsonDecoder.decodeJsonElement().jsonObject
        return HabitUpdateRequestDto(
            title = obj["title"]?.jsonPrimitive?.contentOrNull,
            routineId = obj["routine_id"]?.jsonPrimitive?.contentOrNull,
            clearRoutineId = obj.containsKey("routine_id") && obj["routine_id"] is JsonNull,
            entryKind = obj["entry_kind"]?.jsonPrimitive?.contentOrNull,
            category = obj["category"]?.jsonPrimitive?.contentOrNull,
            scheduleKind = obj["schedule_kind"]?.jsonPrimitive?.contentOrNull,
            intervalDays = obj["interval_days"]?.jsonPrimitive?.intOrNull,
            daysOfWeek = obj["days_of_week"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull },
            dayOfMonth = obj["day_of_month"]?.jsonPrimitive?.intOrNull,
            clearDayOfMonth = obj.containsKey("day_of_month") && obj["day_of_month"] is JsonNull,
            targetPerPeriod = obj["target_per_period"]?.jsonPrimitive?.intOrNull,
            clearTargetPerPeriod = obj.containsKey("target_per_period") && obj["target_per_period"] is JsonNull,
            scheduledDate = obj["scheduled_date"]?.jsonPrimitive?.contentOrNull,
            scheduledTime = obj["scheduled_time"]?.jsonPrimitive?.contentOrNull,
            clearScheduledTime = obj.containsKey("scheduled_time") && obj["scheduled_time"] is JsonNull,
            notes = obj["notes"]?.jsonPrimitive?.contentOrNull,
            clearNotes = obj.containsKey("notes") && obj["notes"] is JsonNull,
            activeFrom = obj["active_from"]?.jsonPrimitive?.contentOrNull,
            sortOrder = obj["sort_order"]?.jsonPrimitive?.intOrNull,
        )
    }
}

@Serializable
data class HabitViewDto(
    val id: String,
    @SerialName("routine_id") val routineId: String? = null,
    @SerialName("routine_name") val routineName: String? = null,
    @SerialName("entry_kind") val entryKind: String,
    val title: String,
    val category: String,
    @SerialName("schedule_kind") val scheduleKind: String,
    @SerialName("schedule_label") val scheduleLabel: String,
    @SerialName("interval_days") val intervalDays: Int? = null,
    @SerialName("days_of_week") val daysOfWeek: List<Int>? = null,
    @SerialName("day_of_month") val dayOfMonth: Int? = null,
    @SerialName("target_per_period") val targetPerPeriod: Int? = null,
    @SerialName("scheduled_date") val scheduledDate: String? = null,
    @SerialName("scheduled_time") val scheduledTime: String? = null,
    val notes: String? = null,
    val source: String,
    @SerialName("active_from") val activeFrom: String,
    @SerialName("archived_at") val archivedAt: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HabitLogUpsertRequestDto(
    @EncodeDefault val status: String = HabitLogStatus.Done.wireValue,
)

@Serializable
data class HabitLogViewDto(
    val id: String,
    @SerialName("habit_id") val habitId: String,
    @SerialName("log_date") val logDate: String,
    val status: String,
    val source: String,
    @SerialName("completed_at") val completedAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class DailyPlanItemDto(
    val habit: HabitViewDto,
    val status: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("period_done") val periodDone: Int? = null,
    @SerialName("period_target") val periodTarget: Int? = null,
)

@Serializable
data class DailyPlanViewDto(
    val date: String,
    val timezone: String,
    val items: List<DailyPlanItemDto> = emptyList(),
    @SerialName("completed_count") val completedCount: Int = 0,
    @SerialName("skipped_count") val skippedCount: Int = 0,
    @SerialName("total_count") val totalCount: Int = 0,
)

@Serializable
data class HeatmapCellDto(
    val date: String,
    val state: String,
)

@Serializable
data class HabitPulseDto(
    val kind: String,
    val message: String,
    @SerialName("missed_consecutive") val missedConsecutive: Int = 0,
    @SerialName("can_adjust") val canAdjust: Boolean = false,
)

@Serializable
data class HabitHeatmapViewDto(
    val habit: HabitViewDto,
    @SerialName("rhythm_label") val rhythmLabel: String,
    val pulse: HabitPulseDto,
    val cells: List<HeatmapCellDto> = emptyList(),
)

@Serializable
data class HabitHeatmapResponseDto(
    val habits: List<HabitHeatmapViewDto> = emptyList(),
)

// ---------------------------------------------------------------------------
// Domain <-> DTO mappers
// ---------------------------------------------------------------------------

fun RoutineViewDto.toDomain(): Routine =
    Routine(
        id = id,
        name = name,
        icon = icon,
        sortOrder = sortOrder,
        archivedAt = archivedAt,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

fun HabitViewDto.toDomain(): Habit =
    Habit(
        id = id,
        routineId = routineId,
        routineName = routineName,
        entryKind = EntryKind.fromWire(entryKind),
        title = title,
        category = HabitCategory.fromWire(category),
        scheduleKind = ScheduleKind.fromWire(scheduleKind),
        scheduleLabel = scheduleLabel,
        intervalDays = intervalDays,
        daysOfWeek = daysOfWeek,
        dayOfMonth = dayOfMonth,
        targetPerPeriod = targetPerPeriod,
        scheduledDate = scheduledDate,
        scheduledTime = scheduledTime,
        notes = notes,
        source = HabitSource.fromWire(source),
        activeFrom = activeFrom,
        archivedAt = archivedAt,
        sortOrder = sortOrder,
    )

fun Habit.toDto(): HabitViewDto =
    HabitViewDto(
        id = id,
        routineId = routineId,
        routineName = routineName,
        entryKind = entryKind.wireValue,
        title = title,
        category = category.wireValue,
        scheduleKind = scheduleKind.wireValue,
        scheduleLabel = scheduleLabel,
        intervalDays = intervalDays,
        daysOfWeek = daysOfWeek,
        dayOfMonth = dayOfMonth,
        targetPerPeriod = targetPerPeriod,
        scheduledDate = scheduledDate,
        scheduledTime = scheduledTime,
        notes = notes,
        source = source.wireValue,
        activeFrom = activeFrom,
        archivedAt = archivedAt,
        sortOrder = sortOrder,
    )

fun HabitLogViewDto.toDomain(): HabitLog =
    HabitLog(
        id = id,
        habitId = habitId,
        logDate = logDate,
        status = HabitLogStatus.fromWire(status) ?: HabitLogStatus.Done,
        source = HabitSource.fromWire(source),
        completedAt = completedAt,
        updatedAt = updatedAt,
    )

fun DailyPlanItemDto.toDomain(): DailyPlanItem =
    DailyPlanItem(
        habit = habit.toDomain(),
        status = status?.let { HabitLogStatus.fromWire(it) },
        completedAt = completedAt,
        periodDone = periodDone,
        periodTarget = periodTarget,
    )

fun DailyPlanItem.toDto(): DailyPlanItemDto =
    DailyPlanItemDto(
        habit = habit.toDto(),
        status = status?.wireValue,
        completedAt = completedAt,
        periodDone = periodDone,
        periodTarget = periodTarget,
    )

fun DailyPlanViewDto.toDomain(): DailyPlan =
    DailyPlan(
        date = date,
        timezone = timezone,
        items = items.map { it.toDomain() },
        completedCount = completedCount,
        skippedCount = skippedCount,
        totalCount = totalCount,
    )

fun DailyPlan.toDto(): DailyPlanViewDto =
    DailyPlanViewDto(
        date = date,
        timezone = timezone,
        items = items.map { it.toDto() },
        completedCount = completedCount,
        skippedCount = skippedCount,
        totalCount = totalCount,
    )

fun HeatmapCellDto.toDomain(): HabitHeatmapCellDomain =
    HabitHeatmapCellDomain(
        date = date,
        state = HabitCellStateDomain.fromWire(state),
    )

fun HabitHeatmapCellDomain.toDto(): HeatmapCellDto =
    HeatmapCellDto(
        date = date,
        state = state.wireValue,
    )

fun HabitPulseDto.toDomain(): HabitPulseDomain =
    HabitPulseDomain(
        kind = HabitPulseKindDomain.fromWire(kind),
        message = message,
        missedConsecutive = missedConsecutive,
        canAdjust = canAdjust,
    )

fun HabitPulseDomain.toDto(): HabitPulseDto =
    HabitPulseDto(
        kind = kind.wireValue,
        message = message,
        missedConsecutive = missedConsecutive,
        canAdjust = canAdjust,
    )

fun HabitHeatmapViewDto.toDomain(): HabitHeatmap =
    HabitHeatmap(
        habit = habit.toDomain(),
        rhythmLabel = rhythmLabel,
        pulse = pulse.toDomain(),
        cells = cells.map { it.toDomain() },
    )

fun HabitHeatmap.toDto(): HabitHeatmapViewDto =
    HabitHeatmapViewDto(
        habit = habit.toDto(),
        rhythmLabel = rhythmLabel,
        pulse = pulse.toDto(),
        cells = cells.map { it.toDto() },
    )

fun HabitDraft.toCreateRequestDto(): HabitCreateRequestDto =
    HabitCreateRequestDto(
        title = title.trim(),
        scheduleKind = scheduleKind.wireValue,
        entryKind = entryKind.wireValue,
        category = category.wireValue,
        routineId = routineId,
        intervalDays = intervalDays,
        daysOfWeek = daysOfWeek,
        dayOfMonth = dayOfMonth,
        targetPerPeriod = targetPerPeriod,
        scheduledDate = scheduledDate,
        scheduledTime = scheduledTime,
        notes = notes,
        source = HabitSource.User.wireValue,
        activeFrom = activeFrom,
        sortOrder = sortOrder,
    )

fun HabitUpdateDraft.toUpdateRequestDto(): HabitUpdateRequestDto =
    HabitUpdateRequestDto(
        title = title?.trim(),
        routineId = routineId,
        clearRoutineId = clearRoutineId,
        entryKind = entryKind?.wireValue,
        category = category?.wireValue,
        scheduleKind = scheduleKind?.wireValue,
        intervalDays = intervalDays,
        daysOfWeek = daysOfWeek,
        dayOfMonth = dayOfMonth,
        clearDayOfMonth = clearDayOfMonth,
        targetPerPeriod = targetPerPeriod,
        clearTargetPerPeriod = clearTargetPerPeriod,
        scheduledDate = scheduledDate,
        scheduledTime = scheduledTime,
        clearScheduledTime = clearScheduledTime,
        notes = notes,
        clearNotes = clearNotes,
        activeFrom = activeFrom,
        sortOrder = sortOrder,
    )
