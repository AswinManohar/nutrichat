package app.mealsy.data.api

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Supplies a bearer token for [AuthInterceptor], with an explicit
 * force-refresh flag.
 *
 * Bound to `SessionManager.currentToken(forceRefresh)` in `AuthModule`.
 */
fun interface TokenProvider {
    suspend fun token(forceRefresh: Boolean): String?
}

/**
 * Invoked by [AuthInterceptor] when an authenticated session can no longer be
 * recovered (a forced token refresh returns `null` or the retried request still
 * yields HTTP 401), so `SessionManager.signOut()` routes the user back to
 * sign-in instead of stranding them on an unrecoverable error screen.
 */
fun interface SessionExpiredHandler {
    suspend fun onSessionExpired()
}

/**
 * OkHttp [Interceptor] that attaches `Authorization: Bearer <token>` to every
 * request, retries once with a forced token refresh on HTTP 401, and triggers
 * [sessionExpiredHandler] if recovery fails.
 *
 * Re-entrancy guard: [SessionExpiredHandler.onSessionExpired] (e.g.
 * `SessionManager.signOut()`) may perform a best-effort HTTP call through the
 * same `OkHttpClient` (such as `DELETE /devices/{token}`). While sign-out is
 * in flight — or for concurrent requests carrying a token that already
 * triggered expiry — [AuthInterceptor] returns the 401 immediately without
 * looping or firing duplicate sign-outs.
 */
class AuthInterceptor(
    private val tokenProvider: TokenProvider,
    private val sessionExpiredHandler: SessionExpiredHandler = SessionExpiredHandler {},
) : Interceptor {
    private val signingOut = AtomicBoolean(false)
    private val expiredTokens = AtomicReference<Set<String>>(emptySet())

    override fun intercept(chain: Interceptor.Chain): Response {
        val token = runBlocking { tokenProvider.token(forceRefresh = false) }
        val request = chain.request().withAuth(token)
        val response = chain.proceed(request)

        if (response.code != 401) {
            if (token != null && token !in expiredTokens.get()) {
                expiredTokens.set(emptySet())
            }
            return response
        }

        if (signingOut.get()) {
            return response
        }

        val refreshedToken = runBlocking { tokenProvider.token(forceRefresh = true) }
        if (refreshedToken == null) {
            notifySessionExpired(listOf(token ?: NO_TOKEN_KEY))
            return response
        }

        response.close()
        val retriedRequest = chain.request().withAuth(refreshedToken)
        val retriedResponse = chain.proceed(retriedRequest)
        if (retriedResponse.code == 401) {
            notifySessionExpired(listOfNotNull(token, refreshedToken).ifEmpty { listOf(NO_TOKEN_KEY) })
        } else if (refreshedToken !in expiredTokens.get()) {
            expiredTokens.set(emptySet())
        }
        return retriedResponse
    }

    private fun notifySessionExpired(failedKeys: List<String>) {
        val currentExpired = expiredTokens.get()
        if (failedKeys.any { it in currentExpired }) return
        if (!signingOut.compareAndSet(false, true)) return
        try {
            val latestExpired = expiredTokens.get()
            if (failedKeys.any { it in latestExpired }) return
            expiredTokens.set(latestExpired + failedKeys)
            runBlocking { sessionExpiredHandler.onSessionExpired() }
        } finally {
            signingOut.set(false)
        }
    }

    private fun okhttp3.Request.withAuth(token: String?): okhttp3.Request {
        val builder = newBuilder()
        if (token != null) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    private companion object {
        const val NO_TOKEN_KEY = "<no-token>"
    }
}
