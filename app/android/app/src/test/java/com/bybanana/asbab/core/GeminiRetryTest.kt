package com.bybanana.asbab.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GeminiRetryTest {
    private class Http(val status: Int) : Exception("HTTP $status")

    private val models = listOf(
        "models/gemini-2.5-pro", "models/gemini-3-pro", "models/gemini-3.5-pro-preview",
        "models/gemini-2.5-flash", "models/gemini-3-flash", "models/gemini-3.5-flash-preview",
        "models/gemini-2.5-flash-lite", "models/gemini-3-flash-lite", "models/gemini-3-flash-image",
    )

    /** Runs with a fake call: [busy] models always answer with [status]; others answer "ok:<model>". */
    private fun runWith(first: String, busy: Set<String>, status: Int = 503, canRetry: () -> Boolean = { true }): Triple<GeminiRetry.Result<String>, List<String>, List<Long>> {
        val calls = mutableListOf<String>()
        val waits = mutableListOf<Long>()
        val r = GeminiRetry.run(
            first = first, fallbacks = { GeminiRetry.chain(first, models).drop(1) }, delays = GeminiRetry.APP_DELAYS_MS,
            sleep = { waits += it }, statusOf = { (it as? Http)?.status }, canRetry = canRetry,
        ) { m -> calls += m; if (m in busy) throw Http(status); "ok:$m" }
        return Triple(r, calls, waits)
    }

    @Test
    fun chainGoesFromProToFlashToFlashLiteUsingStableModels() {
        assertEquals(listOf("gemini-3-pro", "gemini-3-flash", "gemini-3-flash-lite"), GeminiRetry.chain("gemini-3-pro", models))
        assertEquals(listOf("gemini-3-flash", "gemini-3-flash-lite"), GeminiRetry.chain("gemini-3-flash", models))
        assertEquals(listOf("gemini-3-flash-lite"), GeminiRetry.chain("gemini-3-flash-lite", models))
        assertEquals(listOf("gemini-3.5-flash-preview", "gemini-3-flash-lite"), GeminiRetry.chain("gemini-3.5-flash-preview", models))
    }

    @Test
    fun busyFlashRetriesThreeTimesWithGrowingWaitsThenFlashLite() {
        val (r, calls, waits) = runWith("gemini-3-flash", setOf("gemini-3-flash"))
        assertEquals("ok:gemini-3-flash-lite", r.value)
        assertEquals("gemini-3-flash-lite", r.model)
        assertEquals(List(4) { "gemini-3-flash" } + "gemini-3-flash-lite", calls)
        assertEquals(listOf(2_000L, 4_000L, 8_000L), waits)
        assertEquals(listOf("gemini-3-flash sibuk (HTTP 503)"), r.switches)
        assertTrue(GeminiRetry.note(r.switches, r.model).contains("guna gemini-3-flash-lite"))
    }

    @Test
    fun busyProFallsBackToFlashThenFlashLite() {
        val (r1, calls1, _) = runWith("gemini-3-pro", setOf("gemini-3-pro"), 429)
        assertEquals("gemini-3-flash", r1.model)
        assertEquals(List(4) { "gemini-3-pro" } + "gemini-3-flash", calls1)

        val (r2, calls2, waits2) = runWith("gemini-3-pro", setOf("gemini-3-pro", "gemini-3-flash"))
        assertEquals("gemini-3-flash-lite", r2.model)
        assertEquals(List(4) { "gemini-3-pro" } + List(4) { "gemini-3-flash" } + "gemini-3-flash-lite", calls2)
        assertEquals(6, waits2.size)
        assertEquals(listOf("gemini-3-pro sibuk (HTTP 503)", "gemini-3-flash sibuk (HTTP 503)"), r2.switches)
    }

    @Test
    fun everyModelBusyThrowsTheLastError() {
        try {
            runWith("gemini-3-pro", setOf("gemini-3-pro", "gemini-3-flash", "gemini-3-flash-lite"))
            fail("should throw")
        } catch (e: Http) {
            assertEquals(503, e.status)
        }
    }

    @Test
    fun otherErrorsAndShownTextAreNotRetried() {
        var n = 0
        try {
            GeminiRetry.run("gemini-3-flash", { listOf("gemini-3-flash-lite") }, GeminiRetry.APP_DELAYS_MS, {}, { (it as? Http)?.status }) { n++; throw Http(400) }
            fail("should throw")
        } catch (e: Http) {
            assertEquals(400, e.status); assertEquals(1, n)
        }
        n = 0
        try {
            GeminiRetry.run("gemini-3-flash", { listOf("gemini-3-flash-lite") }, GeminiRetry.APP_DELAYS_MS, {}, { (it as? Http)?.status }, { false }) { n++; throw Http(503) }
            fail("should throw")
        } catch (e: Http) {
            assertEquals(1, n)
        }
    }

    @Test
    fun busyStatusesGetAPlainMalayMessage() {
        val e = GeminiSpec.error(503, """{"error":{"code":503,"message":"This model is currently experiencing high demand.","status":"UNAVAILABLE"}}""")
        assertTrue(e.message.contains("sibuk"))
        assertEquals(503, e.status)
        assertEquals(429, GeminiSpec.error(429, """{"error":{"status":"RESOURCE_EXHAUSTED"}}""").status)
    }

    @Test
    fun quickChatUsesTheLeastThinkingEachModelAllows() {
        assertEquals("low", GeminiRetry.quickThinking("gemini-3-flash")!!.getString("thinkingLevel"))
        assertEquals("low", GeminiRetry.quickThinking("models/gemini-3.5-pro")!!.getString("thinkingLevel"))
        assertEquals(0, GeminiRetry.quickThinking("gemini-2.5-flash")!!.getInt("thinkingBudget"))
        assertEquals(0, GeminiRetry.quickThinking("gemini-2.5-flash-lite")!!.getInt("thinkingBudget"))
        assertEquals(128, GeminiRetry.quickThinking("gemini-2.5-pro")!!.getInt("thinkingBudget"))
        assertEquals(null, GeminiRetry.quickThinking("gemini-2.0-flash"))
        assertEquals(null, GeminiRetry.quickThinking("gpt-5"))
    }

    @Test
    fun quickKeepsTheRestOfTheRequest() {
        val call = GeminiSpec.generate("k", "gemini-3-flash", "sys", "hai", 500, true)
        val body = org.json.JSONObject(GeminiRetry.quick(call, "gemini-3-flash").body!!)
        val gc = body.getJSONObject("generationConfig")
        assertEquals(500, gc.getInt("maxOutputTokens"))
        assertEquals("low", gc.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertEquals(call.url, GeminiRetry.quick(call, "gemini-3-flash").url)
        // Unknown model: unchanged.
        assertEquals(call, GeminiRetry.quick(call, "gemini-1.5-flash"))
        assertTrue(GeminiRetry.thinkingRejected(400, "Thinking level is not supported for this model"))
        assertTrue(!GeminiRetry.thinkingRejected(503, "thinking"))
    }
}
