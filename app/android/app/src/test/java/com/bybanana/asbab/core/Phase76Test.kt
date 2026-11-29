package com.bybanana.asbab.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase76Test {
    @Test
    fun openAiReasoningModelsAreAskedForTheLeastReasoning() {
        assertEquals(listOf("minimal", "low"), Quick.openAiEffort("gpt-5-mini"))
        assertEquals(listOf("minimal", "low"), Quick.openAiEffort("gpt-5"))
        assertEquals(listOf("none", "minimal", "low"), Quick.openAiEffort("gpt-5.2-mini"))
        assertEquals(listOf("low"), Quick.openAiEffort("o4-mini"))
        // Models without reasoning get nothing extra (the setting would be refused).
        assertEquals(emptyList<String>(), Quick.openAiEffort("gpt-4.1-mini"))
        assertEquals(emptyList<String>(), Quick.openAiEffort("gpt-5-chat-latest"))
        assertEquals(emptyList<JSONObject>(), Quick.options("claude", "claude-haiku-5-5"))
        assertEquals(emptyList<JSONObject>(), Quick.options("serasi", "gpt-5-mini")) // other services may not accept it
    }

    @Test
    fun quickPatchesMergeIntoTheRequest() {
        val o = OpenAiSpec.generate("k", "gpt-5-mini", "sys", "hai", 300, true)
        val patched = JSONObject(Quick.apply(o, Quick.options("openai", "gpt-5-mini")[0]).body!!)
        assertEquals("minimal", patched.getString("reasoning_effort"))
        assertEquals(300, patched.getInt("max_completion_tokens"))
        val g = GeminiSpec.generate("k", "gemini-3-flash", "", "hai", 500, true)
        val gc = JSONObject(Quick.apply(g, Quick.options("gemini", "gemini-3-flash")[0]).body!!).getJSONObject("generationConfig")
        assertEquals(500, gc.getInt("maxOutputTokens")) // kept
        assertEquals("low", gc.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertEquals(o, Quick.apply(o, null))
        assertTrue(Quick.rejected(400, "Unsupported value: 'reasoning_effort' does not support 'minimal'"))
        assertFalse(Quick.rejected(429, "reasoning"))
    }

    @Test
    fun aProviderThatJustFailedIsDownForTenMinutes() {
        var raw: String? = null
        assertFalse(Health.isDown(raw, "gemini", 0))
        raw = Health.mark(raw, "gemini", false, 1_000, "503")
        assertTrue(Health.isDown(raw, "gemini", 1_000 + 9 * 60_000))
        assertFalse(Health.isDown(raw, "gemini", 1_000 + 11 * 60_000))
        raw = Health.mark(raw, "gemini", true, 2_000)
        assertFalse(Health.isDown(raw, "gemini", 3_000))
    }

    @Test
    fun autoAsksHealthyProvidersFirstButAChosenOneAlwaysFirst() {
        val cfg = AiConfig.from(JSONObject())
        val down = setOf("gemini")
        // Auto: Gemini (the Chat role) just failed, so Claude and OpenAI are asked first; Gemini stays as last resort.
        assertEquals(listOf("claude", "openai", "gemini"), cfg.chainPrefer("chat", false, null, { true }, { 0 }, { it in down }))
        // Amin picked OpenAI: OpenAI first, then the others.
        assertEquals(listOf("openai", "claude", "gemini"), cfg.chainPrefer("chat", false, "openai", { true }, { 0 }, { it in down }))
        // Amin picked Gemini himself: still Gemini first, even if it failed a moment ago.
        assertEquals("gemini", cfg.chainPrefer("chat", false, "gemini", { true }, { 0 }, { it in down }).first())
        // No key: never in the line at all.
        assertEquals(listOf("openai"), cfg.chainPrefer("chat", false, "openai", { it == "openai" }, { 0 }))
    }
}
