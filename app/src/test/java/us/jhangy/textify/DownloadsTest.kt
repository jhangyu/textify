package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsTest {

    private val sha = Regex("[0-9a-f]{40}")

    @Test
    fun urlIsRepoRevisionFile() {
        val llm = modelOf("hymt3").pinned
        assertEquals("https://huggingface.co/${llm.repo}/resolve/${llm.revision}/${llm.file}", llm.url)
        assertEquals(
            "https://huggingface.co/JustANormalTinkerer/hayai-ocr-v2.7-supernova-onnx/resolve/" +
                "22f62c732573c18a5d8cc4c19fd6caab8e93178b/hayai_prefill_int4.onnx",
            HAYAI_OCR.prefill.url,
        )
    }

    @Test
    fun hayaiFilesArePinnedAndDoNotClash() {
        val all = HAYAI_OCR.all
        assertEquals(4, all.size)
        for (f in all) {
            assertTrue(f.file, sha.matches(f.revision))
            assertFalse(f.file, "/resolve/main/" in f.url)
        }
        assertEquals(all.size, all.map { it.relPath }.toSet().size)
        assertEquals(112_231_104L + 62_101_526L + 786_560L + 1_247_253L, all.sumOf { it.size })   // HF API tree
    }

    @Test
    fun storagePaths() {
        for (m in MODELS) assertEquals(m.pinned.file, m.pinned.relPath)
        assertEquals("hayai-ocr/hayai_prefill_int4.onnx", HAYAI_OCR.prefill.relPath)
        assertEquals("hayai-ocr/tokenizer.json", HAYAI_OCR.tokenizer.relPath)
    }

    @Test
    fun onlyTheExactSizeIsComplete() {
        for (f in HAYAI_OCR.all + MODELS.map { it.pinned }) {
            assertTrue(f.complete(f.size))
            assertFalse(f.complete(f.size - 1))
            assertFalse(f.complete(f.size + 1))
            assertFalse(f.complete(0))
        }
    }
}
