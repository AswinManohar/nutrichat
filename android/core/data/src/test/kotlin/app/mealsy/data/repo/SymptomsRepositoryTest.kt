package app.mealsy.data.repo

import app.mealsy.data.api.AuthInterceptor
import app.mealsy.data.api.MealsyApi
import app.mealsy.data.api.TokenProvider
import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.PatchValue
import app.mealsy.domain.SymptomUpdate
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** MockWebServer-backed tests for [SymptomsRepository]. */
class SymptomsRepositoryTest {
    private lateinit var server: MockWebServer
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    private val symptomRowJson =
        """
        {
          "symptom_id": "sym-1",
          "symptom_slug": "headache",
          "label": "Headache",
          "severity": 6,
          "severity_band": "moderate",
          "logged_on": "2026-12-25",
          "logged_at_time": "14:30:00",
          "duration_min": 45,
          "body_sites": [{"region": "head", "side": "left"}],
          "note": "After lunch",
          "source": "app"
        }
        """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val fixedClock: Clock = Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC)

    private fun buildRepository(clock: Clock = fixedClock): SymptomsRepository {
        val client =
            OkHttpClient.Builder()
                .addInterceptor(AuthInterceptor(TokenProvider { "token" }))
                .build()
        val api =
            Retrofit.Builder()
                .baseUrl(server.url("/"))
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MealsyApi::class.java)
        return SymptomsRepository(api, clock)
    }

    @Test
    fun `list maps full symptom row and forwards start and end query params`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("[$symptomRowJson]"))

            val rows =
                buildRepository().list(
                    start = LocalDate.of(2026, 12, 1),
                    end = LocalDate.of(2026, 12, 25),
                )

            val request = server.takeRequest()
            assertTrue(request.path?.contains("start=2026-12-01") == true)
            assertTrue(request.path?.contains("end=2026-12-25") == true)
            assertEquals(1, rows.size)
            val row = rows.single()
            assertEquals("sym-1", row.symptomId)
            assertEquals("headache", row.symptomSlug)
            assertEquals(6, row.severity)
            assertEquals("moderate", row.severityBand)
            assertEquals(LocalDate.of(2026, 12, 25), row.loggedOn)
            assertEquals(LocalTime.of(14, 30), row.loggedAtTime)
            assertEquals(45, row.durationMin)
            assertEquals(BodyRegion.Head, row.bodySites.single().region)
            assertEquals(BodySide.Left, row.bodySites.single().side)
            assertEquals("After lunch", row.note)
            assertEquals("app", row.source)
        }

    @Test
    fun `list handles null severity and coach source without crashing`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    [{
                      "symptom_id": "sym-2",
                      "symptom_slug": "nausea",
                      "label": "Nausea",
                      "severity": null,
                      "severity_band": null,
                      "logged_on": "2026-12-24",
                      "logged_at_time": null,
                      "duration_min": null,
                      "body_sites": [],
                      "note": null,
                      "source": "coach"
                    }]
                    """.trimIndent(),
                ),
            )

            val row = buildRepository().list().single()

            assertNull(row.severity)
            assertNull(row.severityBand)
            assertNull(row.loggedAtTime)
            assertTrue(row.isFromCoach)
        }

    @Test
    fun `create posts trimmed label and omits unset optional fields`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(201).setBody(symptomRowJson))

            buildRepository().create(NewSymptomLog(label = "  Headache  "))

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/symptoms", request.path)
            val body = request.body.readUtf8()
            assertTrue(body.contains("\"label\":\"Headache\""))
            assertFalse(body.contains("severity"))
            assertFalse(body.contains("duration_min"))
            assertFalse(body.contains("note"))
        }

    @Test
    fun `update sends set, explicit null clear, and empty object accurately`() =
        runBlocking {
            val repo = buildRepository()
            server.enqueue(MockResponse().setResponseCode(200).setBody(symptomRowJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(symptomRowJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(symptomRowJson))

            repo.update("sym-1", SymptomUpdate(severity = PatchValue.Set(6)))
            assertEquals("{\"severity\":6}", server.takeRequest().body.readUtf8())

            repo.update("sym-1", SymptomUpdate(severity = PatchValue.Clear))
            assertEquals("{\"severity\":null}", server.takeRequest().body.readUtf8())

            repo.update("sym-1", SymptomUpdate())
            assertEquals("{}", server.takeRequest().body.readUtf8())
        }

    @Test
    fun `delete calls DELETE on symptom id`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(204))

            buildRepository().delete("sym-1")

            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/symptoms/sym-1", request.path)
        }

    @Test
    fun `suggestions maps recent, catalog, and severity_bands`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "recent": [{"slug": "headache", "label": "Headache"}],
                      "catalog": {"Digestive": [{"slug": "bloating", "label": "Bloating"}]},
                      "severity_bands": [
                        {"band": "mild", "min": 1, "max": 3},
                        {"band": "moderate", "min": 4, "max": 6},
                        {"band": "severe", "min": 7, "max": 10}
                      ]
                    }
                    """.trimIndent(),
                ),
            )

            val result = buildRepository().suggestions()

            assertEquals(listOf("headache"), result.recent.map { it.slug })
            assertEquals(listOf("bloating"), result.catalog["Digestive"]?.map { it.slug })
            assertEquals(listOf("mild", "moderate", "severe"), result.severityBands.map { it.band })
        }

    @Test
    fun `refreshTodayCount updates todayCount and clearCache wipes it`() =
        runBlocking {
            val repo = buildRepository()
            val today = LocalDate.of(2026, 12, 25)
            server.enqueue(MockResponse().setResponseCode(200).setBody("[$symptomRowJson]"))

            val count = repo.refreshTodayCount(today)

            assertEquals(1, count)
            assertEquals(1, repo.todayCount.value)
            val request = server.takeRequest()
            assertTrue(request.path?.contains("start=2026-12-25") == true)
            assertTrue(request.path?.contains("end=2026-12-25") == true)

            repo.clearCache()
            assertNull(repo.todayCount.value)
        }

    @Test
    fun `list uses injected clock to compute todayCount`() =
        runBlocking {
            val dec25Clock = Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC)
            val dec26Clock = Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC)
            server.enqueue(MockResponse().setResponseCode(200).setBody("[$symptomRowJson]"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("[$symptomRowJson]"))

            val repoDec25 = buildRepository(dec25Clock)
            repoDec25.list()
            assertEquals(1, repoDec25.todayCount.value)

            val repoDec26 = buildRepository(dec26Clock)
            repoDec26.list()
            assertEquals(0, repoDec26.todayCount.value)
        }

    @Test
    fun `list drops todayCount write when clearCache runs during in-flight request`() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        entered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        return MockResponse().setResponseCode(200).setBody("[$symptomRowJson]")
                    }
                }
            val repo = buildRepository()
            val epochBefore = repo.currentCacheEpoch()

            val job = async(Dispatchers.IO) { repo.list() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            repo.clearCache()
            assertEquals(epochBefore + 1, repo.currentCacheEpoch())
            release.countDown()
            job.await()

            assertNull(repo.todayCount.value)
        }

    @Test
    fun `create drops todayCount increment when clearCache runs during in-flight request`() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.method == "POST") {
                            entered.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            return MockResponse().setResponseCode(201).setBody(symptomRowJson)
                        }
                        return MockResponse().setResponseCode(200).setBody("[$symptomRowJson]")
                    }
                }
            val repo = buildRepository()
            repo.refreshTodayCount(LocalDate.of(2026, 12, 25))
            assertEquals(1, repo.todayCount.value)

            val job = async(Dispatchers.IO) { repo.create(NewSymptomLog(label = "Headache")) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            repo.clearCache()
            release.countDown()
            job.await()

            assertNull(repo.todayCount.value)
        }

    @Test
    fun `create increments todayCount atomically only for clock today`() =
        runBlocking {
            val repo = buildRepository()
            val yesterdayJson = symptomRowJson.replace("2026-12-25", "2026-12-24")
            server.enqueue(MockResponse().setResponseCode(200).setBody("[$symptomRowJson]"))
            server.enqueue(MockResponse().setResponseCode(201).setBody(yesterdayJson))
            server.enqueue(MockResponse().setResponseCode(201).setBody(symptomRowJson))

            repo.refreshTodayCount(LocalDate.of(2026, 12, 25))
            assertEquals(1, repo.todayCount.value)

            repo.create(NewSymptomLog(label = "Headache", loggedOn = LocalDate.of(2026, 12, 24)))
            assertEquals(1, repo.todayCount.value)

            repo.create(NewSymptomLog(label = "Headache", loggedOn = LocalDate.of(2026, 12, 25)))
            assertEquals(2, repo.todayCount.value)
        }
}
