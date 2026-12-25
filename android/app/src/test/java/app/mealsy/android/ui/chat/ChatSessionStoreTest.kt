package app.mealsy.android.ui.chat

import app.mealsy.android.ui.symptoms.SymptomSaveError
import app.mealsy.android.util.ConnectivityObserver
import app.mealsy.data.api.AuthInterceptor
import app.mealsy.data.api.MealsyApi
import app.mealsy.data.api.TokenProvider
import app.mealsy.data.auth.AuthGateway
import app.mealsy.data.auth.ProfileMetadata
import app.mealsy.data.auth.SessionManager
import app.mealsy.data.auth.SessionState
import app.mealsy.data.offline.DroppedLogStore
import app.mealsy.data.offline.PendingLogQueue
import app.mealsy.data.repo.ChatRepository
import app.mealsy.data.repo.HabitsRepository
import app.mealsy.data.repo.MyMealsRefreshSignal
import app.mealsy.data.repo.MyMealsRepository
import app.mealsy.data.repo.SymptomsRepository
import app.mealsy.data.repo.TodayRefreshSignal
import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.BodySite
import app.mealsy.domain.CoachAction
import app.mealsy.domain.NewSymptomLog
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class RoutineTestConnectivity : ConnectivityObserver {
    override val isOnline: Flow<Boolean> = flowOf(true)
}

private class RoutineTestAuthGateway(initial: SessionState = SessionState.SignedIn("user-1")) : AuthGateway {
    override val sessionState = MutableStateFlow(initial)

    override suspend fun signInWithMagicLink(email: String) = Unit

    override suspend fun signInWithGoogle(activity: android.app.Activity) = Unit

    override suspend fun refreshCurrentSession(): String? = null

    override fun currentAccessTokenOrNull(): String? = null

    override suspend fun signOut() = Unit

    override suspend fun updateProfileMetadata(
        firstName: String,
        goalFocus: String,
    ) = Unit

    override suspend fun currentProfileMetadata(): ProfileMetadata? = null
}

private class RoutineTestPendingQueue : PendingLogQueue {
    override suspend fun enqueue(
        clientRequestId: String,
        payloadJson: String,
    ) = Unit
}

private class RoutineTestDroppedStore : DroppedLogStore {
    override suspend fun markDropped() = Unit

    override suspend fun consumeDropped(): Int = 0
}

