package com.markedoe.ondo.diagnostics

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What the relay said to a diagnostics code. */
enum class ClaimAnswer { ACCEPTED, REFUSED, TOO_MANY, UNREACHABLE, INVALID_CODE }

/** A code traded for a session: its id (shown on screen) and its token (kept in memory only). */
data class RelayClaim(val answer: ClaimAnswer, val session: String? = null, val token: String? = null)

/**
 * What the relay said to a batch: taken; the session's token refused or the session full (both end the session);
 * that request too large or malformed (dropped, the session goes on); not reached (sent again).
 */
enum class RelayAnswer { SENT, REFUSED, FULL, TOO_LARGE, BAD, FAILED }

/** A diagnostics code as the viewer types it: six digits. */
fun diagnosticsCode(typed: String): String? = typed.trim().takeIf { it.length == CODE_DIGITS && it.all(Char::isDigit) }

const val CODE_DIGITS = 6

/**
 * Ondo's diagnostics relay (tools/diagnostics-relay): `POST /v1/claim` with the code the viewer typed, then
 * `POST /v1/<session>/events` with each batch and the session's token. Its own short timeouts; off the main thread. It
 * follows no redirect (the token goes to the relay's address and nowhere else: a 30x is no answer), and says it is
 * Ondo's diagnostics, never with the player's User-Agent. [shared] gives its connection pool and dispatcher only: its
 * interceptors are left out.
 */
class RelayClient(shared: OkHttpClient, appVersion: String) {
    private val http: OkHttpClient = shared.newBuilder()
        .apply {
            interceptors().clear()
            networkInterceptors().clear()
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val userAgent = "Ondo/$appVersion diagnostics"

    suspend fun claim(address: String, code: String): RelayClaim = withContext(Dispatchers.IO) {
        val body = JsonObject(mapOf("code" to JsonPrimitive(code))).toString().toRequestBody(JSON)
        val request = Request.Builder().url("$address/v1/claim").header("User-Agent", userAgent).post(body).build()
        try {
            http.newCall(request).execute().use { response ->
                val answer = claimAnswer(response.code)
                if (answer != ClaimAnswer.ACCEPTED) return@use RelayClaim(answer)
                val json = runCatching { Json.parseToJsonElement(response.body.string()).jsonObject }.getOrNull()
                val session = json?.get("session")?.jsonPrimitive?.contentOrNull?.takeIf { SESSION.matches(it) }
                val token = json?.get("token")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (session == null || token == null) RelayClaim(ClaimAnswer.UNREACHABLE) else RelayClaim(answer, session, token)
            }
        } catch (_: IOException) {
            RelayClaim(ClaimAnswer.UNREACHABLE)
        } catch (_: IllegalArgumentException) {
            RelayClaim(ClaimAnswer.UNREACHABLE)
        }
    }

    suspend fun send(address: String, token: String, session: String, batch: String): RelayAnswer = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$address/v1/$session/events")
            .header(TOKEN_HEADER, token)
            .header("User-Agent", userAgent)
            .post(batch.toRequestBody(JSON))
            .build()
        try {
            http.newCall(request).execute().use { response -> sendAnswer(response.code, response.header(REASON_HEADER)) }
        } catch (_: IOException) {
            RelayAnswer.FAILED
        } catch (_: IllegalArgumentException) {
            RelayAnswer.FAILED
        }
    }

    companion object {
        const val TOKEN_HEADER = "X-Ondo-Diag-Token"

        /** Why the relay refused a request: `bad-code`, `too-many`, `too-large`, `session-full`, `token`. */
        const val REASON_HEADER = "X-Ondo-Diag-Reason"

        private val SESSION = Regex("[A-Za-z0-9]{6,12}")
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** A redirect or anything but yes, no or "too many": the relay is not reached. */
        fun claimAnswer(code: Int): ClaimAnswer = when (code) {
            200 -> ClaimAnswer.ACCEPTED
            401 -> ClaimAnswer.REFUSED
            429 -> ClaimAnswer.TOO_MANY
            else -> ClaimAnswer.UNREACHABLE
        }

        /**
         * The session ends only on the relay's own answers (its token refused, the session full); a 429 without them (a
         * rate limit on the way) is sent again; a redirect is no answer either.
         */
        fun sendAnswer(code: Int, reason: String?): RelayAnswer = when {
            code in 200..299 -> RelayAnswer.SENT
            code == 401 || code == 403 -> RelayAnswer.REFUSED
            code == 429 && reason == "session-full" -> RelayAnswer.FULL
            code == 413 -> RelayAnswer.TOO_LARGE
            code == 400 -> RelayAnswer.BAD
            else -> RelayAnswer.FAILED
        }
    }
}
