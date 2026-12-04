package us.jhangy.textify

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * MANUAL check (not part of the suite): real manga-ocr inference on a real page. Needs the downloaded model and a
 * page with its on-device ML Kit capture; run via scripts/manual/manga_ocr/run.py (see README.md there).
 */
class MangaOcrModelCheck {

    private val model = File(System.getProperty("user.home"), ".cache/textify-models/manga/big")
    private val data = File(System.getenv("MANGA_CHECK_DATA") ?: error("MANGA_CHECK_DATA unset (run via run.py)"))
    private val image = File(data, "page.jpg")

    private fun files() = listOf("encoder_model_int8.onnx", "decoder_model_int8.onnx", "vocab.txt").map { File(model, it) }
        .onEach { assertTrue("model file missing: $it", it.isFile) }

    private fun readImage(): Any = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, image)
        ?: error("expected an image at $image, got none")

    private fun pixels(img: Any, c: Box) = img.javaClass.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java,
        Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
        .invoke(img, c.left, c.top, c.width, c.height, null, 0, c.width) as IntArray

    /** merged_after.txt (box, vertical flag, lines joined by "|") with the symbols.txt characters inside each box. */
    private fun realPage(): List<OcrCandidate> {
        val box = Regex("""\[(\d+),(\d+)]\[(\d+),(\d+)]""")
        fun Box.has(c: OcrChar) = (c.box.left + c.box.right) / 2 in left..right && (c.box.top + c.box.bottom) / 2 in top..bottom
        val chars = File(data, "symbols.txt").readLines().filter { it.startsWith("LINE") }.flatMap { l ->
            Regex("""([^\s,\[]+?)\[(\d+),(\d+)]\[(\d+),(\d+)]""").findAll(l.substringAfter("syms=[")).map { m ->
                val (t, a, b, c, d) = m.destructured
                OcrChar(t, Box(a.toInt(), b.toInt(), c.toInt(), d.toInt()))
            }.toList()
        }
        return File(data, "merged_after.txt").readLines().mapNotNull { l ->
            val m = box.find(l) ?: return@mapNotNull null
            val (a, b, c, d) = m.destructured
            val bx = Box(a.toInt(), b.toInt(), c.toInt(), d.toInt())
            val text = l.substringAfter(" text=").replace('|', '\n')
            OcrCandidate(text, bx, text.split('\n').map { bx }, 0f, "vertical=true" in l, chars.filter { bx.has(it) })
        }
    }

    /** Expected bubble texts: MANGA_CHECK_EXPECT, one per line in data/expected.txt (a line may list alternatives with " || "). */
    @Test
    fun realPageBubblesRead() {
        val f = files()
        val img = readImage()
        fun int(name: String) = img.javaClass.getMethod(name).invoke(img) as Int
        val crops = mangaCrops(realPage(), int("getWidth"), int("getHeight"))
        val ocr = MangaOcr(f[0], f[1], f[2])
        val texts = crops.map { c -> ocr.read(pixels(img, c.crop), c.crop.width, c.crop.height).orEmpty().filterNot { it.isWhitespace() } }
        ocr.close()
        println("manga-ocr crops: " + crops.zip(texts))
        for (want in File(data, "expected.txt").readLines().filter { it.isNotBlank() }) {
            assertTrue("$want not in $texts", want.split(" || ").any { it in texts })
        }
    }

    @Test
    fun readAfterCloseRunsNoInference() {
        val f = files()
        val img = readImage()
        val ocr = MangaOcr(f[0], f[1], f[2])
        ocr.close()
        val crop = Box(0, 0, 100, 100)
        assertNull(ocr.read(pixels(img, crop), crop.width, crop.height))
    }
}