/**
 * Unit tests for PR-6 [ChatSessionStore] behaviors: inline [ChatMsg.RoutineCard]
 * emission, background [HabitsRepository.refreshAll], [ChatSessionStore.undoRoutineCard]
 * rollback, forward-compatible unknown action handling, and one-shot `draftPrefill`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionStoreTest {
    private lateinit var server: MockWebServer
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }
    private val fixedClock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun buildApi(): MealsyApi {
        val client =
            OkHttpClient.Builder()
                .addInterceptor(AuthInterceptor(TokenProvider { "token" }))
                .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.NANOSECONDS))
                .build()
        return Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MealsyApi::class.java)
    }

    private fun buildFixture(
        authGateway: RoutineTestAuthGateway = RoutineTestAuthGateway(),
        clock: Clock = fixedClock,
    ): Pair<ChatSessionStore, HabitsRepository> {
        val (store, habitsRepo, _) = buildFixtureWithSymptoms(authGateway, clock)
        return store to habitsRepo
    }

    private fun buildFixtureWithSymptoms(
        authGateway: RoutineTestAuthGateway = RoutineTestAuthGateway(),
        clock: Clock = fixedClock,
    ): Triple<ChatSessionStore, HabitsRepository, SymptomsRepository> {
        val api = buildApi()
        val todaySignal = TodayRefreshSignal()
        val chatRepo =
            ChatRepository(
                api = api,
                conversationIdStore = fakeConversationIdStore(),
                pendingLogQueue = RoutineTestPendingQueue(),
                json = json,
                todayRefreshSignal = todaySignal,
            )
        val habitsRepo = HabitsRepository(api, fakeHabitCacheStore(), json)
        val symptomsRepo = SymptomsRepository(api, clock)
        val store =
            ChatSessionStore(
                repository = chatRepo,
                connectivity = RoutineTestConnectivity(),
                myMealsRepository = MyMealsRepository(api, todaySignal, MyMealsRefreshSignal()),
                habitsRepository = habitsRepo,
                symptomsRepository = symptomsRepo,
                droppedLogStore = RoutineTestDroppedStore(),
                sessionManager = SessionManager(authGateway),
                scope = CoroutineScope(Dispatchers.Unconfined),
                clock = clock,
            )
        return Triple(store, habitsRepo, symptomsRepo)
    }

    @Test
    fun `routine_saved appends RoutineCard after Coach bubble and refreshes HabitsRepository`() =
        runBlocking {
            val paths = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        paths.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(ROUTINE_SAVED_REPLY)
                            path.startsWith("/habits/plan") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_PLAN_BODY)
                            path.startsWith("/habits/heatmap") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_HEATMAP_BODY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, habitsRepo) = buildFixture()
            store.attach().join()

            store.send("Build me a morning routine").join()
            store.lastHabitsRefreshJob.join()

            val msgs = store.messages.value
            assertEquals(3, msgs.size)
            assertTrue(msgs[0] is ChatMsg.User)
            assertTrue(msgs[1] is ChatMsg.Coach)
            val routineCard = msgs[2] as ChatMsg.RoutineCard
            val saved = routineCard.action as CoachAction.RoutineSaved
            assertEquals("Morning", saved.routineName)
            assertEquals(listOf("h-1", "h-2"), saved.habits.map { it.habitId })
            assertFalse(routineCard.undone)
            assertFalse(routineCard.undoing)

            // HabitsRepository was refreshed asynchronously for the Plan tab.
            assertTrue(paths.any { it == "GET /habits/plan?date=2026-12-14" })
            assertTrue(paths.any { it.startsWith("GET /habits/heatmap") })
            assertNotNull(habitsRepo.plansByDate.value["2026-12-14"])
            assertNotNull(habitsRepo.heatmaps.value)
        }

    @Test
    fun `undoRoutineCard for RoutineSaved archives all created habits and marks card undone`() =
        runBlocking {
            val archivedIds = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(ROUTINE_SAVED_REPLY)
                            request.method == "DELETE" && path.startsWith("/habits/") -> {
                                archivedIds.add(path.removePrefix("/habits/"))
                                MockResponse().setResponseCode(204)
                            }
                            path.startsWith("/habits/plan") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_PLAN_BODY)
                            path.startsWith("/habits/heatmap") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_HEATMAP_BODY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("Build me a morning routine").join()
            store.lastHabitsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.RoutineCard
            val toastDeferred = async { withTimeoutOrNull(1_000) { store.toasts.first() } }
            yield()

            store.undoRoutineCard(card.id)?.join()
            store.lastHabitsRefreshJob.join()

            assertEquals(listOf("h-1", "h-2"), archivedIds)
            val updated = store.messages.value.last() as ChatMsg.RoutineCard
            assertTrue(updated.undone)
            assertFalse(updated.undoing)
            assertEquals("Removed from your plan.", toastDeferred.await())

            // Second tap on an already-undone card is a no-op.
            assertNull(store.undoRoutineCard(card.id))
        }

    @Test
    fun `undoRoutineCard for HabitLogged deletes the habit log and marks card undone`() =
        runBlocking {
            val deletedLogPaths = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(HABIT_LOGGED_REPLY)
                            request.method == "DELETE" && path.contains("/logs/") -> {
                                deletedLogPaths.add(path)
                                MockResponse().setResponseCode(204)
                            }
                            path.startsWith("/habits/plan") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_PLAN_BODY)
                            path.startsWith("/habits/heatmap") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_HEATMAP_BODY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("I drank my morning water").join()
            store.lastHabitsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.RoutineCard
            assertTrue(card.action is CoachAction.HabitLogged)

            store.undoRoutineCard(card.id)?.join()
            store.lastHabitsRefreshJob.join()

            assertEquals(listOf("/habits/h-1/logs/2026-12-14"), deletedLogPaths)
            val updated = store.messages.value.last() as ChatMsg.RoutineCard
            assertTrue(updated.undone)
            assertFalse(updated.undoing)
        }

    @Test
    fun `undoRoutineCard reverts undoing state on failure so user can retry`() =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(ROUTINE_SAVED_REPLY)
                            request.method == "DELETE" && path.startsWith("/habits/") ->
                                MockResponse().setResponseCode(500)
                            path.startsWith("/habits/plan") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_PLAN_BODY)
                            path.startsWith("/habits/heatmap") ->
                                MockResponse().setResponseCode(200).setBody(SAMPLE_HEATMAP_BODY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("Build me a morning routine").join()
            store.lastHabitsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.RoutineCard
            store.undoRoutineCard(card.id)?.join()

            val afterFail = store.messages.value.last() as ChatMsg.RoutineCard
            assertFalse(afterFail.undone)
            assertFalse(afterFail.undoing)
        }

    @Test
    fun `symptom_logged appends SymptomCard, supports rating via PATCH, and undo via DELETE`() =
        runBlocking {
            val requests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        requests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_LOGGED_REPLY)
                            request.method == "PATCH" && path == "/symptoms/sym-1" -> {
                                assertEquals("{\"severity\":7}", request.body.readUtf8())
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_RATED_BODY)
                            }
                            request.method == "DELETE" && path == "/symptoms/sym-1" ->
                                MockResponse().setResponseCode(204)
                            path.startsWith("/symptoms?") ->
                                MockResponse().setResponseCode(200).setBody("[]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My head is pounding").join()
            store.lastSymptomsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.SymptomCard
            assertEquals("sym-1", card.action.symptomId)
            assertEquals("Headache", card.action.label)
            assertNull(card.severity)
            assertTrue(requests.any { it.startsWith("GET /symptoms?start=") })

            store.rateSymptomCard(card.id, 7)?.join()
            val rated = store.messages.value.last() as ChatMsg.SymptomCard
            assertEquals(7, rated.severity)
            assertEquals("severe", rated.severityBand)
            assertFalse(rated.rating)

            store.undoSymptomCard(card.id)?.join()
            val undone = store.messages.value.last() as ChatMsg.SymptomCard
            assertTrue(undone.undone)
            assertFalse(undone.undoing)
            assertNull(store.undoSymptomCard(card.id))
            assertTrue(requests.contains("PATCH /symptoms/sym-1"))
            assertTrue(requests.contains("DELETE /symptoms/sym-1"))
        }

    @Test
    fun `rateSymptomCard bails out while undo is in flight or completed`() =
        runBlocking {
            val deleteEntered = CountDownLatch(1)
            val deleteRelease = CountDownLatch(1)
            val patchCalls = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_LOGGED_REPLY)
                            request.method == "PATCH" && path == "/symptoms/sym-1" -> {
                                patchCalls.add(path)
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_RATED_BODY)
                            }
                            request.method == "DELETE" && path == "/symptoms/sym-1" -> {
                                deleteEntered.countDown()
                                deleteRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(204)
                            }
                            path.startsWith("/symptoms?") ->
                                MockResponse().setResponseCode(200).setBody("[]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My head is pounding").join()
            store.lastSymptomsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.SymptomCard
            var rateSucceeded = false
            val undoJob = store.undoSymptomCard(card.id)
            assertNotNull(undoJob)
            assertTrue(deleteEntered.await(5, TimeUnit.SECONDS))

            assertNull(store.rateSymptomCard(card.id, 8) { rateSucceeded = true })
            deleteRelease.countDown()
            undoJob!!.join()

            assertNull(store.rateSymptomCard(card.id, 8) { rateSucceeded = true })
            assertFalse(rateSucceeded)
            assertTrue(patchCalls.isEmpty())
            assertTrue((store.messages.value.last() as ChatMsg.SymptomCard).undone)
        }

    @Test
    fun `undoSymptomCard bails out while rateSymptomCard is in flight`() =
        runBlocking {
            val patchEntered = CountDownLatch(1)
            val patchRelease = CountDownLatch(1)
            val deleteCalls = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_LOGGED_REPLY)
                            request.method == "PATCH" && path == "/symptoms/sym-1" -> {
                                patchEntered.countDown()
                                patchRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_RATED_BODY)
                            }
                            request.method == "DELETE" && path == "/symptoms/sym-1" -> {
                                deleteCalls.add(path)
                                MockResponse().setResponseCode(204)
                            }
                            path.startsWith("/symptoms?") ->
                                MockResponse().setResponseCode(200).setBody("[]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My head is pounding").join()
            store.lastSymptomsRefreshJob.join()

            val card = store.messages.value.last() as ChatMsg.SymptomCard
            var rateSucceeded = false
            val rateJob = store.rateSymptomCard(card.id, 7) { rateSucceeded = true }
            assertNotNull(rateJob)
            assertTrue(patchEntered.await(5, TimeUnit.SECONDS))

            assertNull(store.undoSymptomCard(card.id))
            patchRelease.countDown()
            rateJob!!.join()

            assertTrue(rateSucceeded)
            assertTrue(deleteCalls.isEmpty())
            val after = store.messages.value.last() as ChatMsg.SymptomCard
            assertEquals(7, after.severity)
            assertFalse(after.undone)
        }

    @Test
    fun `symptom undo failure clears undoing so user can retry`() =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_LOGGED_REPLY)
                            request.method == "DELETE" && path == "/symptoms/sym-1" ->
                                MockResponse().setResponseCode(500)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My head is pounding").join()

            val card = store.messages.value.last() as ChatMsg.SymptomCard
            store.undoSymptomCard(card.id)?.join()

            val afterFail = store.messages.value.last() as ChatMsg.SymptomCard
            assertFalse(afterFail.undone)
            assertFalse(afterFail.undoing)
        }

    @Test
    fun `unknown future action does not emit a RoutineCard or trigger habits refresh`() =
        runBlocking {
            val habitRequests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        if (path.startsWith("/habits")) habitRequests.add(path)
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(UNKNOWN_ACTION_REPLY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()

            store.send("Logged 8 hours of sleep").join()
            store.lastHabitsRefreshJob.join()

            assertEquals(2, store.messages.value.size)
            assertTrue(store.messages.value.none { it is ChatMsg.RoutineCard })
            assertTrue(habitRequests.isEmpty())
        }

    @Test
    fun `mixed Card turn with symptom_proposed appends both confirm Card and SymptomProposalCard`() =
        runBlocking {
            val symptomRequests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        if (path.startsWith("/symptoms")) symptomRequests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(MIXED_CARD_AND_PROPOSAL_REPLY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()

            store.send("I had some chips for breakfast and now I feel a bit burpy").join()

            val msgs = store.messages.value
            assertEquals(3, msgs.size)
            assertTrue(msgs[0] is ChatMsg.User)
            assertTrue(msgs[1] is ChatMsg.Card)
            val proposal = msgs[2] as ChatMsg.SymptomProposalCard
            assertEquals(
                CoachAction.SymptomProposed(
                    label = "Burpy",
                    severity = 3,
                    durationMin = 20,
                    bodyRegion = "abdomen",
                    bodySide = "front",
                    note = "after chips",
                ),
                proposal.action,
            )
            assertFalse(proposal.dismissed)
            assertNull(proposal.loggedSymptomId)
            // Nothing is written or fetched until the user confirms.
            assertTrue(symptomRequests.isEmpty())
        }

    @Test
    fun `Reply turn with symptom_proposed appends SymptomProposalCard below Coach bubble`() =
        runBlocking {
            val symptomRequests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        if (path.startsWith("/symptoms")) symptomRequests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()

            store.send("My stomach feels uneasy").join()

            val msgs = store.messages.value
            assertEquals(3, msgs.size)
            assertTrue(msgs[0] is ChatMsg.User)
            assertTrue(msgs[1] is ChatMsg.Coach)
            val proposal = msgs[2] as ChatMsg.SymptomProposalCard
            assertEquals("Bloating", proposal.action.label)
            assertNull(proposal.action.severity)
            assertTrue(symptomRequests.isEmpty())
        }

    @Test
    fun `confirmProposalCard posts symptom, flips card to logged, refreshes todayCount, and guards double submit`() =
        runBlocking {
            val requests = CopyOnWriteArrayList<String>()
            val postBody = java.util.concurrent.atomic.AtomicReference<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        requests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            request.method == "POST" && path == "/symptoms" -> {
                                postBody.set(request.body.readUtf8())
                                MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                            }
                            path.startsWith("/symptoms?start=") ->
                                MockResponse().setResponseCode(200).setBody("[$CREATED_PROPOSAL_SYMPTOM_BODY]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _, symptomsRepo) = buildFixtureWithSymptoms()
            store.attach().join()
            store.send("My stomach feels uneasy").join()

            val proposal = store.messages.value.last() as ChatMsg.SymptomProposalCard
            var sheetClosed = false
            store.confirmProposalCard(
                msgId = proposal.id,
                entry =
                    NewSymptomLog(
                        label = "Bloating",
                        severity = 6,
                        durationMin = 30,
                        bodySites = listOf(BodySite(BodyRegion.Abdomen, BodySide.Front)),
                        note = "after breakfast",
                    ),
                onSuccess = { sheetClosed = true },
            )?.join()

            assertTrue(sheetClosed)
            assertTrue(postBody.get().orEmpty().contains("\"label\":\"Bloating\""))
            assertTrue(postBody.get().orEmpty().contains("\"severity\":6"))
            assertTrue(requests.contains("POST /symptoms"))
            assertTrue(requests.contains("GET /symptoms?start=2026-12-14&end=2026-12-14"))
            assertEquals(1, symptomsRepo.todayCount.value)

            val logged = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertEquals("sym-9", logged.loggedSymptomId)
            assertEquals("Bloating", logged.loggedLabel)
            assertEquals(6, logged.loggedSeverity)
            assertEquals("moderate", logged.loggedSeverityBand)
            assertFalse(logged.saving)
            assertNull(logged.saveError)

            // Double-submit after logging is a no-op.
            assertNull(store.confirmProposalCard(proposal.id, NewSymptomLog(label = "Bloating", severity = 6)))
        }

    @Test
    fun `dismissProposalCard makes zero network calls and marks card dismissed`() =
        runBlocking {
            val symptomRequests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        if (path.startsWith("/symptoms")) symptomRequests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My stomach feels uneasy").join()

            val proposal = store.messages.value.last() as ChatMsg.SymptomProposalCard
            store.dismissProposalCard(proposal.id)

            val dismissed = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertTrue(dismissed.dismissed)
            assertNull(dismissed.loggedSymptomId)
            assertTrue(symptomRequests.isEmpty())
            assertNull(store.confirmProposalCard(proposal.id, NewSymptomLog(label = "Bloating", severity = 4)))
        }

    @Test
    fun `undoProposalCard deletes created symptom, refreshes todayCount, and flips card to undone`() =
        runBlocking {
            val requests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        requests.add("${request.method} $path")
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            request.method == "POST" && path == "/symptoms" ->
                                MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                            request.method == "DELETE" && path == "/symptoms/sym-9" ->
                                MockResponse().setResponseCode(204)
                            path.startsWith("/symptoms?start=") -> {
                                val countBody =
                                    if (requests.contains("DELETE /symptoms/sym-9")) {
                                        "[]"
                                    } else {
                                        "[$CREATED_PROPOSAL_SYMPTOM_BODY]"
                                    }
                                MockResponse().setResponseCode(200).setBody(countBody)
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _, symptomsRepo) = buildFixtureWithSymptoms()
            store.attach().join()
            store.send("My stomach feels uneasy").join()

            val proposal = store.messages.value.last() as ChatMsg.SymptomProposalCard
            store.confirmProposalCard(proposal.id, NewSymptomLog(label = "Bloating", severity = 6))?.join()
            assertEquals(1, symptomsRepo.todayCount.value)

            store.undoProposalCard(proposal.id)?.join()

            assertTrue(requests.contains("DELETE /symptoms/sym-9"))
            assertEquals(0, symptomsRepo.todayCount.value)
            val undone = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertTrue(undone.undone)
            assertFalse(undone.undoing)
            assertNull(store.undoProposalCard(proposal.id))
        }

    @Test
    fun `confirmProposalCard sets saveError on IOException and retry succeeds`() =
        runBlocking {
            val postAttempts = java.util.concurrent.atomic.AtomicInteger(0)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            request.method == "POST" && path == "/symptoms" -> {
                                if (postAttempts.incrementAndGet() == 1) {
                                    MockResponse().setSocketPolicy(
                                        okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST,
                                    )
                                } else {
                                    MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                                }
                            }
                            path.startsWith("/symptoms?start=") ->
                                MockResponse().setResponseCode(200).setBody("[$CREATED_PROPOSAL_SYMPTOM_BODY]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _, symptomsRepo) = buildFixtureWithSymptoms()
            store.attach().join()
            store.send("My stomach feels uneasy").join()

            val proposal = store.messages.value.last() as ChatMsg.SymptomProposalCard
            val entry = NewSymptomLog(label = "Bloating", severity = 6)

            store.confirmProposalCard(proposal.id, entry)?.join()
            val afterFail = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertFalse(afterFail.saving)
            assertEquals(SymptomSaveError.SaveFailed, afterFail.saveError)
            assertNull(afterFail.loggedSymptomId)
            assertTrue(store.offline.value)

            store.confirmProposalCard(proposal.id, entry)?.join()
            val afterRetry = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertFalse(afterRetry.saving)
            assertNull(afterRetry.saveError)
            assertEquals("sym-9", afterRetry.loggedSymptomId)
            assertFalse(store.offline.value)
            assertEquals(1, symptomsRepo.todayCount.value)
        }

    @Test
    fun `dismissProposalCard is ignored while confirmProposalCard is in flight`() =
        runBlocking {
            val postEntered = CountDownLatch(1)
            val postRelease = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            request.method == "POST" && path == "/symptoms" -> {
                                postEntered.countDown()
                                postRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                            }
                            path.startsWith("/symptoms?start=") ->
                                MockResponse().setResponseCode(200).setBody("[$CREATED_PROPOSAL_SYMPTOM_BODY]")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            store.attach().join()
            store.send("My stomach feels uneasy").join()

            val proposal = store.messages.value.last() as ChatMsg.SymptomProposalCard
            val saveJob = store.confirmProposalCard(proposal.id, NewSymptomLog(label = "Bloating", severity = 6))
            assertNotNull(saveJob)
            assertTrue(postEntered.await(5, TimeUnit.SECONDS))

            store.dismissProposalCard(proposal.id)
            val midFlight = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertFalse(midFlight.dismissed)
            assertTrue(midFlight.saving)

            postRelease.countDown()
            saveJob!!.join()

            val after = store.messages.value.last() as ChatMsg.SymptomProposalCard
            assertFalse(after.dismissed)
            assertEquals("sym-9", after.loggedSymptomId)
        }

    @Test
    fun `session reset during in-flight confirm, undo, and suggestions does not leak state or toasts`() =
        runBlocking {
            val postEntered = CountDownLatch(1)
            val postRelease = CountDownLatch(1)
            val deleteEntered = CountDownLatch(1)
            val deleteRelease = CountDownLatch(1)
            val suggestionsEntered = CountDownLatch(1)
            val suggestionsRelease = CountDownLatch(1)
            val countRequests = java.util.concurrent.atomic.AtomicInteger(0)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") ->
                                MockResponse().setResponseCode(200).setBody(EMPTY_PENDING_BODY)
                            path == "/meals/log" ->
                                MockResponse().setResponseCode(200).setBody(SYMPTOM_PROPOSED_REPLY)
                            request.method == "POST" && path == "/symptoms" -> {
                                postEntered.countDown()
                                postRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                            }
                            request.method == "DELETE" && path == "/symptoms/sym-9" -> {
                                deleteEntered.countDown()
                                deleteRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(204)
                            }
                            path == "/symptoms/suggestions" -> {
                                suggestionsEntered.countDown()
                                suggestionsRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(200).setBody(SAMPLE_SUGGESTIONS_BODY)
                            }
                            path.startsWith("/symptoms?start=") -> {
                                countRequests.incrementAndGet()
                                MockResponse().setResponseCode(200).setBody("[]")
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            // 1. Reset during in-flight confirmProposalCard
            val authConfirm = RoutineTestAuthGateway(SessionState.SignedIn("user-1"))
            val (storeConfirm, _, repoConfirm) = buildFixtureWithSymptoms(authGateway = authConfirm)
            storeConfirm.attach().join()
            storeConfirm.send("My stomach feels uneasy").join()
            val proposalConfirm = storeConfirm.messages.value.last() as ChatMsg.SymptomProposalCard
            val confirmToast = async { withTimeoutOrNull(250) { storeConfirm.toasts.first() } }
            yield()
            val confirmJob = storeConfirm.confirmProposalCard(proposalConfirm.id, NewSymptomLog(label = "Bloating", severity = 6))
            assertTrue(postEntered.await(5, TimeUnit.SECONDS))
            authConfirm.sessionState.value = SessionState.SignedIn("user-2")
            postRelease.countDown()
            confirmJob!!.join()
            assertNull(confirmToast.await())
            assertTrue(storeConfirm.messages.value.isEmpty())
            assertNull(repoConfirm.todayCount.value)
            assertEquals(0, countRequests.get())

            // 2. Reset during in-flight undoProposalCard
            val authUndo = RoutineTestAuthGateway(SessionState.SignedIn("user-1"))
            val (storeUndo, _, repoUndo) = buildFixtureWithSymptoms(authGateway = authUndo)
            storeUndo.attach().join()
            storeUndo.send("My stomach feels uneasy").join()
            val proposalUndo = storeUndo.messages.value.last() as ChatMsg.SymptomProposalCard
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "POST" && path == "/symptoms" ->
                                MockResponse().setResponseCode(201).setBody(CREATED_PROPOSAL_SYMPTOM_BODY)
                            request.method == "DELETE" && path == "/symptoms/sym-9" -> {
                                deleteEntered.countDown()
                                deleteRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(204)
                            }
                            path == "/symptoms/suggestions" -> {
                                suggestionsEntered.countDown()
                                suggestionsRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setResponseCode(200).setBody(SAMPLE_SUGGESTIONS_BODY)
                            }
                            path.startsWith("/symptoms?start=") -> {
                                countRequests.incrementAndGet()
                                MockResponse().setResponseCode(200).setBody("[$CREATED_PROPOSAL_SYMPTOM_BODY]")
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
            storeUndo.confirmProposalCard(proposalUndo.id, NewSymptomLog(label = "Bloating", severity = 6))?.join()
            val countsBeforeUndo = countRequests.get()
            val undoToast = async { withTimeoutOrNull(250) { storeUndo.toasts.first() } }
            yield()
            val undoJob = storeUndo.undoProposalCard(proposalUndo.id)
            assertTrue(deleteEntered.await(5, TimeUnit.SECONDS))
            authUndo.sessionState.value = SessionState.SignedIn("user-2")
            deleteRelease.countDown()
            undoJob!!.join()
            assertNull(undoToast.await())
            assertTrue(storeUndo.messages.value.isEmpty())
            assertEquals(countsBeforeUndo, countRequests.get())
            assertEquals(1, repoUndo.todayCount.value)

            // 3. Reset during in-flight loadSymptomSuggestionsIfNeeded
            val suggestionsJob = storeUndo.loadSymptomSuggestionsIfNeeded()
            assertNotNull(suggestionsJob)
            assertTrue(suggestionsEntered.await(5, TimeUnit.SECONDS))
            authUndo.sessionState.value = SessionState.SignedIn("user-3")
            suggestionsRelease.countDown()
            suggestionsJob!!.join()
            assertNull(storeUndo.symptomSuggestions.value)
            assertTrue(storeUndo.symptomSeverityBands.value.isEmpty())
        }

    @Test
    fun `draftPrefill is one-shot and clears on consume or sign-out`() =
        runBlocking {
            val auth = RoutineTestAuthGateway(SessionState.SignedIn("user-1"))
            val (store, _) = buildFixture(authGateway = auth)

            assertNull(store.draftPrefill.value)

            store.setDraftPrefill("  Help me adjust my Morning water habit  ")
            assertEquals("Help me adjust my Morning water habit", store.draftPrefill.value)

            assertEquals("Help me adjust my Morning water habit", store.consumeDraftPrefill())
            assertNull(store.draftPrefill.value)
            assertNull(store.consumeDraftPrefill())

            // Blank strings normalize to null.
            store.setDraftPrefill("   ")
            assertNull(store.draftPrefill.value)

            // Sign-out clears any pending draft prefill.
            store.setDraftPrefill("Plan a morning routine")
            assertEquals("Plan a morning routine", store.draftPrefill.value)
            auth.sessionState.value = SessionState.SignedOut
            assertNull(store.draftPrefill.value)
        }

    @Test
    fun `send IOException followed by minimal unpaused pending preserves offline status and message`() =
        runBlocking {
            val pendingRequests = java.util.concurrent.atomic.AtomicInteger(0)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/meals/pending") -> {
                                pendingRequests.incrementAndGet()
                                MockResponse().setResponseCode(200).setBody("""{"paused":false}""")
                            }
                            path == "/meals/log" ->
                                MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val (store, _) = buildFixture()
            // attach() runs runRecovery() against {"paused": false} -> must clear offline cleanly.
            store.attach().join()
            assertFalse(store.offline.value)
            assertEquals(1, pendingRequests.get())

            // send() drops with IOException -> postTurn() calls pending() which returns {"paused": false} ->
            // must rethrow IOException so offline flips true and the offline message is shown.
            store.send("two eggs").join()
            assertEquals(2, pendingRequests.get())
            assertTrue(store.offline.value)
            val lastCoach = store.messages.value.last() as ChatMsg.Coach
            assertEquals("Couldn't reach Mealsy. Check your connection and try again.", lastCoach.text)
        }

    private companion object {
        const val EMPTY_PENDING_BODY = """{"status":"success","message":"","paused":false,"items":[]}"""

        val ROUTINE_SAVED_REPLY =
            """
            {
              "status": "success",
              "message": "Saved your morning routine with two habits.",
              "paused": false,
              "items": [],
              "actions": [
                {
                  "kind": "routine_saved",
                  "routine_name": "Morning",
                  "habits": [
                    {
                      "habit_id": "h-1",
                      "title": "Morning water",
                      "schedule_label": "Daily · 07:00",
                      "entry_kind": "habit",
                      "category": "hydration"
                    },
                    {
                      "habit_id": "h-2",
                      "title": "Evening walk",
                      "schedule_label": "Every other day",
                      "entry_kind": "habit",
                      "category": "movement"
                    }
                  ]
                }
              ]
            }
            """.trimIndent()

        val HABIT_LOGGED_REPLY =
            """
            {
              "status": "success",
              "message": "Checked off Morning water for today.",
              "paused": false,
              "items": [],
              "actions": [
                {
                  "kind": "habit_logged",
                  "habit_id": "h-1",
                  "title": "Morning water",
                  "log_date": "2026-12-14",
                  "status": "done"
                }
              ]
            }
            """.trimIndent()

        val UNKNOWN_ACTION_REPLY =
            """
            {
              "status": "success",
              "message": "Noted your sleep.",
              "paused": false,
              "items": [],
              "actions": [
                {"kind": "sleep_logged", "hours": 8.0},
                {"kind": "memory_saved", "fact": "Sleeps 8 hours", "fact_kind": "preference"}
              ]
            }
            """.trimIndent()

        val SYMPTOM_LOGGED_REPLY =
            """
            {
              "status": "success",
              "message": "I logged your headache for today.",
              "paused": false,
              "items": [],
              "actions": [
                {"kind": "symptom_logged", "symptom_id": "sym-1", "label": "Headache"}
              ]
            }
            """.trimIndent()

        val SYMPTOM_RATED_BODY =
            """
            {
              "symptom_id": "sym-1",
              "symptom_slug": "headache",
              "label": "Headache",
              "severity": 7,
              "severity_band": "severe",
              "logged_on": "2026-12-14",
              "logged_at_time": "12:40:00",
              "duration_min": null,
              "body_sites": [],
              "note": null,
              "source": "coach"
            }
            """.trimIndent()

        val MIXED_CARD_AND_PROPOSAL_REPLY =
            """
            {
              "status": "success",
              "message": "Got it — potato chips. Log as breakfast?",
              "paused": true,
              "items": [
                {
                  "food_name": "potato chips",
                  "qty_g": 40,
                  "kcal": 215,
                  "protein_g": 2.6,
                  "carbs_g": 21,
                  "fat_g": 14,
                  "fiber_g": 1.8,
                  "fdc_id": 12345
                }
              ],
              "actions": [
                {
                  "kind": "symptom_proposed",
                  "label": "Burpy",
                  "severity": 3,
                  "duration_min": 20,
                  "body_region": "abdomen",
                  "body_side": "front",
                  "note": "after chips"
                }
              ]
            }
            """.trimIndent()

        val SYMPTOM_PROPOSED_REPLY =
            """
            {
              "status": "success",
              "message": "Sorry your stomach feels off. Want to log bloating?",
              "paused": false,
              "items": [],
              "actions": [
                {
                  "kind": "symptom_proposed",
                  "label": "Bloating",
                  "severity": null,
                  "duration_min": null,
                  "body_region": null,
                  "body_side": null,
                  "note": null
                }
              ]
            }
            """.trimIndent()

        val CREATED_PROPOSAL_SYMPTOM_BODY =
            """
            {
              "symptom_id": "sym-9",
              "symptom_slug": "bloating",
              "label": "Bloating",
              "severity": 6,
              "severity_band": "moderate",
              "logged_on": "2026-12-14",
              "logged_at_time": "10:00:00",
              "duration_min": 30,
              "body_sites": [{"region": "abdomen", "side": "front"}],
              "note": "after breakfast",
              "source": "app"
            }
            """.trimIndent()

        val SAMPLE_SUGGESTIONS_BODY =
            """
            {
              "recent": [{"slug": "bloating", "label": "Bloating"}],
              "catalog": {},
              "severity_bands": [{"band": "mild", "min": 1, "max": 3}]
            }
            """.trimIndent()

        val SAMPLE_PLAN_BODY =
            """
            {
              "date": "2026-12-14",
              "timezone": "UTC",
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
                    "source": "coach",
                    "active_from": "2026-12-14",
                    "sort_order": 0
                  },
                  "status": null
                }
              ]
            }
            """.trimIndent()

        val SAMPLE_HEATMAP_BODY =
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
                    "source": "coach",
                    "active_from": "2026-12-14",
                    "sort_order": 0
                  },
                  "rhythm_label": "Daily · New habit",
                  "pulse": {
                    "kind": "new",
                    "message": "Fresh start. One check-off gets it rolling.",
                    "missed_consecutive": 0,
                    "can_adjust": false
                  },
                  "cells": [
                    {"date": "2026-12-14", "state": "missed"}
                  ]
                }
              ]
            }
            """.trimIndent()
    }
}
