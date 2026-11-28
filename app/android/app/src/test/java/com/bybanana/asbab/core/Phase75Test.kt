package com.bybanana.asbab.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase75Test {
    @Test
    fun tokensAddUpAndCostFollowsAminsPrices() {
        var raw: String? = null
        raw = Cost.bump(raw, "gemini", 1000, 200)
        raw = Cost.bump(raw, "gemini", 500, 100)
        val g = JSONObject(raw).getJSONObject("gemini")
        assertEquals(1500L, g.getLong("i")); assertEquals(300L, g.getLong("o")); assertEquals(2, g.getInt("n"))
        // RM2 per 1M in, RM8 per 1M out
        assertEquals(0.0054, Cost.monthRM(listOf(raw, null), "gemini", 2.0, 8.0), 1e-9)
    }

    @Test
    fun monthlyLimitLevels() {
        assertEquals(0, Cost.level(4.0, 10.0))
        assertEquals(50, Cost.level(5.0, 10.0))
        assertEquals(80, Cost.level(8.5, 10.0))
        assertEquals(100, Cost.level(10.0, 10.0))
        assertEquals(0, Cost.level(99.0, 0.0))
    }

    @Test
    fun usageIsReadFromEachProvider() {
        assertEquals(listOf(12, 30), GeminiSpec.usage(JSONObject("""{"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":20,"thoughtsTokenCount":10}}"""))!!.toList())
        assertEquals(listOf(50, 1), ClaudeSpec.usage(JSONObject("""{"type":"message_start","message":{"usage":{"input_tokens":50,"output_tokens":1}}}"""))!!.toList())
        assertEquals(listOf(-1, 77), ClaudeSpec.usage(JSONObject("""{"type":"message_delta","usage":{"output_tokens":77}}"""))!!.toList())
        assertEquals(listOf(9, 4), OpenAiSpec.usage(JSONObject("""{"usage":{"prompt_tokens":9,"completion_tokens":4}}"""))!!.toList())
        assertTrue(JSONObject(OpenAiSpec.generate("k", "m", "", "p", 10, true).body!!).getJSONObject("stream_options").getBoolean("include_usage"))
    }

    @Test
    fun searchRepliesGiveTextAndSources() {
        val g = GeminiSpec.parseSearch("""{"candidates":[{"content":{"parts":[{"text":"Jawapan"}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://a.my","title":"A"}}]}}]}""")
        assertEquals("Jawapan" to listOf("A" to "https://a.my"), g)
        val c = ClaudeSpec.parseSearch("""{"content":[{"type":"server_tool_use"},{"type":"text","text":"Ya.","citations":[{"url":"https://b.my","title":"B"}]}]}""")
        assertEquals("Ya." to listOf("B" to "https://b.my"), c)
        val o = OpenAiSpec.parseSearch("""{"output":[{"type":"web_search_call"},{"type":"message","content":[{"type":"output_text","text":"Ok","annotations":[{"type":"url_citation","url":"https://c.my","title":"C"}]}]}]}""")
        assertEquals("Ok" to listOf("C" to "https://c.my"), o)
        assertTrue(OpenAiSpec.searchCall("k", "m", "", "p", 100)!!.url.endsWith("/responses"))
    }

    @Test
    fun compatibleProviderUsesAminsAddress() {
        CompatSpec.url = "https://api.contoh.ai/v1/"
        assertEquals("https://api.contoh.ai/v1/chat/completions", CompatSpec.generate("k", "m", "", "p", 10, false).url)
        assertEquals(null, CompatSpec.searchCall("k", "m", "", "p", 10))
        val cfg = AiConfig.from(JSONObject("""{"ai":{"providers":{"gemini":{"hargaMasuk":1.5,"hadBulananRM":20}}}}"""))
        assertEquals(1.5, cfg.providers["gemini"]!!.priceIn, 1e-9)
        assertEquals("cc", ProviderConfig(true, "c", "cc", 1, false).model("fikir"))
    }
}
