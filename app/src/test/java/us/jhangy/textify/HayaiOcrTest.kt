package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HayaiOcrTest {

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

    // Expected values below come from the official inference_onnx.py, Pillow 13.0.0 and tokenizers on the desktop.

    @Test
    fun patchBudgetRoutingAndNaflexSizeMatchReference() {
        val cases = listOf(                                          // h, w -> budget, th, tw, nh, nw
            intArrayOf(115, 33, 128, 336, 96, 21, 6), intArrayOf(92, 34, 128, 288, 112, 18, 7),
            intArrayOf(243, 70, 192, 400, 112, 25, 7), intArrayOf(231, 70, 192, 384, 128, 24, 8),
            intArrayOf(199, 49, 256, 512, 128, 32, 8), intArrayOf(308, 118, 256, 400, 160, 25, 10),
            intArrayOf(497, 290, 384, 400, 240, 25, 15), intArrayOf(573, 269, 384, 448, 208, 28, 13),
            intArrayOf(10, 10, 128, 128, 128, 8, 8), intArrayOf(20, 400, 256, 64, 1024, 4, 64),
            intArrayOf(400, 20, 256, 1024, 64, 64, 4), intArrayOf(1, 1, 128, 112, 112, 7, 7),
            intArrayOf(64, 64, 256, 256, 256, 16, 16), intArrayOf(100, 300, 384, 176, 528, 11, 33),
        )
        for (c in cases) {
            val budget = patchBudget(c[0], c[1])
            assertEquals("${c[0]}x${c[1]}", c.drop(2), listOf(budget) + naflexSize(c[0], c[1], budget).toList())
        }
    }

    private val src = intArrayOf(6259394, 14274539, 1024801, 14145922, 16301328, 4569320, 13455017, 4029706, 1962050,
        1291815, 3867707, 5365292, 7895602, 13651484, 4236921)          // 5×3 RGB, seed 0

    @Test
    fun bilinearResizeMatchesPillowBitForBit() {
        assertEquals(listOf(8428962, 8437826, 6651478, 6591290), pilBilinear(src, 5, 3, 2, 2).toList())
        assertEquals(listOf(9675732, 6863203, 15386945, 8358861, 5671994, 1560371, 4481333, 8619564, 8290385),
            pilBilinear(src, 5, 3, 3, 3).toList())                      // width only shrinks: vertical pass skipped
        assertEquals(listOf(6259394, 10858201, 10470065, 1024801, 10406502, 15060305, 16301328, 5219546, 10129100,
            10650256, 2919187, 5492038, 6738752, 6928670, 4289959, 7830925, 9011551, 5471257, 6071340, 4633147, 2404422,
            3867707, 4751666, 6078766, 7895602, 12016418, 9598020, 4236921), pilBilinear(src, 5, 3, 7, 4).toList())
        assertEquals(listOf(6259394, 14274539, 1024801, 14145922, 16301328, 5869772, 14069723, 1808923, 11132786,
            12565270, 5024735, 13659834, 3311376, 5040722, 5027873, 4426685, 11432586, 5012500, 4900921, 2011708, 4075878,
            7387723, 6912808, 10712870, 3517029, 3867707, 5365292, 7895602, 13651484, 4236921),
            pilBilinear(src, 5, 3, 5, 6).toList())                      // height only: horizontal pass skipped
    }

    @Test
    fun inputPatchesArePaddedRowsInMinusOneToOne() {
        val grid = FloatArray(256 * 768) { it % 7 * 0.25f }
        val white = hayaiInput(IntArray(10 * 10) { 0xFFFFFF }, 10, 10, grid)   // 128 budget -> 128×128 = 8×8 patches
        assertEquals(listOf(8, 8, 64, 16), listOf(white.nh, white.nw, white.rows, white.lVis))
        assertEquals(64 * 768, white.pixels.size)
        assertTrue(white.pixels.all { abs(it - 1f) < 1e-6f })
        val tall = hayaiInput(IntArray(33 * 115), 33, 115, grid)           // 21×6 = 126 patches -> 128 rows, zero padded
        assertEquals(listOf(21, 6, 128, 33), listOf(tall.nh, tall.nw, tall.rows, tall.lVis))
        assertTrue((0 until 126 * 768).all { tall.pixels[it] == -1f })
        assertTrue((126 * 768 until 128 * 768).all { tall.pixels[it] == 0f && tall.pos[it] == 0f })
    }

    @Test
    fun posEmbedsKeepTheGridAtItsOwnSizeAndResampleOtherwise() {
        val grid = FloatArray(256 * 768) { (it * 31 % 101).toFloat() }
        assertTrue(posEmbeds(grid, 16, 16).contentEquals(grid))
        val small = posEmbeds(FloatArray(256 * 768) { 2.5f }, 25, 15)
        assertEquals(25 * 15 * 768, small.size)
        assertTrue(small.all { abs(it - 2.5f) < 1e-5f })                  // rows of weights sum to 1
    }

    @Test
    fun decodeStopsAtEosOrPadOrTheTokenLimit() {
        val steps = ArrayList<Pair<Int, Int>>()
        val text = listOf(21, 22, EOS)
        assertEquals(listOf(20, 21, 22, EOS), hayaiDecode(20) { step, prev -> steps += step to prev; text[step - 1] })
        assertEquals(listOf(1 to 20, 2 to 21, 3 to 22), steps)
        assertEquals(listOf(EOS), hayaiDecode(EOS) { _, _ -> error("no step after EOS") })
        assertEquals(listOf(5, PAD), hayaiDecode(5) { _, _ -> PAD })
        var calls = 0
        assertNull(hayaiDecode(7) { _, _ -> calls++; 7 })                 // no EOS/PAD within 128 tokens: unfinished
        assertEquals(MAX_NEW_TOKENS - 1, calls)
        assertEquals(MAX_NEW_TOKENS, hayaiDecode(7) { s, _ -> if (s == MAX_NEW_TOKENS - 1) EOS else 7 }!!.size)   // EOS as token 128
        assertNull(hayaiDecode(5) { _, _ -> -1 })                         // closed mid-decode
    }

    @Test
    fun vocabAndByteLevelDecodeGiveTheText() {
        val real = mapOf(1083 to "\u00e4\u00bd\u013e", 2692 to "\u00e6\u012a\u00a6", 341 to "\u00e3\u0124\u0134",
            3664 to "\u00e7\u00b6\u013c", 824 to "\u00e8\u00a1\u012e", 967 to "\u00e3\u0123\u013b\u00e3\u0124\u012d")
        val json = (0 until PAD).joinToString(",", "{\"added_tokens\":[],\"model\":{\"type\":\"BPE\",\"vocab\":{", "}}}") {
            "\"${real[it] ?: "t$it"}\": $it"
        }
        val vocab = readVocab(json)
        assertEquals("t5", vocab[5])
        assertEquals("作戦を続行する", hayaiText(listOf(1083, 2692, 341, 3664, 824, 967, EOS, 2, 0), vocab))   // ids from tokenizer.json
        assertEquals("t5t6", hayaiText(listOf(5, 220, 6, 198), vocab.copyOf().also { it[220] = "\u0120"; it[198] = "\u010a" }))   // Ġ = space, Ċ = newline
    }
}
