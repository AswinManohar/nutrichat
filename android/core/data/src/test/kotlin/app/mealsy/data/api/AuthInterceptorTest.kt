package app.mealsy.data.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Unit tests for [AuthInterceptor]'s 401 refresh and session-expiry sign-out contract. */
class AuthInterceptorTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun buildClient(
        tokenProvider: TokenProvider,
        sessionExpiredHandler: SessionExpiredHandler,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tokenProvider, sessionExpiredHandler))
            .build()

    @Test
    fun `failed forced refresh on 401 triggers session sign-out once without retrying unauthenticated`() {
        server.enqueue(MockResponse().setResponseCode(401))
        val signOutCalls = AtomicInteger(0)
        val client =
            buildClient(
                tokenProvider = TokenProvider { forceRefresh -> if (forceRefresh) null else "expired-token" },
                sessionExpiredHandler = SessionExpiredHandler { signOutCalls.incrementAndGet() },
            )

        val response = client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute()

        assertEquals(401, response.code)
        assertEquals(1, signOutCalls.get())
        assertEquals(1, server.requestCount)
        response.close()
    }

    @Test
    fun `post-refresh 401 triggers session sign-out once`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))
        val signOutCalls = AtomicInteger(0)
        val client =
            buildClient(
                tokenProvider = TokenProvider { forceRefresh -> if (forceRefresh) "revoked-fresh-token" else "expired-token" },
                sessionExpiredHandler = SessionExpiredHandler { signOutCalls.incrementAndGet() },
            )

        val response = client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute()

        assertEquals(401, response.code)
        assertEquals(1, signOutCalls.get())
        assertEquals(2, server.requestCount)
        assertEquals("Bearer expired-token", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer revoked-fresh-token", server.takeRequest().getHeader("Authorization"))
        response.close()
    }

    @Test
    fun `re-entrant 401 during sign-out hook does not loop or invoke sign-out again`() {
        server.enqueue(MockResponse().setResponseCode(401)) // initial /meals/today
        server.enqueue(MockResponse().setResponseCode(401)) // DELETE /devices/tok fired by sign-out hook
        val signOutCalls = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)
        lateinit var client: OkHttpClient
        client =
            buildClient(
                tokenProvider =
                    TokenProvider { forceRefresh ->
                        if (forceRefresh) {
                            refreshCalls.incrementAndGet()
                            null
                        } else {
                            "expired-token"
                        }
                    },
                sessionExpiredHandler =
                    SessionExpiredHandler {
                        signOutCalls.incrementAndGet()
                        // Simulate PushRegistrar.unregisterCurrentDevice() firing DELETE /devices
                        // through the exact same OkHttpClient while signOut() is running.
                        client.newCall(Request.Builder().url(server.url("/devices/fcm-tok")).delete().build())
                            .execute()
                            .close()
                    },
            )

        val response = client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute()

        assertEquals(401, response.code)
        assertEquals(1, signOutCalls.get())
        assertEquals(1, refreshCalls.get())
        assertEquals(2, server.requestCount)
        response.close()
    }

    @Test
    fun `concurrent 401s with the same expired token invoke session sign-out only once`() =
        runBlocking {
            val bothArrived = CountDownLatch(2)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        bothArrived.countDown()
                        bothArrived.await(5, TimeUnit.SECONDS)
                        return MockResponse().setResponseCode(401)
                    }
                }
            val signOutCalls = AtomicInteger(0)
            val client =
                buildClient(
                    tokenProvider = TokenProvider { forceRefresh -> if (forceRefresh) null else "expired-token" },
                    sessionExpiredHandler = SessionExpiredHandler { signOutCalls.incrementAndGet() },
                )

            val r1 = async(Dispatchers.IO) { client.newCall(Request.Builder().url(server.url("/a")).build()).execute().use { it.code } }
            val r2 = async(Dispatchers.IO) { client.newCall(Request.Builder().url(server.url("/b")).build()).execute().use { it.code } }

            assertEquals(401, r1.await())
            assertEquals(401, r2.await())
            assertEquals(1, signOutCalls.get())
        }

    @Test
    fun `subsequent sign-in with a new token re-arms 401 session-expiry detection`() {
        server.enqueue(MockResponse().setResponseCode(401)) // session 1 expires
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}")) // session 2 succeeds
        server.enqueue(MockResponse().setResponseCode(401)) // session 2 expires
        val signOutCalls = AtomicInteger(0)
        var currentToken = "session-1-token"
        val client =
            buildClient(
                tokenProvider = TokenProvider { forceRefresh -> if (forceRefresh) null else currentToken },
                sessionExpiredHandler = SessionExpiredHandler { signOutCalls.incrementAndGet() },
            )

        client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute().close()
        assertEquals(1, signOutCalls.get())

        currentToken = "session-2-token"
        client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute().close()
        assertEquals(1, signOutCalls.get())

        client.newCall(Request.Builder().url(server.url("/meals/today")).build()).execute().close()
        assertEquals(2, signOutCalls.get())
    }
}
