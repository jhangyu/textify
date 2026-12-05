package us.jhangy.textify

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * MANUAL check (not part of the suite): HayaiOcr on the desktop JVM over reference crops; appends one JSON line per
 * crop ({"key", "pred"}) to HAYAI_CHECK_OUT. Run via scripts/manual/hayai_ocr/run.py (usage in its docstring).
 */
class HayaiParityCheck {

    private fun env(name: String) = System.getenv(name) ?: error("$name unset (run via run.py)")

    private fun field(line: String, name: String): String =
        Regex("\"$name\": \"((?:[^\"\\\\]|\\\\.)*)\"").find(line)?.groupValues?.get(1) ?: error("expected \"$name\" in $line")

    private fun json(s: String) = "\"" + s.flatMap {
        when {
            it == '"' || it == '\\' -> listOf('\\', it)
            it < ' ' -> "\\u%04x".format(it.code).toList()
            else -> listOf(it)
        }
    }.joinToString("") + "\""

    private fun rgb(path: String): Triple<IntArray, Int, Int> {
        val img = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, File(path))
            ?: error("expected an image at $path, got none")
        fun int(name: String) = img.javaClass.getMethod(name).invoke(img) as Int
        val type = int("getType")
        assertTrue("expected an RGB PNG (BufferedImage type 1 or 5) at $path, got type $type", type == 1 || type == 5)
        val w = int("getWidth")
        val h = int("getHeight")
        val px = img.javaClass.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java,
            IntArray::class.java, Int::class.java, Int::class.java).invoke(img, 0, 0, w, h, null, 0, w) as IntArray
        return Triple(px, w, h)
    }

    @Test
    fun readReferenceCrops() {
        val dir = File(env("HAYAI_MODEL_DIR"))
        val files = listOf("hayai_prefill_int4.onnx", "hayai_decode_int4.onnx", "pos_embedding.npy", "tokenizer.json")
            .map { File(dir, it) }.onEach { assertTrue("model file missing: $it", it.isFile) }
        val start = env("HAYAI_CHECK_START").toInt()
        val count = env("HAYAI_CHECK_COUNT").toInt()
        val refs = File(env("HAYAI_CHECK_REF")).readLines().filter { it.isNotBlank() }.drop(start).take(count)
        val out = File(env("HAYAI_CHECK_OUT"))
        val grid = readPosGrid(files[2])
        val ocr = HayaiOcr(files[0], files[1], files[2], files[3])
        for (line in refs) {
            val key = field(line, "key")
            val (px, w, h) = rgb(field(line, "image"))
            val inp = hayaiInput(px, w, h, grid)
            val pred = ocr.read(px, w, h).orEmpty()
            println("$key ${w}x$h patches=${inp.nh}x${inp.nw} rows=${inp.rows} pixelSum=${inp.pixels.sumOf { it.toDouble() }} " +
                "posSum=${inp.pos.sumOf { it.toDouble() }} pred=$pred")
            out.appendText("{\"key\": ${json(key)}, \"pred\": ${json(pred)}}\n")
        }
        ocr.close()
    }
}
