package app.mealsy.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.mealsy.data.api.ApiModule
import app.mealsy.data.api.MealsyApi
import app.mealsy.data.local.HabitCacheStore
import app.mealsy.data.local.RoomHabitCacheStore
import app.mealsy.data.offline.MealsyDb
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitLogStatus
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Retrofit

@RunWith(RobolectricTestRunner::class)
class HabitsRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var api: MealsyApi
    private lateinit var db: MealsyDb
    private lateinit var cacheStore: HabitCacheStore
    private lateinit var repo: HabitsRepository
    private val json = ApiModule.provideJson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api =
            Retrofit.Builder()
                .baseUrl(server.url("/"))
                .client(OkHttpClient())
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MealsyApi::class.java)

        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MealsyDb::class.java).allowMainThreadQueries().build()
        cacheStore = RoomHabitCacheStore(db.habitCacheDao())
        repo = HabitsRepository(api, cacheStore, json)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    private val samplePlanJson =
        """
        {
          "date": "2026-12-14",
          "timezone": "Europe/Berlin",
          "completed_count": 0,
          "skipped_count": 0,
          "total_count": 1,
          "items": [
            {
              "habit": {
                "id": "h-1",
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
              "status": null
            }
          ]
        }
        """.trimIndent()

    private val sampleHeatmapJson =
        """
        {
          "habits": [
            {
              "habit": {
                "id": "h-1",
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
              "rhythm_label": "Daily · 5 of 7 this week",
              "pulse": {
                "kind": "steady",
                "message": "You are keeping this up well.",
                "missed_consecutive": 0,
                "can_adjust": false
              },
              "cells": [
                {"date": "2026-12-13", "state": "done"},
                {"date": "2026-12-14", "state": "missed"}
              ]
            }
          ]
        }
        """.trimIndent()

    @Test
    fun `refresh persists plan and heatmaps to Room for instant warm load on new instance`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))

            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            // Cold start with fresh in-memory repository reading the same Room DB.
            val freshRepo = HabitsRepository(api, cacheStore, json)
            val cachedPlan = freshRepo.loadCachedPlan("2026-12-14")
            val cachedHeatmaps = freshRepo.loadCachedHeatmaps(42)

            assertNotNull(cachedPlan)
            assertEquals("Morning water", cachedPlan?.items?.first()?.habit?.title)
            assertNotNull(cachedHeatmaps)
            assertEquals(1, cachedHeatmaps?.size)
        }

    @Test
    fun `optimistic toggle updates plan and heatmap immediately and rolls back on HTTP 500`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))
            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            server.enqueue(MockResponse().setResponseCode(500))
            val thrown =
                runCatching {
                    repo.toggleHabitDone(habitId = "h-1", dateIso = "2026-12-14", targetDone = true)
                }.exceptionOrNull()

            assertNotNull(thrown)
            val planAfterRollback = repo.plansByDate.value["2026-12-14"]!!
            assertNull(planAfterRollback.items.first().status)
            assertEquals(0, planAfterRollback.completedCount)
            assertEquals(
                HabitCellStateDomain.Missed,
                repo.heatmaps.value!!.first().cells.last().state,
            )
        }

    @Test
    fun `toggleHabitDone succeeds and persists done status to Room`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))
            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "id": "log-1",
                      "habit_id": "h-1",
                      "log_date": "2026-12-14",
                      "status": "done",
                      "source": "user",
                      "completed_at": "2026-12-14T08:00:00Z",
                      "updated_at": "2026-12-14T08:00:00Z"
                    }
                    """.trimIndent(),
                ),
            )

            repo.toggleHabitDone(habitId = "h-1", dateIso = "2026-12-14", targetDone = true)

            val updatedPlan = repo.plansByDate.value["2026-12-14"]!!
            assertEquals(HabitLogStatus.Done, updatedPlan.items.first().status)
            assertEquals(1, updatedPlan.completedCount)
            assertEquals(HabitCellStateDomain.Done, repo.heatmaps.value!!.first().cells.last().state)

            val request = server.takeRequest()
            assertEquals("/habits/plan?date=2026-12-14", request.path)
            server.takeRequest() // heatmap
            val putRequest = server.takeRequest()
            assertEquals("PUT", putRequest.method)
            assertEquals("/habits/h-1/logs/2026-12-14", putRequest.path)
        }

    @Test
    fun `pauseHabit removes habit optimistically and reverts on failure`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))
            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            // Failure rolls back
            server.enqueue(MockResponse().setResponseCode(500))
            assertTrue(runCatching { repo.pauseHabit("h-1") }.isFailure)
            assertEquals(1, repo.plansByDate.value["2026-12-14"]!!.items.size)
            assertEquals(1, repo.heatmaps.value!!.size)

            // Success removes cleanly
            server.enqueue(MockResponse().setResponseCode(204))
            repo.pauseHabit("h-1")
            assertEquals(0, repo.plansByDate.value["2026-12-14"]!!.items.size)
            assertEquals(0, repo.heatmaps.value!!.size)
        }
}
