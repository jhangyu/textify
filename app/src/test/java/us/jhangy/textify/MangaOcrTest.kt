package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaOcrTest {

    private fun ch(t: String, l: Int, tp: Int, r: Int, b: Int) = OcrChar(t, Box(l, tp, r, b))

    private fun para(text: String, box: Box, chars: List<OcrChar>, vertical: Boolean = false) =
        OcrCandidate(text, box, text.split('\n').map { box }, 0f, vertical, chars)

    // One manga page as ML Kit merged it on the device (Japanese recognizer, exact character boxes; the bubble, 「て」
    // and title boxes are the ones OcrMergeTest pins). Listed out of reading order, as merged paragraphs can be.
    private val bubble = para("こいパ\nついパ\nちのが\nVは見", Box(48, 811, 217, 1019), listOf(
        ch("こ", 50, 811, 125, 859), ch("い", 125, 811, 181, 859), ch("パ", 181, 811, 217, 859),
        ch("つ", 48, 868, 126, 910), ch("い", 126, 868, 174, 910), ch("パ", 174, 868, 212, 910),
        ch("ち", 62, 918, 96, 962), ch("の", 110, 917, 150, 961), ch("が", 162, 916, 203, 960),
        ch("V", 53, 970, 129, 1019), ch("は", 129, 970, 176, 1019), ch("見", 176, 970, 205, 1019),
    ))                                                              // median char 49
    private val te = para("て", Box(166, 1027, 201, 1064), listOf(ch("て", 166, 1027, 201, 1064)))
    private val title = para("がチ嫉妬さん)", Box(68, 1202, 468, 1257), listOf(
        ch("が", 68, 1202, 136, 1257), ch("チ", 136, 1202, 183, 1257), ch("嫉", 183, 1202, 236, 1257),
        ch("妬", 236, 1202, 314, 1257), ch("さ", 314, 1202, 388, 1257), ch("ん", 388, 1202, 435, 1257),
        ch(")", 435, 1202, 468, 1257),
    ))
    private val column = para("話が\nあるから...", Box(92, 1657, 195, 1904), listOf(
        ch("話", 149, 1658, 195, 1703), ch("が", 160, 1708, 194, 1752),
        ch("あ", 93, 1657, 137, 1701), ch("る", 94, 1710, 138, 1750), ch("か", 96, 1760, 140, 1800),
        ch("ら", 98, 1810, 142, 1851), ch(".", 100, 1862, 143, 1870), ch(".", 100, 1879, 143, 1887),
        ch(".", 101, 1896, 144, 1904),
    ), vertical = true)
    private val prose = para("これはアプリの設定画面に表示される長い説明文の一行です。", Box(300, 1400, 1200, 1450), emptyList())
    private val page = listOf(column, bubble, prose, te, title)

    @Test
    fun throwingReadKeepsMlKitResult() {
        val crops = mangaCrops(page, 1240, 2000)
        assertEquals(page, applyMangaReads(page, crops) { throw OutOfMemoryError("crop") })
    }

    @Test
    fun triggerOnPageBubblesNotOnLongHorizontalOrChinese() {
        for (p in listOf(bubble, te, title, column)) assertTrue(p.text, mangaTrigger(p.text, p.vertical))
        assertFalse(mangaTrigger(prose.text, prose.vertical))                                    // 28 characters
        assertFalse(mangaTrigger("我們今天去看電影", true))
        assertEquals(listOf(page.indexOf(column), page.indexOf(bubble), page.indexOf(title)), mangaCrops(page, 1240, 2000).map { it.index })
    }

    @Test
    fun cropAbsorbsLoneNeighbourAndPadsHalfACharacter() {
        val crops = mangaCrops(page, 1240, 2000)
        val papa = crops.single { page[it.index] == bubble }
        assertEquals(listOf(page.indexOf(te)), papa.absorbed)            // the panel title is 138 px below: not absorbed
        assertEquals(Box(48, 811, 217, 1064), papa.box)
        assertEquals(Box(48 - 25, 811 - 25, 217 + 25, 1064 + 25), papa.crop)   // median char 49 -> pad 25
        val edge = mangaCrops(listOf(bubble.copy(box = Box(10, 5, 217, 1019))), 230, 1030).single()
        assertEquals(Box(0, 0, 230, 1030), edge.crop)                    // clamped to the image
    }

    @Test
    fun failedReadKeepsMlKitTextAndNeighbours() {
        val crops = mangaCrops(page, 1240, 2000)
        assertEquals(page.sortedWith(compareBy({ it.box.top }, { it.box.left })), applyMangaReads(page, crops) { null })
        val read = applyMangaReads(page, crops) { "x" }
        assertEquals(page.size - 1, read.size)                          // て absorbed
        assertFalse(te in read)
        assertEquals(listOf(prose), read.filter { it.text != "x" })
        assertTrue(read.filter { it.text == "x" }.all { it.chars.isEmpty() && it.lines == listOf(it.box) })
    }

    @Test
    fun repetitionGuardFailsLoopingDecode() {
        val loop = listOf(10, 11, 12, 13, 14, 15)
        var n = 0
        assertNull(greedyDecode { loop[n++ % loop.size] })              // never EOS, cycles 6 tokens
        assertNull(greedyDecode { 42 })                                // one token forever
        val aborted = listOf(20, -1, 3)                                // -1 = engine closed mid-decode
        n = 0
        assertNull(greedyDecode { aborted[n++] })
        val text = listOf(20, 21, 22, 3)
        n = 0
        assertEquals(listOf(20, 21, 22), greedyDecode { text[n++] })
        assertTrue(looping(List(32) { it % 4 }))                     // one 4-token cycle over 32 tokens
        assertFalse(looping(List(31) { it % 4 }))                    // shorter real repeats (ドキドキドキドキ) are kept
        assertFalse(looping(List(31) { it % 4 } + 9))
    }

    @Test
    fun normalizationMapsDotsToEllipsis() {
        assertEquals("ちょっと寝室に来て…", mangaNormalize("ちょっと 寝室に来て．．．"))
        assertEquals("話が…", mangaNormalize("話が..."))
        assertEquals("も〜！", mangaNormalize("も〜!"))
        assertEquals("ａｂ", mangaText(listOf(2, 5, 6, 3), listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "x", "a", "##b")))
    }
}
