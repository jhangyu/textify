package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmModelsTest {

    private val sha = Regex("[0-9a-f]{40}")

    @Test
    fun allSpecsUseRevisionUrlAndExactSize() {
        for (m in MODELS) {
            assertTrue(m.key, sha.matches(m.pinned.revision))
            assertTrue(m.key, m.size > 0)
            assertEquals(m.key, "https://huggingface.co/${m.pinned.repo}/resolve/${m.pinned.revision}/${m.pinned.file}", m.pinned.url)
            assertFalse(m.key, "/resolve/main/" in m.pinned.url)
        }
    }

    @Test
    fun hyMt2IsPinnedAndDefaultHyMt3Alongside() {
        val hy2 = modelOf(null)
        assertEquals("hymt2", hy2.key)
        assertEquals(1_827_026_224L, hy2.size)
        assertEquals("litert-community/Hy-MT2-1.8B", hy2.pinned.repo)
        assertEquals("1ac9676f3d10c7f64835eb83026e6df2ec343d1f", hy2.pinned.revision)
        val hy3 = modelOf("hymt3")
        assertEquals(1_827_115_008L, hy3.size)
        assertEquals("litert-community/Hy-MT3-1.8B", hy3.pinned.repo)
        assertEquals("e5979123dc5c341fe7a1247585aa62109ee3b92b", hy3.pinned.revision)
    }

    @Test
    fun keysUniqueAndUnknownFallsBackToFirst() {
        assertEquals(MODELS.size, MODELS.map { it.key }.toSet().size)
        assertEquals(MODELS.first(), modelOf("gone"))
    }

    @Test
    fun threeModelsInOrderWithPinnedSizes() {
        assertEquals(listOf("hymt2", "hymt3", "gemma"), MODELS.map { it.key })
        assertEquals(2_588_147_712L, modelOf("gemma").size)
    }

    @Test
    fun chatModelsTurnThinkingOff() {
        assertEquals(false, modelOf("gemma").context["enable_thinking"])
    }
}
