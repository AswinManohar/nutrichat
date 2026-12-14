package app.mealsy.domain

/**
 * Distinguishes a recurring habit rule from a one-off daily-plan entry.
 *
 * Wire values match `EntryKind` in `src/backend/habits/service.py`.
 */
enum class EntryKind(val wireValue: String) {
    Habit("habit"),
    DailyPlan("daily_plan"),
    ;

    companion object {
        fun fromWire(value: String): EntryKind = entries.firstOrNull { it.wireValue == value } ?: Habit
    }
}

/**
 * Semantic category controlling a habit's pastel icon chip on Android.
 *
 * Wire values match `HabitCategory` in `src/backend/habits/service.py`.
 */
enum class HabitCategory(val wireValue: String) {
    Hydration("hydration"),
    Movement("movement"),
    Nutrition("nutrition"),
    Mindfulness("mindfulness"),
    Sleep("sleep"),
    Hygiene("hygiene"),
    Custom("custom"),
    ;

    companion object {
        fun fromWire(value: String): HabitCategory = entries.firstOrNull { it.wireValue == value } ?: Custom
    }
}

/**
 * Recurrence pattern for a habit or one-off daily-plan item.
 *
 * Wire values match `ScheduleKind` in `src/backend/habits/service.py`.
 */
enum class ScheduleKind(val wireValue: String) {
    Daily("daily"),
    Weekdays("weekdays"),
    EveryNDays("every_n_days"),
    CustomDays("custom_days"),
    WeeklyTarget("weekly_target"),
    Monthly("monthly"),
    Once("once"),
    ;

    companion object {
        fun fromWire(value: String): ScheduleKind = entries.firstOrNull { it.wireValue == value } ?: Daily
    }
}

/**
 * Binary completion state recorded in `habit_log`.
 *
 * Wire values match `LogStatus` in `src/backend/habits/service.py`.
 */
enum class HabitLogStatus(val wireValue: String) {
    Done("done"),
    Skipped("skipped"),
    ;

