package cn.seekcloud.app.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecsTest {
    @Test
    fun levelsFollowTheProtocol() {
        val declared = mapOf("off" to "none", "minimal" to "minimal", "high" to "max-effort")
        // OpenAI 系保留参数值
        assertEquals(declared, fitLevels(declared, "openai-responses"))
        // Anthropic 按预算：参数值改回档位名
        assertEquals(mapOf("off" to null, "minimal" to "minimal", "high" to "high"), fitLevels(declared, "anthropic-messages"))
        // Gemini 关不掉思考
        assertEquals(mapOf("minimal" to "minimal", "high" to "high"), fitLevels(declared, "google-generative-ai"))
        // 一档都不剩时换成默认的
        assertEquals(mapOf("low" to "low", "medium" to "medium", "high" to "high"), fitLevels(mapOf("off" to null), "google-generative-ai"))
        assertNull(fitLevels(null, "openai-completions"))
    }

    @Test
    fun knownModelsFillTheSpec() {
        val known = KnownModel("m", "M", contextWindow = 128_000, maxTokens = 8_000, efforts = listOf("off"), cost = listOf(0.5, 1.5))
        val spec = specFromKnown("m", known, "openai-completions", ProbedModel("m", contextWindow = 64_000))
        // 接口说的上下文优先；目录说不思考的不声明档位
        assertEquals(ModelSpec("m", "M", 64_000, 8_000, listOf("text"), null, listOf(0.5, 1.5)), spec)
        assertEquals(ModelSpec("x"), specFromKnown("x", null, "openai-completions"))
    }

    @Test
    fun factsSayWhetherThinkingCanBeSkipped() {
        val forced = factsOf(ModelSpec("g", reasoningEfforts = mapOf("high" to "high", "low" to "low")))
        assertEquals(listOf("low", "high"), forced.thinking)
        assertFalse(forced.canSkipThinking)
        val plain = factsOf(ModelSpec("p"))
        assertTrue(plain.thinking.isEmpty())
        assertTrue(plain.canSkipThinking)
    }

    @Test
    fun sameModelIgnoresCasePrefixesAndSeparators() {
        assertTrue(sameModel("openai/GPT-4.1", "gpt_4-1"))
        assertTrue(sameModel("deepseek-chat:latest", "DeepSeek.Chat"))
        assertFalse(sameModel("gpt-4", "gpt-4o"))
        assertTrue(looksLikeModelId("qwen3-coder"))
        assertFalse(looksLikeModelId("claude sonnet"))
        assertTrue(PROVIDER_ID.matches("my-gateway"))
        assertFalse(PROVIDER_ID.matches("-bad"))
    }

    @Test
    fun tokensAndPricesAreShort() {
        assertEquals("128K", shortTokens(128_000))
        assertEquals("131K", shortTokens(131_072))
        assertEquals("1.05M", shortTokens(1_048_576))
        assertEquals("1M", shortTokens(1_000_000))
        assertEquals("999", shortTokens(999))
        assertEquals("$15" to "$75", pricePair(listOf(15.0, 75.0)))
        assertEquals("$0.30" to "$1.20", pricePair(listOf(0.3, 1.2)))
        assertEquals("$0.055" to "$0.42", pricePair(listOf(0.055, 0.42)))
        assertEquals("$0.00" to "$2.50", pricePair(listOf(0.0, 2.5)))
    }
}
