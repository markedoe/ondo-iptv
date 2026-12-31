package com.markedoe.ondo.diagnostics

import com.markedoe.ondo.HangGuard
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The relay's client: a code is traded for a session and its token, which then goes with each batch in its own header;
 * a redirect is never followed (the token goes to the relay and nowhere else); its requests say they are Ondo's
 * diagnostics, never with the player's User-Agent; the session ends only on the relay's own answers.
 */
class RelayClientTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val server = MockWebServer()

    /** The app's shared client, with an interceptor as the player's would add. */
    private val shared = OkHttpClient.Builder()
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", "IPTVPlayer/1").build()) }
        .build()

    private val client = RelayClient(shared, "9.9.9")

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private val address get() = server.url("/").toString().trimEnd('/')

    @Test
    fun aCodeIsTradedForASessionWhoseTokenGoesWithEachBatch() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session":"ABCD2345","token":"token-example"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"first":1,"last":1}"""))
        val claimed = client.claim(address, "123456")
        assertEquals(RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example"), claimed)
        val claim = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/claim", claim.path)
        assertEquals("""{"code":"123456"}""", claim.body.readUtf8())
        assertEquals("Ondo/9.9.9 diagnostics", claim.getHeader("User-Agent"))
        assertEquals(RelayAnswer.SENT, client.send(address, "token-example", "ABCD2345", """{"v":1,"events":[]}"""))
        val batch = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/ABCD2345/events", batch.path)
        assertEquals("token-example", batch.getHeader(RelayClient.TOKEN_HEADER))
        assertEquals("Ondo/9.9.9 diagnostics", batch.getHeader("User-Agent"))
    }

    /** The player's "Report a playback problem": a relay deployed before it has no such address. */
    @Test
    fun aReportAsksForASessionWithoutACode() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session":"ABCD2345","token":"token-example"}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"reason":"too-many"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example"), client.report(address))
        val asked = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST /v1/report", "${asked.method} ${asked.path}")
        assertEquals("{}", asked.body.readUtf8())
        assertEquals("Ondo/9.9.9 diagnostics", asked.getHeader("User-Agent"))
        assertEquals(RelayClaim(ClaimAnswer.TOO_MANY), client.report(address))
        assertEquals(RelayClaim(ClaimAnswer.UNREACHABLE), client.report(address))
    }

    @Test
    fun aRefusedOrTooManyCodeSaysSo() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"reason":"bad-code"}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"reason":"too-many"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))
        assertEquals(RelayClaim(ClaimAnswer.REFUSED), client.claim(address, "123456"))
        assertEquals(RelayClaim(ClaimAnswer.TOO_MANY), client.claim(address, "123456"))
        assertEquals("an answer without a session is no answer", RelayClaim(ClaimAnswer.UNREACHABLE), client.claim(address, "123456"))
    }

    @Test
    fun aRedirectIsNeverFollowed() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "$address/elsewhere"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session":"ABCD2345","token":"token-example"}"""))
        assertEquals(RelayClaim(ClaimAnswer.UNREACHABLE), client.claim(address, "123456"))
        assertEquals("/v1/claim", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
        assertNull("what is behind the redirect is never asked for", server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aRedirectedBatchIsNotSentOn() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "$address/elsewhere"))
        server.enqueue(MockResponse().setResponseCode(200))
        assertEquals(RelayAnswer.FAILED, client.send(address, "token-example", "ABCD2345", "{}"))
        assertEquals("/v1/ABCD2345/events", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
        assertNull("not followed", server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun theRelaysAnswers() {
        assertEquals(ClaimAnswer.ACCEPTED, RelayClient.claimAnswer(200))
        assertEquals(ClaimAnswer.REFUSED, RelayClient.claimAnswer(401))
        assertEquals(ClaimAnswer.TOO_MANY, RelayClient.claimAnswer(429))
        for (code in listOf(301, 302, 307, 308, 404, 500, 503)) assertEquals("$code", ClaimAnswer.UNREACHABLE, RelayClient.claimAnswer(code))

        assertEquals(RelayAnswer.SENT, RelayClient.sendAnswer(200, null))
        assertEquals(RelayAnswer.REFUSED, RelayClient.sendAnswer(401, "token"))
        assertEquals(RelayAnswer.FULL, RelayClient.sendAnswer(429, "session-full"))
        assertEquals("a rate limit on the way: sent again", RelayAnswer.FAILED, RelayClient.sendAnswer(429, null))
        assertEquals(RelayAnswer.TOO_LARGE, RelayClient.sendAnswer(413, "too-large"))
        assertEquals(RelayAnswer.BAD, RelayClient.sendAnswer(400, null))
        for (code in listOf(301, 302, 307, 308, 500)) assertEquals("$code", RelayAnswer.FAILED, RelayClient.sendAnswer(code, null))
    }

    @Test
    fun aCodeIsSixDigits() {
        assertEquals("123456", diagnosticsCode(" 123456 "))
        for (typed in listOf("", "12345", "1234567", "12a456", "12 456")) assertNull(typed, diagnosticsCode(typed))
    }

    @Test
    fun arabicAndHindiDigitsAreReadAsDigits() {
        val typed = listOf(
            "\u0661\u0662\u0663\u0664\u0665\u0666", // Arabic
            "\u06F1\u06F2\u06F3\u06F4\u06F5\u06F6", // Persian and Urdu
            "\u0967\u0968\u0969\u096A\u096B\u096C", // Hindi
        )
        for (code in typed) {
            assertEquals("123456", diagnosticsCode(code))
            assertEquals("123456", asciiDigits(code))
        }
        assertEquals("120", asciiDigits("a1-2 \u0660"))
    }

    @Test
    fun aBatchOnTheWayIsCancelledWithItsSession() = runBlocking {
        // The relay takes the request and does not answer.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val sending = launch(Dispatchers.Default) { client.send(address, "token-example", "ABCD2345", "{}") }
        assertEquals("/v1/ABCD2345/events", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
        val cancelled = System.nanoTime()
        sending.cancelAndJoin()
        while (shared.dispatcher.runningCallsCount() > 0 && System.nanoTime() - cancelled < 5_000_000_000) Thread.sleep(10)
        assertEquals("the request is cancelled, not left to its 10 seconds", 0, shared.dispatcher.runningCallsCount())
        assertTrue(System.nanoTime() - cancelled < 5_000_000_000)
    }
}
