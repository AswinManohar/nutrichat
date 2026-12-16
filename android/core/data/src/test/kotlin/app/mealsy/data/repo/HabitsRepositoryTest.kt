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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

    @Test
    fun `concurrent toggle failure on habit A preserves sibling habit B completion in memory and Room`() =
        runTest {
            val twoHabitPlanJson =
                """
                {
                  "date": "2026-12-14",
                  "timezone": "Europe/Berlin",
                  "completed_count": 0,
                  "skipped_count": 0,
                  "total_count": 2,
                  "items": [
                    {
                      "habit": {
                        "id": "h-a",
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
                    },
                    {
                      "habit": {
                        "id": "h-b",
                        "entry_kind": "habit",
                        "title": "Evening walk",
                        "category": "movement",
                        "schedule_kind": "daily",
                        "schedule_label": "Daily · 19:00",
                        "scheduled_time": "19:00:00",
                        "source": "user",
                        "active_from": "2026-12-01",
                        "sort_order": 1
                      },
                      "status": null
                    }
                  ]
                }
                """.trimIndent()
            val twoHabitHeatmapJson =
                """
                {
                  "habits": [
                    {
                      "habit": {
                        "id": "h-a",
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
                      "pulse": { "kind": "steady", "message": "Steady.", "missed_consecutive": 0, "can_adjust": false },
                      "cells": [ {"date": "2026-12-14", "state": "missed"} ]
                    },
                    {
                      "habit": {
                        "id": "h-b",
                        "entry_kind": "habit",
                        "title": "Evening walk",
                        "category": "movement",
                        "schedule_kind": "daily",
                        "schedule_label": "Daily · 19:00",
                        "scheduled_time": "19:00:00",
                        "source": "user",
                        "active_from": "2026-12-01",
                        "sort_order": 1
                      },
                      "rhythm_label": "Daily · 5 of 7 this week",
                      "pulse": { "kind": "steady", "message": "Steady.", "missed_consecutive": 0, "can_adjust": false },
                      "cells": [ {"date": "2026-12-14", "state": "missed"} ]
                    }
                  ]
                }
                """.trimIndent()

            val aRequestStarted = java.util.concurrent.CountDownLatch(1)
            val releaseA = java.util.concurrent.CountDownLatch(1)
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/habits/plan") -> MockResponse().setBody(twoHabitPlanJson)
                            path.startsWith("/habits/heatmap") -> MockResponse().setBody(twoHabitHeatmapJson)
                            path == "/habits/h-a/logs/2026-12-14" -> {
                                aRequestStarted.countDown()
                                releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                MockResponse().setResponseCode(500)
                            }
                            path == "/habits/h-b/logs/2026-12-14" -> {
                                MockResponse().setBody(
                                    """
                                    {
                                      "id": "log-b",
                                      "habit_id": "h-b",
                                      "log_date": "2026-12-14",
                                      "status": "done",
                                      "source": "user",
                                      "completed_at": "2026-12-14T19:00:00Z",
                                      "updated_at": "2026-12-14T19:00:00Z"
                                    }
                                    """.trimIndent(),
                                )
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            // Start Habit A toggle (will suspend on MockWebServer until B completes, then fail with 500)
            val jobA =
                async(Dispatchers.IO) {
                    runCatching { repo.toggleHabitDone("h-a", "2026-12-14", targetDone = true) }
                }
            assertTrue(aRequestStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Concurrently toggle Habit B (succeeds with 200)
            repo.toggleHabitDone("h-b", "2026-12-14", targetDone = true)

            // Now let Habit A fail and roll back
            releaseA.countDown()
            assertTrue(jobA.await().isFailure)

            // Habit A must be rolled back, while Habit B must remain Done!
            val plan = repo.plansByDate.value["2026-12-14"]!!
            assertNull(plan.items.first { it.habit.id == "h-a" }.status)
            assertEquals(HabitLogStatus.Done, plan.items.first { it.habit.id == "h-b" }.status)
            assertEquals(1, plan.completedCount)

            val heatmaps = repo.heatmaps.value!!
            assertEquals(
                HabitCellStateDomain.Missed,
                heatmaps.first { it.habit.id == "h-a" }.cells.single().state,
            )
            assertEquals(
                HabitCellStateDomain.Done,
                heatmaps.first { it.habit.id == "h-b" }.cells.single().state,
            )

            // Room cache must also reflect A=null, B=Done on cold start
            val freshRepo = HabitsRepository(api, cacheStore, json)
            val persistedPlan = freshRepo.loadCachedPlan("2026-12-14")!!
            assertNull(persistedPlan.items.first { it.habit.id == "h-a" }.status)
            assertEquals(HabitLogStatus.Done, persistedPlan.items.first { it.habit.id == "h-b" }.status)
            val persistedHeatmaps = freshRepo.loadCachedHeatmaps(42)!!
            assertEquals(
                HabitCellStateDomain.Done,
                persistedHeatmaps.first { it.habit.id == "h-b" }.cells.single().state,
            )
        }

    @Test
    fun `clearCache wipes both in-memory flows and Room habit_cache`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))
            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            assertNotNull(repo.plansByDate.value["2026-12-14"])
            assertNotNull(repo.heatmaps.value)

            repo.clearCache()

            assertTrue(repo.plansByDate.value.isEmpty())
            assertNull(repo.heatmaps.value)
            assertTrue(repo.routines.value.isEmpty())

            // Cold start with a fresh repository against the same Room DB sees nothing.
            val freshRepo = HabitsRepository(api, cacheStore, json)
            assertNull(freshRepo.loadCachedPlan("2026-12-14"))
            assertNull(freshRepo.loadCachedHeatmaps(42))
        }

    @Test
    fun `in-flight refresh completing after clearCache cannot repopulate memory or Room`() =
        runTest {
            val planStarted = java.util.concurrent.CountDownLatch(1)
            val heatmapStarted = java.util.concurrent.CountDownLatch(1)
            val releaseServer = java.util.concurrent.CountDownLatch(1)
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/habits/plan") -> {
                                planStarted.countDown()
                                releaseServer.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                MockResponse().setBody(samplePlanJson)
                            }
                            path.startsWith("/habits/heatmap") -> {
                                heatmapStarted.countDown()
                                releaseServer.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                MockResponse().setBody(sampleHeatmapJson)
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            repo.bindUser("user-a")
            val planJob = async(Dispatchers.IO) { repo.refreshPlan("2026-12-14") }
            val heatmapJob = async(Dispatchers.IO) { repo.refreshHeatmaps(42) }
            assertTrue(planStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(heatmapStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // User A signs out while both HTTP calls are in flight.
            repo.clearCache()
            releaseServer.countDown()
            planJob.await()
            heatmapJob.await()

            assertTrue(repo.plansByDate.value.isEmpty())
            assertNull(repo.heatmaps.value)
            val freshRepo = HabitsRepository(api, cacheStore, json)
            assertNull(freshRepo.loadCachedPlan("2026-12-14"))
            assertNull(freshRepo.loadCachedHeatmaps(42))
        }

    @Test
    fun `bindUser wipes Room cache on cold launch when cache_owner differs and preserves for same user`() =
        runTest {
            server.enqueue(MockResponse().setBody(samplePlanJson))
            server.enqueue(MockResponse().setBody(sampleHeatmapJson))
            repo.bindUser("user-a")
            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            // Cold launch as SAME user preserves warm Room cache.
            val sameUserRepo = HabitsRepository(api, cacheStore, json)
            sameUserRepo.bindUser("user-a")
            assertNotNull(sameUserRepo.loadCachedPlan("2026-12-14"))
            assertNotNull(sameUserRepo.loadCachedHeatmaps(42))

            // Cold launch as DIFFERENT user (simulating crash mid-sign-out) wipes Room cache.
            val otherUserRepo = HabitsRepository(api, cacheStore, json)
            otherUserRepo.bindUser("user-b")
            assertNull(otherUserRepo.loadCachedPlan("2026-12-14"))
            assertNull(otherUserRepo.loadCachedHeatmaps(42))
            assertEquals("user-b", cacheStore.read(HabitsRepository.CACHE_OWNER_KEY))
        }

    @Test
    fun `rapid double-tap on same habitId serializes mutations and preserves true rollback state`() =
        runTest {
            val requestOrder = java.util.concurrent.CopyOnWriteArrayList<String>()
            var putStarted = java.util.concurrent.CountDownLatch(1)
            var releasePut = java.util.concurrent.CountDownLatch(1)
            var failRequests = true
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/habits/plan") -> MockResponse().setBody(samplePlanJson)
                            path.startsWith("/habits/heatmap") -> MockResponse().setBody(sampleHeatmapJson)
                            path == "/habits/h-1/logs/2026-12-14" && request.method == "PUT" -> {
                                requestOrder.add("PUT")
                                putStarted.countDown()
                                releasePut.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                if (failRequests) {
                                    MockResponse().setResponseCode(500)
                                } else {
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
                                    )
                                }
                            }
                            path == "/habits/h-1/logs/2026-12-14" && request.method == "DELETE" -> {
                                requestOrder.add("DELETE")
                                if (failRequests) MockResponse().setResponseCode(500) else MockResponse().setResponseCode(204)
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            // Rapid double-tap while offline/500: Tap 1 (true) then Tap 2 (false).
            val tap1 = async(Dispatchers.IO) { runCatching { repo.toggleHabitDone("h-1", "2026-12-14", true) } }
            assertTrue(putStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val tap2 = async(Dispatchers.IO) { runCatching { repo.toggleHabitDone("h-1", "2026-12-14", false) } }

            // Let Tap 1 finish (and fail/rollback) before Tap 2 runs.
            releasePut.countDown()
            assertTrue(tap1.await().isFailure)
            assertTrue(tap2.await().isFailure)

            // Strict order: PUT ran before DELETE, and final state is null (never stuck Done).
            assertEquals(listOf("PUT", "DELETE"), requestOrder)
            assertNull(repo.plansByDate.value["2026-12-14"]!!.items.single().status)
            val freshAfterFail = HabitsRepository(api, cacheStore, json)
            assertNull(freshAfterFail.loadCachedPlan("2026-12-14")!!.items.single().status)

            // Rapid double-tap when both succeed: PUT lands strictly before DELETE and state matches server (null).
            requestOrder.clear()
            putStarted = java.util.concurrent.CountDownLatch(1)
            releasePut = java.util.concurrent.CountDownLatch(1)
            failRequests = false
            val okTap1 = async(Dispatchers.IO) { repo.toggleHabitDone("h-1", "2026-12-14", true) }
            assertTrue(putStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val okTap2 = async(Dispatchers.IO) { repo.toggleHabitDone("h-1", "2026-12-14", false) }
            releasePut.countDown()
            okTap1.await()
            okTap2.await()

            assertEquals(listOf("PUT", "DELETE"), requestOrder)
            assertNull(repo.plansByDate.value["2026-12-14"]!!.items.single().status)
            val freshAfterOk = HabitsRepository(api, cacheStore, json)
            assertNull(freshAfterOk.loadCachedPlan("2026-12-14")!!.items.single().status)
        }

    @Test
    fun `cancelled sibling toggle reconciles Room cache while preserving completed sibling`() =
        runTest {
            val twoHabitPlanJson =
                """
                {
                  "date": "2026-12-14",
                  "timezone": "Europe/Berlin",
                  "completed_count": 0,
                  "skipped_count": 0,
                  "total_count": 2,
                  "items": [
                    {
                      "habit": {
                        "id": "h-a",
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
                    },
                    {
                      "habit": {
                        "id": "h-b",
                        "entry_kind": "habit",
                        "title": "Evening walk",
                        "category": "movement",
                        "schedule_kind": "daily",
                        "schedule_label": "Daily · 19:00",
                        "scheduled_time": "19:00:00",
                        "source": "user",
                        "active_from": "2026-12-01",
                        "sort_order": 1
                      },
                      "status": null
                    }
                  ]
                }
                """.trimIndent()
            val twoHabitHeatmapJson =
                """
                {
                  "habits": [
                    {
                      "habit": {
                        "id": "h-a",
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
                      "pulse": { "kind": "steady", "message": "Steady.", "missed_consecutive": 0, "can_adjust": false },
                      "cells": [ {"date": "2026-12-14", "state": "missed"} ]
                    },
                    {
                      "habit": {
                        "id": "h-b",
                        "entry_kind": "habit",
                        "title": "Evening walk",
                        "category": "movement",
                        "schedule_kind": "daily",
                        "schedule_label": "Daily · 19:00",
                        "scheduled_time": "19:00:00",
                        "source": "user",
                        "active_from": "2026-12-01",
                        "sort_order": 1
                      },
                      "rhythm_label": "Daily · 5 of 7 this week",
                      "pulse": { "kind": "steady", "message": "Steady.", "missed_consecutive": 0, "can_adjust": false },
                      "cells": [ {"date": "2026-12-14", "state": "missed"} ]
                    }
                  ]
                }
                """.trimIndent()

            val aStarted = java.util.concurrent.CountDownLatch(1)
            val releaseA = java.util.concurrent.CountDownLatch(1)
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/habits/plan") -> MockResponse().setBody(twoHabitPlanJson)
                            path.startsWith("/habits/heatmap") -> MockResponse().setBody(twoHabitHeatmapJson)
                            path == "/habits/h-a/logs/2026-12-14" -> {
                                aStarted.countDown()
                                releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                MockResponse().setResponseCode(200)
                            }
                            path == "/habits/h-b/logs/2026-12-14" ->
                                MockResponse().setBody(
                                    """
                                    {
                                      "id": "log-b",
                                      "habit_id": "h-b",
                                      "log_date": "2026-12-14",
                                      "status": "done",
                                      "source": "user",
                                      "completed_at": "2026-12-14T19:00:00Z",
                                      "updated_at": "2026-12-14T19:00:00Z"
                                    }
                                    """.trimIndent(),
                                )
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            repo.refreshPlan("2026-12-14")
            repo.refreshHeatmaps(42)

            val jobA = async(Dispatchers.IO) { repo.toggleHabitDone("h-a", "2026-12-14", targetDone = true) }
            assertTrue(aStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Sibling B completes and persists while A is optimistically Done in memory.
            repo.toggleHabitDone("h-b", "2026-12-14", targetDone = true)

            // Cancel A while in flight — NonCancellable rollback must reconcile Room so A is NOT left Done.
            jobA.cancel()
            releaseA.countDown()
            runCatching { jobA.await() }

            val plan = repo.plansByDate.value["2026-12-14"]!!
            assertNull(plan.items.first { it.habit.id == "h-a" }.status)
            assertEquals(HabitLogStatus.Done, plan.items.first { it.habit.id == "h-b" }.status)

            val freshRepo = HabitsRepository(api, cacheStore, json)
            val persistedPlan = freshRepo.loadCachedPlan("2026-12-14")!!
            assertNull(persistedPlan.items.first { it.habit.id == "h-a" }.status)
            assertEquals(HabitLogStatus.Done, persistedPlan.items.first { it.habit.id == "h-b" }.status)
        }
}
