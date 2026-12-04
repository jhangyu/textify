package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyMtRulesTest {

    private fun prompt(key: String, text: String = "こんにちは") = HY_MT3_RULES.prompt(text, TargetLang.of(key))!!

    @Test
    fun promptNamesTraditionalChineseExplicitly() {
        assertTrue(prompt(TargetLang.ZH_HANT).startsWith("Translate the following text into Traditional Chinese."))
    }

    @Test
    fun promptNamesSimplifiedChineseAndEnglish() {
        assertTrue(prompt(TargetLang.ZH_HANS).contains("into Simplified Chinese."))
        assertTrue(prompt("en").contains("into English."))
        assertTrue(prompt("ko").contains("into Korean."))
    }

    @Test
    fun promptEndsWithBlankLineThenSource() {
        assertTrue(prompt("en", "hello").endsWith("without any additional explanation:\n\nhello"))
    }

    @Test
    fun unsupportedTargetHasNoPrompt() {
        assertNull(HY_MT3_RULES.prompt("x", TargetLang.of("xx")))
    }

    @Test
    fun supportsHyMt3LanguageSetOnly() {
        listOf("zh", "ja", "ko", "en", "fr").forEach { assertTrue(it, HY_MT3_RULES.supports(it)) }
        listOf("sw", "af", "ro", "nb", "no", "yue").forEach { assertTrue(it, HY_MT3_RULES.supports(it)) }
        listOf("xx", "zh-Hant", "").forEach { assertFalse(it, HY_MT3_RULES.supports(it)) }
    }

    @Test
    fun hyMt2TableIsSubsetWithOwnScriptNames() {
        assertTrue(HY_MT3_RULES.codes.containsAll(HY_MT2_RULES.codes))
        assertEquals(36, HY_MT2_RULES.codes.size)
        listOf("sw", "ro", "yue", "nb").forEach { assertFalse(it, HY_MT2_RULES.supports(it)) }
        assertTrue(HY_MT2_RULES.prompt("x", TargetLang.of("kk"))!!.contains("into Kazakh."))
        assertTrue(HY_MT3_RULES.prompt("x", TargetLang.of("kk"))!!.contains("into Arabic Kazakh."))
    }

    @Test
    fun cleanTrimsWhitespace() {
        assertEquals("你好", HY_MT3_RULES.clean("\n  你好 \n"))
    }

    @Test
    fun cleanDropsSpecialTokens() {
        assertEquals("你好", HY_MT3_RULES.clean("你好<｜hy_place▁holder▁no▁2｜>"))
        assertEquals("你好", HY_MT3_RULES.clean("你好<|hy_place_holder_no_2|>"))
    }

    @Test
    fun cleanDropsPromptEcho() {
        val echo = "Translate the following text into English. Note that you should only output the translated result without any additional explanation:\n\nHello"
        assertEquals("Hello", HY_MT3_RULES.clean(echo))
    }

    @Test
    fun cleanEmptyIsNull() {
        assertNull(HY_MT3_RULES.clean("  \n"))
        assertNull(HY_MT3_RULES.clean("<|x|>"))
    }
}
