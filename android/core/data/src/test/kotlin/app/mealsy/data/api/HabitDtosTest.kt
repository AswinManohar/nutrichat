package app.mealsy.data.api

import app.mealsy.domain.EntryKind
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitDraft
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.HabitPulseKindDomain
import app.mealsy.domain.HabitUpdateDraft
import app.mealsy.domain.ScheduleKind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitDtosTest {
    private val json = ApiModule.provideJson()

    @Test
    fun `decodes DailyPlanViewDto matching PR-2 wire contract`() {
        val raw =
            """
            {
              "date": "2026-12-14",
              "timezone": "Europe/Berlin",
              "completed_count": 1,
              "skipped_count": 0,
              "total_count": 2,
              "items": [
                {
                  "habit": {
                    "id": "h-1",
                    "routine_id": "r-1",
                    "routine_name": "Morning",
                    "entry_kind": "habit",
                    "title": "Morning water",
                    "category": "hydration",
                    "schedule_kind": "daily",
                    "schedule_label": "Daily · 07:00",
                    "scheduled_time": "07:00:00",
                    "source": "user",
                    "active_from": "2026-12-01",
                    "sort_order": 0
                  },
                  "status": "done",
                  "completed_at": "2026-12-14T07:04:00Z"
                },
                {
                  "habit": {
                    "id": "h-2",
                    "entry_kind": "habit",
                    "title": "Strength workout",
                    "category": "movement",
                    "schedule_kind": "weekly_target",
                    "schedule_label": "3x a week",
                    "target_per_period": 3,
                    "source": "coach",
                    "active_from": "2026-12-01",
                    "sort_order": 1
                  },
                  "status": null,
                  "period_done": 2,
                  "period_target": 3
                }
              ]
            }
            """.trimIndent()

        val plan = json.decodeFromString<DailyPlanViewDto>(raw).toDomain()
        assertEquals("2026-12-14", plan.date)
        assertEquals("Europe/Berlin", plan.timezone)
        assertEquals(1, plan.completedCount)
        assertEquals(2, plan.totalCount)
        assertEquals(2, plan.items.size)
        assertEquals(HabitLogStatus.Done, plan.items[0].status)
        assertEquals("07:00", plan.items[0].habit.scheduledTimeHHmm())
        assertEquals(HabitCategory.Hydration, plan.items[0].habit.category)
        assertNull(plan.items[1].status)
        assertEquals(ScheduleKind.WeeklyTarget, plan.items[1].habit.scheduleKind)
        assertEquals(2, plan.items[1].periodDone)
        assertEquals(3, plan.items[1].periodTarget)
    }

    @Test
    fun `decodes HabitHeatmapResponseDto with pulse and rest cells`() {
        val raw =
            """
            {
              "habits": [
                {
                  "habit": {
                    "id": "h-2",
                    "entry_kind": "habit",
                    "title": "Evening walk",
                    "category": "movement",
                    "schedule_kind": "every_n_days",
                    "schedule_label": "Every other day · 19:30",
                    "interval_days": 2,
                    "scheduled_time": "19:30:00",
                    "source": "user",
                    "active_from": "2026-11-01",
                    "sort_order": 0
                  },
                  "rhythm_label": "Every other day · On rhythm",
                  "pulse": {
                    "kind": "fading",
                    "message": "Skipped for 4 scheduled days. Still want to keep this?",
                    "missed_consecutive": 4,
                    "can_adjust": true
                  },
                  "cells": [
                    {"date": "2026-12-12", "state": "done"},
                    {"date": "2026-12-13", "state": "rest"},
                    {"date": "2026-12-14", "state": "missed"}
                  ]
                }
              ]
            }
            """.trimIndent()

        val heatmaps = json.decodeFromString<HabitHeatmapResponseDto>(raw).habits.map { it.toDomain() }
        assertEquals(1, heatmaps.size)
        val hm = heatmaps.first()
        assertEquals("Every other day · On rhythm", hm.rhythmLabel)
        assertEquals(HabitPulseKindDomain.Fading, hm.pulse.kind)
        assertTrue(hm.pulse.canAdjust)
        assertEquals(4, hm.pulse.missedConsecutive)
        assertEquals(
            listOf(HabitCellStateDomain.Done, HabitCellStateDomain.Rest, HabitCellStateDomain.Missed),
            hm.cells.map { it.state },
        )
    }

    @Test
    fun `HabitCreateRequestDto serializes exact snake_case fields for PR-2`() {
        val draft =
            HabitDraft(
                title = "Pantry check",
                scheduleKind = ScheduleKind.Once,
                entryKind = EntryKind.DailyPlan,
                category = HabitCategory.Nutrition,
                scheduledDate = "2026-12-20",
                scheduledTime = "10:00",
            )
        val encoded = json.parseToJsonElement(json.encodeToString(draft.toCreateRequestDto())).jsonObject
        assertEquals("Pantry check", encoded["title"]?.jsonPrimitive?.content)
        assertEquals("once", encoded["schedule_kind"]?.jsonPrimitive?.content)
        assertEquals("daily_plan", encoded["entry_kind"]?.jsonPrimitive?.content)
        assertEquals("nutrition", encoded["category"]?.jsonPrimitive?.content)
        assertEquals("2026-12-20", encoded["scheduled_date"]?.jsonPrimitive?.content)
        assertEquals("10:00", encoded["scheduled_time"]?.jsonPrimitive?.content)
        assertEquals("user", encoded["source"]?.jsonPrimitive?.content)
        assertFalse(encoded.containsKey("interval_days"))
    }

    @Test
    fun `HabitUpdateRequestDto emits explicit null only for cleared fields`() {
        val draft =
            HabitUpdateDraft(
                title = "Evening walk",
                clearScheduledTime = true,
                scheduleKind = ScheduleKind.Monthly,
                targetPerPeriod = 2,
                clearDayOfMonth = true,
            )
        val encoded = json.parseToJsonElement(json.encodeToString(draft.toUpdateRequestDto())).jsonObject
        assertEquals("Evening walk", encoded["title"]?.jsonPrimitive?.content)
        assertTrue(encoded.containsKey("scheduled_time"))
        assertEquals(JsonNull, encoded["scheduled_time"])
        assertTrue(encoded.containsKey("day_of_month"))
        assertEquals(JsonNull, encoded["day_of_month"])
        assertEquals("2", encoded["target_per_period"]?.jsonPrimitive?.content)
        assertFalse(encoded.containsKey("notes"))
        assertFalse(encoded.containsKey("interval_days"))
    }
}
