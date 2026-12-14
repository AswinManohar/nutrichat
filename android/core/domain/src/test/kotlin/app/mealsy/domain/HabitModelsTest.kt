package app.mealsy.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HabitModelsTest {
    @Test
    fun `wire enum parsing round-trips known values and degrades safely on unknown values`() {
        EntryKind.entries.forEach { assertEquals(it, EntryKind.fromWire(it.wireValue)) }
        assertEquals(EntryKind.Habit, EntryKind.fromWire("unknown"))

        HabitCategory.entries.forEach { assertEquals(it, HabitCategory.fromWire(it.wireValue)) }
        assertEquals(HabitCategory.Custom, HabitCategory.fromWire("unknown"))

        ScheduleKind.entries.forEach { assertEquals(it, ScheduleKind.fromWire(it.wireValue)) }
        assertEquals(ScheduleKind.Daily, ScheduleKind.fromWire("unknown"))

        HabitLogStatus.entries.forEach { assertEquals(it, HabitLogStatus.fromWire(it.wireValue)) }
        assertNull(HabitLogStatus.fromWire("unknown"))

        HabitSource.entries.forEach { assertEquals(it, HabitSource.fromWire(it.wireValue)) }
        assertEquals(HabitSource.User, HabitSource.fromWire("unknown"))

        HabitCellStateDomain.entries.forEach { assertEquals(it, HabitCellStateDomain.fromWire(it.wireValue)) }
        assertEquals(HabitCellStateDomain.Missed, HabitCellStateDomain.fromWire("unknown"))

        HabitPulseKindDomain.entries.forEach { assertEquals(it, HabitPulseKindDomain.fromWire(it.wireValue)) }
        assertEquals(HabitPulseKindDomain.New, HabitPulseKindDomain.fromWire("unknown"))
    }

    @Test
    fun `scheduledTimeHHmm trims Python seconds and frequencyChipLabel strips time suffix`() {
        val timed =
            Habit(
                id = "h1",
                title = "Morning water",
                scheduleKind = ScheduleKind.Daily,
                scheduleLabel = "Daily · 07:00",
                scheduledTime = "07:00:00",
                activeFrom = "2026-12-01",
            )
        assertEquals("07:00", timed.scheduledTimeHHmm())
        assertEquals("Daily", timed.frequencyChipLabel())

        val monthlyTimed =
            Habit(
                id = "h2",
                title = "Pantry reset",
                scheduleKind = ScheduleKind.Monthly,
                scheduleLabel = "Monthly · 1st · 09:30",
                dayOfMonth = 1,
                scheduledTime = "09:30",
                activeFrom = "2026-12-01",
            )
        assertEquals("09:30", monthlyTimed.scheduledTimeHHmm())
        assertEquals("Monthly · 1st", monthlyTimed.frequencyChipLabel())

        val untimed =
            Habit(
                id = "h3",
                title = "Evening walk",
                scheduleKind = ScheduleKind.EveryNDays,
                scheduleLabel = "Every other day",
                intervalDays = 2,
                scheduledTime = null,
                activeFrom = "2026-12-01",
            )
        assertNull(untimed.scheduledTimeHHmm())
        assertEquals("Every other day", untimed.frequencyChipLabel())
    }
}