    companion object {
        fun fromWire(value: String): HabitLogStatus? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * Origin of a habit definition or completion record.
 *
 * Wire values match `HabitSource` in `src/backend/habits/service.py`.
 */
enum class HabitSource(val wireValue: String) {
    User("user"),
    Coach("coach"),
    ;

    companion object {
        fun fromWire(value: String): HabitSource = entries.firstOrNull { it.wireValue == value } ?: User
    }
}

/**
 * Single-day state in a habit's consistency heatmap.
 *
 * Wire values match `CellState` in `src/backend/habits/service.py`.
 */
enum class HabitCellStateDomain(val wireValue: String) {
    Done("done"),
    Missed("missed"),
    Rest("rest"),
    Future("future"),
    ;

    companion object {
        fun fromWire(value: String): HabitCellStateDomain = entries.firstOrNull { it.wireValue == value } ?: Missed
    }
}

/**
 * Deterministic rhythm pulse evaluated by the backend for a habit.
 *
 * Wire values match `PulseKind` in `src/backend/habits/service.py`.
 */
enum class HabitPulseKindDomain(val wireValue: String) {
    Steady("steady"),
    Building("building"),
    Fading("fading"),
    New("new"),
    ;

    companion object {
        fun fromWire(value: String): HabitPulseKindDomain = entries.firstOrNull { it.wireValue == value } ?: New
    }
}

/**
 * Optional named routine group returned by `/routines`.
 */
data class Routine(
    val id: String,
    val name: String,
    val icon: String? = null,
    val sortOrder: Int = 0,
    val archivedAt: String? = null,
    val createdAt: String,
    val updatedAt: String,
)

/**
 * A recurring habit or one-off daily-plan item returned by `/habits`.
 */
data class Habit(
    val id: String,
    val routineId: String? = null,
    val routineName: String? = null,
    val entryKind: EntryKind = EntryKind.Habit,
    val title: String,
    val category: HabitCategory = HabitCategory.Custom,
    val scheduleKind: ScheduleKind = ScheduleKind.Daily,
    val scheduleLabel: String,
    val intervalDays: Int? = null,
    val daysOfWeek: List<Int>? = null,
    val dayOfMonth: Int? = null,
    val targetPerPeriod: Int? = null,
    val scheduledDate: String? = null,
    val scheduledTime: String? = null,
    val notes: String? = null,
    val source: HabitSource = HabitSource.User,
    val activeFrom: String,
    val archivedAt: String? = null,
    val sortOrder: Int = 0,
) {
    /**
     * Returns [scheduledTime] formatted as `HH:MM` (stripping trailing `:SS`
     * seconds that Python `datetime.time` emits over JSON), or `null` when
     * unset.
     */
    fun scheduledTimeHHmm(): String? {
        val raw = scheduledTime?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return if (raw.length >= 5) raw.substring(0, 5) else raw
    }

    /**
     * Returns the base frequency phrase without the trailing `· HH:MM` time
     * suffix, suitable for the compact frequency chip on consistency cards.
     */
    fun frequencyChipLabel(): String {
        val time = scheduledTimeHHmm() ?: return scheduleLabel
        val suffix = " · $time"
        return if (scheduleLabel.endsWith(suffix)) {
            scheduleLabel.removeSuffix(suffix)
        } else {
            scheduleLabel
        }
    }
}

/**
 * Single-day completion or skip entry returned by `PUT /habits/{id}/logs/{date}`.
 */
data class HabitLog(
    val id: String,
    val habitId: String,
    val logDate: String,
    val status: HabitLogStatus,
    val source: HabitSource,
    val completedAt: String,
    val updatedAt: String,
)

/**
 * One scheduled habit or daily-plan item inside [DailyPlan].
 */
data class DailyPlanItem(
    val habit: Habit,
    val status: HabitLogStatus? = null,
    val completedAt: String? = null,
    val periodDone: Int? = null,
    val periodTarget: Int? = null,
) {
    val isDone: Boolean get() = status == HabitLogStatus.Done
    val isSkipped: Boolean get() = status == HabitLogStatus.Skipped
}

/**
 * All scheduled habits and daily-plan items for one local calendar date.
 */
data class DailyPlan(
    val date: String,
    val timezone: String,
    val items: List<DailyPlanItem> = emptyList(),
    val completedCount: Int = 0,
    val skippedCount: Int = 0,
    val totalCount: Int = 0,
)

/**
 * One day cell inside [HabitHeatmap].
 */
data class HabitHeatmapCellDomain(
    val date: String,
    val state: HabitCellStateDomain,
)

/**
 * Inline deterministic affirmation or gentle fading check-in for a habit.
 */
data class HabitPulseDomain(
    val kind: HabitPulseKindDomain,
    val message: String,
    val missedConsecutive: Int = 0,
    val canAdjust: Boolean = false,
)

/**
 * Habit metadata, rhythm copy, pulse state, and recent heatmap cells for the
 * Habits tab.
 */
data class HabitHeatmap(
    val habit: Habit,
    val rhythmLabel: String,
    val pulse: HabitPulseDomain,
    val cells: List<HabitHeatmapCellDomain> = emptyList(),
)

/**
 * Input draft for creating a new habit or one-off daily-plan item via
 * `POST /habits`.
 */
data class HabitDraft(
    val title: String,
    val scheduleKind: ScheduleKind = ScheduleKind.Daily,
    val entryKind: EntryKind = EntryKind.Habit,
    val category: HabitCategory = HabitCategory.Custom,
    val routineId: String? = null,
    val intervalDays: Int? = null,
    val daysOfWeek: List<Int>? = null,
    val dayOfMonth: Int? = null,
    val targetPerPeriod: Int? = null,
    val scheduledDate: String? = null,
    val scheduledTime: String? = null,
    val notes: String? = null,
    val activeFrom: String? = null,
    val sortOrder: Int = 0,
)

/**
 * Partial update draft for `PATCH /habits/{habit_id}`.
 *
 * Non-null properties are serialized into the request JSON. Explicit `clear*`
 * flags emit `null` for nullable fields that the user explicitly cleared (e.g.
 * removing a time anchor or switching monthly mode between fixed day and
 * flexible count).
 */
data class HabitUpdateDraft(
    val title: String? = null,
    val routineId: String? = null,
    val clearRoutineId: Boolean = false,
    val entryKind: EntryKind? = null,
    val category: HabitCategory? = null,
    val scheduleKind: ScheduleKind? = null,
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
