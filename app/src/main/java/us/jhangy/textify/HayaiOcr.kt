package us.jhangy.textify

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Hayai OCR v2.7 Supernova (int4 ONNX export) on onnxruntime: re-reads one crop of a Japanese bubble as text in
 * reading order. A port of the export repo's official inference_onnx.py (one crop, max_patches="auto", greedy).
 * [prefill]/[decode]/[posEmbedding]/[tokenizer] = the downloaded model files; the sessions open on first [read] and
 * live until [close]. Everything runs on one background thread ([post]).
 */
class HayaiOcr(private val prefill: File, private val decode: File, private val posEmbedding: File, private val tokenizer: File) {
    private class Model(val prefill: OrtSession, val decode: OrtSession, val pos: FloatArray, val vocab: Array<String?>)

    private val thread = Executors.newSingleThreadExecutor { Thread(it, "hayai-ocr") }
    private var model: Model? = null
    private var broken = false                // opening failed once: every later read fails fast
    @Volatile private var closed = false      // set by close(): queued and running reads stop without inference

    /** Runs [task] on the inference thread; false once [close]d. */
    fun post(task: () -> Unit): Boolean = try {
        thread.execute(task)
        true
    } catch (e: RejectedExecutionException) {
        false
    }

    /** Stops any running read and the queued ones (they return null), closes the sessions, stops the thread. */
    fun close() {
        closed = true
        post { model?.let { it.prefill.close(); it.decode.close() }; model = null }
        thread.shutdown()
    }

    /**
     * Text of one crop ([argb] row-major, [w]×[h]); null = model missing or broken, an empty read, or closed.
     * Inference thread only (tests: any single thread).
     */
    fun read(argb: IntArray, w: Int, h: Int): String? = if (closed) null else try {
        val m = open()
        val env = OrtEnvironment.getEnvironment()
        val img = hayaiInput(argb, w, h, m.pos)
        val inputs = mapOf(
            "pixel_values" to OnnxTensor.createTensor(env, FloatBuffer.wrap(img.pixels), longArrayOf(1, img.rows.toLong(), PATCH_DIM.toLong())),
            "pos_embeds" to OnnxTensor.createTensor(env, FloatBuffer.wrap(img.pos), longArrayOf(1, img.rows.toLong(), POS_DIM.toLong())),
            "spatial_shapes" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(img.nh.toLong(), img.nw.toLong())), longArrayOf(1, 2)),
            "bos_ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(BOS.toLong())), longArrayOf(1, 1)),
            "l_vis_arange" to OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(img.lVis) { it.toLong() }), longArrayOf(img.lVis.toLong())),
        )
        try {
            m.prefill.run(inputs).use { pre ->
                val visValid = (pre.get(3) as OnnxTensor).longBuffer
                var mask = LongArray(visValid.remaining() + 1) { if (it < visValid.remaining()) visValid.get(it) else 1L }
                var k = pre.get(1) as OnnxTensor
                var v = pre.get(2) as OnnxTensor
                var last: OrtSession.Result? = null
                try {
                    hayaiDecode(logitsArgmax(pre.get(0) as OnnxTensor)) { step, token ->
                        if (closed) return@hayaiDecode -1
                        val feed = mapOf(
                            "input_ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(token.toLong())), longArrayOf(1, 1)),
                            "past_attention_mask" to OnnxTensor.createTensor(env, LongBuffer.wrap(mask), longArrayOf(1, mask.size.toLong())),
                            "position_id" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(step.toLong())), longArrayOf(1)),
                        )
                        val r = try {
                            m.decode.run(feed + mapOf("k_cache_in" to k, "v_cache_in" to v))
                        } finally {
                            feed.values.forEach { it.close() }
                        }
                        last?.close()                 // the previous step's caches were just consumed
                        last = r
                        k = r.get(1) as OnnxTensor
                        v = r.get(2) as OnnxTensor
                        mask = mask.copyOf(mask.size + 1).also { it[mask.size] = 1L }
                        logitsArgmax(r.get(0) as OnnxTensor)
                    }?.let { hayaiText(it, m.vocab) }?.ifBlank { null }
                } finally {
                    last?.close()
                }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    } catch (e: Throwable) {                  // ponytail: any failure (incl. native load errors) = keep the ML Kit text
        Log.w(TAG, "Hayai OCR read failed", e)
        null
    }

    private fun open(): Model {
        model?.let { return it }
        check(!broken) { "model failed to open" }
        broken = true
        val pos = readPosGrid(posEmbedding)
        val vocab = readVocab(tokenizer.readText())
        val env = OrtEnvironment.getEnvironment()
        val pre = env.createSession(prefill.path)
        val dec = try { env.createSession(decode.path) } catch (e: Exception) { pre.close(); throw e }
        broken = false
        return Model(pre, dec, pos, vocab).also { model = it }
    }

    private companion object {
        const val TAG = "HayaiOcr"
    }
}

// hayai_onnx_config.json (pinned revision) and the model I/O
private const val PATCH = 16
private const val MIN_PATCHES = 64
private const val MAX_SCALE = 4.0
private const val PAD_TO = 8                  // pad_to_multiple_of: patch rows padded with zeros
internal const val BOS = 16001
internal const val EOS = 16002
internal const val PAD = 16000
private const val PATCH_DIM = PATCH * PATCH * 3
private const val POS_SIDE = 16               // pos_embedding.npy = (16·16, 768) float32
private const val POS_DIM = 768
internal const val MAX_NEW_TOKENS = 128       // inference_onnx.py ocr() default
private val PATCH_BUDGETS = intArrayOf(128, 192, 256, 384)

private fun logitsArgmax(t: OnnxTensor): Int {
    val b = t.floatBuffer                     // [1, vocab]
    var best = 0
    for (i in 1 until b.remaining()) if (b.get(i) > b.get(best)) best = i
    return best
}

/**
 * Greedy decode as inference_onnx.py: [first] = the prefill's token; [next] (step 1.., previous token) = the next
 * token, negative = abort. Returns every token up to and including EOS/PAD; null when aborted or unfinished
 * (no EOS/PAD within [MAX_NEW_TOKENS], where inference_onnx.py keeps the text): the caller then keeps ML Kit's text.
 */
internal fun hayaiDecode(first: Int, next: (Int, Int) -> Int): List<Int>? {
    val out = arrayListOf(first)
    var step = 1
    while (out.last() != EOS && out.last() != PAD && step < MAX_NEW_TOKENS) {
        val n = next(step++, out.last())
        if (n < 0) return null
        out += n
    }
    return if (out.last() == EOS || out.last() == PAD) out else null
}

/** NaFlex target size for a [maxPatches] budget: (target height, width, patch rows, patch columns). _naflex_target_size. */
internal fun naflexSize(height: Int, width: Int, maxPatches: Int): IntArray {
    fun dims(s: Double): IntArray {
        val th = max(PATCH, ceil(height * s / PATCH).toInt() * PATCH)
        val tw = max(PATCH, ceil(width * s / PATCH).toInt() * PATCH)
        return intArrayOf(th, tw, th / PATCH, tw / PATCH)
    }
    fun search(lo0: Double, hi0: Double, limit: Int): Double {
        var lo = lo0
        var hi = hi0
        while (hi - lo >= 1e-5) {
            val s = 0.5 * (lo + hi)
            val d = dims(s)
            if (d[2] * d[3] <= limit) lo = s else hi = s
        }
        return lo
    }
    val s = search(1e-5, MAX_SCALE, maxPatches)
    val d = dims(s)
    return if (d[2] * d[3] < MIN_PATCHES) dims(search(s, 100.0, min(MIN_PATCHES, maxPatches))) else d
}

/** The patch budget chosen by inference_onnx.py's max_patches="auto" routing (_select_best_max_patches). */
internal fun patchBudget(height: Int, width: Int): Int {
    val n = IntArray(4)
    val sc = DoubleArray(4)
    PATCH_BUDGETS.forEachIndexed { i, mp ->
        val (th, tw, nh, nw) = naflexSize(height, width, mp)
        n[i] = nh * nw
        sc[i] = min(th.toDouble() / max(1, height), tw.toDouble() / max(1, width))
    }
    val (n128, n192, n256, n384) = n
    val (s128, s192, s256) = sc
    if (n128 == n384) return 128
    val hs = max(1, height)
    val ws = max(1, width)
    val aspect = max(hs, ws).toDouble() / min(hs, ws)
    val wOverH = ws.toDouble() / hs
    val square = wOverH in 0.77..1.30
    val horizontal = wOverH > 1.30
    if (!square) {
        if (!horizontal && s128 >= 1.65 && aspect < 3.8) return 128
        if (horizontal && s128 >= 2.35 && aspect < 3.2) return 128
    }
    if (n384 > n256 && (s256 < 1.28 || (square && s256 < 2.20) || (horizontal && s256 < 1.45) ||
            (aspect >= 3.8 && s256 < 1.75) || (aspect >= 5.0 && s256 < 2.20))) return 384
    if (n192 == n128) return 128
    if (n256 == n192) return 192
    if (!square) {
        if (!horizontal && s192 >= 1.55 && aspect < 3.6) return 192
        if (horizontal && s192 >= 1.85 && aspect < 3.0) return 192
    }
    return 256
}

/** Prefill input for one crop: [rows] padded patch rows ([pixels], [pos] row-major), [nh]×[nw] real patches, [lVis] vision tokens. */
internal class HayaiInput(val pixels: FloatArray, val pos: FloatArray, val rows: Int, val nh: Int, val nw: Int, val lVis: Int)

private val SCALE = (2.0 / 255.0).toFloat()   // numpy: uint8 patches as float32 * 2/255 - 1

/** _preprocess for one ARGB crop: RGB, PIL bilinear resize to the NaFlex size, 16×16×3 patches in [-1, 1], pos-embeds. */
internal fun hayaiInput(argb: IntArray, w: Int, h: Int, posGrid: FloatArray): HayaiInput {
    val (th, tw, nh, nw) = naflexSize(h, w, patchBudget(h, w))
    val rgb = pilBilinear(argb, w, h, tw, th)
    val n = nh * nw
    val rows = max(PAD_TO, (n + PAD_TO - 1) / PAD_TO * PAD_TO)
    val px = FloatArray(rows * PATCH_DIM)
    var o = 0
    for (pi in 0 until nh) for (pj in 0 until nw) for (y in 0 until PATCH) for (x in 0 until PATCH) {
        val c = rgb[(pi * PATCH + y) * tw + pj * PATCH + x]
        for (sh in intArrayOf(16, 8, 0)) px[o++] = (c shr sh and 0xFF).toFloat() * SCALE - 1f
    }
    val pos = posEmbeds(posGrid, nh, nw).copyOf(rows * POS_DIM)
    return HayaiInput(px, pos, rows, nh, nw, ((nh + 1) / 2) * ((nw + 1) / 2))
}

/**
 * PIL's Image.resize(BILINEAR) on 8-bit RGB, bit for bit (Resample.c): triangle filter widened when shrinking,
 * coefficients in 22-bit fixed point, horizontal pass first (only when the width changes) rounded to 8 bits, then
 * the vertical pass (only when the height changes). Returns 0xRRGGBB pixels, row-major [tw]×[th].
 */
internal fun pilBilinear(argb: IntArray, w: Int, h: Int, tw: Int, th: Int): IntArray {
    var src = argb
    if (tw != w) {
        val (lo, kk, ks) = pilCoeffs(w, tw)
        val s = src
        src = IntArray(tw * h) { i ->
            val y = i / tw
            val x = i % tw
            pilPixel(ks, kk, x) { k -> s[y * w + lo[x] + k] }
        }
    }
    if (th != h) {
        val (lo, kk, ks) = pilCoeffs(h, th)
        val s = src
        src = IntArray(tw * th) { i ->
            val y = i / tw
            val x = i % tw
            pilPixel(ks, kk, y) { k -> s[(lo[y] + k) * tw + x] }
        }
    }
    return src
}

private const val PRECISION_BITS = 32 - 8 - 2

/** One output pixel: the [i]-th row of [kk] (size [ks], fixed point) over the input pixels [at]; per channel, clipped. */
private inline fun pilPixel(ks: Int, kk: IntArray, i: Int, at: (Int) -> Int): Int {
    var r = 1 shl (PRECISION_BITS - 1)
    var g = r
    var b = r
    for (k in 0 until ks) {
        val wt = kk[i * ks + k]
        if (wt == 0) continue
        val c = at(k)
        r += (c shr 16 and 0xFF) * wt
        g += (c shr 8 and 0xFF) * wt
        b += (c and 0xFF) * wt
    }
    return (clip8(r) shl 16) or (clip8(g) shl 8) or clip8(b)
}

private fun clip8(v: Int): Int = if (v >= (1 shl PRECISION_BITS shl 8)) 255 else if (v <= 0) 0 else v shr PRECISION_BITS

/** precompute_coeffs + normalize_coeffs_8bpc: per output index its first input index, fixed-point weights (zero past its span), kernel size. */
private fun pilCoeffs(inSize: Int, outSize: Int): Triple<IntArray, IntArray, Int> {
    val scale = inSize.toDouble() / outSize
    val filterScale = max(1.0, scale)
    val support = filterScale             // bilinear support 1.0
    val ss = 1.0 / filterScale
    val ks = ceil(support).toInt() * 2 + 1
    val lo = IntArray(outSize)
    val kk = IntArray(outSize * ks)
    val wt = DoubleArray(ks)
    for (xx in 0 until outSize) {
        val center = (xx + 0.5) * scale
        val xmin = max(0, (center - support + 0.5).toInt())
        val xmax = min(inSize, (center + support + 0.5).toInt()) - xmin
        var ww = 0.0
        for (x in 0 until xmax) {
            val t = abs((x + xmin - center + 0.5) * ss)
            wt[x] = if (t < 1.0) 1.0 - t else 0.0
            ww += wt[x]
        }
        for (x in 0 until xmax) {
            val k = if (ww != 0.0) wt[x] / ww else wt[x]
            kk[xx * ks + x] = (if (k < 0) -0.5 + k * (1 shl PRECISION_BITS) else 0.5 + k * (1 shl PRECISION_BITS)).toInt()
        }
        lo[xx] = xmin
    }
    return Triple(lo, kk, ks)
}

/** Anti-aliased (triangle) 1-D weights from [inSize] grid cells to [outSize], rows normalised; float32 like _aa_1d. */
private fun aa1d(outSize: Int, inSize: Int): FloatArray {
    val scale = inSize.toDouble() / outSize
    val inv = (if (scale > 1.0) 1.0 / scale else 1.0).toFloat()
    val sf = scale.toFloat()
    val wt = FloatArray(outSize * inSize)
    for (i in 0 until outSize) {
        val c = sf * (i + 0.5f)
        var sum = 0f
        for (j in 0 until inSize) {
            val v = max(0f, 1f - abs(j + 0.5f - c) * inv)
            wt[i * inSize + j] = v
            sum += v
        }
        for (j in 0 until inSize) wt[i * inSize + j] /= max(sum, 1e-12f)
    }
    return wt
}

/** _pos_embed: the 16×16×768 [grid] resampled to [nh]×[nw] (einsum ih,jw,hwd->ijd), row-major (nh·nw, 768). */
internal fun posEmbeds(grid: FloatArray, nh: Int, nw: Int): FloatArray {
    val wh = aa1d(nh, POS_SIDE)
    val ww = aa1d(nw, POS_SIDE)
    val tmp = DoubleArray(POS_SIDE * nw * POS_DIM)    // [h, j, d] = Σw ww[j,w]·grid[h,w,d]
    for (hh in 0 until POS_SIDE) for (j in 0 until nw) for (wc in 0 until POS_SIDE) {
        val f = ww[j * POS_SIDE + wc].toDouble()
        if (f == 0.0) continue
        val g = (hh * POS_SIDE + wc) * POS_DIM
        val t = (hh * nw + j) * POS_DIM
        for (d in 0 until POS_DIM) tmp[t + d] += f * grid[g + d]
    }
    val out = FloatArray(nh * nw * POS_DIM)
    val acc = DoubleArray(POS_DIM)
    for (i in 0 until nh) for (j in 0 until nw) {
        acc.fill(0.0)
        for (hh in 0 until POS_SIDE) {
            val f = wh[i * POS_SIDE + hh].toDouble()
            if (f == 0.0) continue
            val t = (hh * nw + j) * POS_DIM
            for (d in 0 until POS_DIM) acc[d] += f * tmp[t + d]
        }
        val o = (i * nw + j) * POS_DIM
        for (d in 0 until POS_DIM) out[o + d] = acc[d].toFloat()
    }
    return out
}

/** pos_embedding.npy: a little-endian float32 C-order array of shape (16·16, 768); anything else fails loudly. */
internal fun readPosGrid(f: File): FloatArray {
    val bytes = f.readBytes()
    require(bytes.size > 10 && String(bytes, 1, 5, Charsets.US_ASCII) == "NUMPY") { "expected a .npy file at $f" }
    val v1 = bytes[6].toInt() == 1
    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val headerLen = if (v1) bb.getShort(8).toInt() and 0xFFFF else bb.getInt(8)
    val start = if (v1) 10 else 12
    val header = String(bytes, start, headerLen, Charsets.ISO_8859_1).replace(" ", "")
    val want = "'descr':'<f4','fortran_order':False,'shape':(${POS_SIDE * POS_SIDE},$POS_DIM)"
    require(want in header) { "expected $want in $f, got $header" }
    val out = FloatArray(POS_SIDE * POS_SIDE * POS_DIM)
    bb.position(start + headerLen)
    bb.asFloatBuffer().get(out)
    return out
}

/**
 * id -> token of tokenizer.json's BPE `model.vocab` (16000 ids, each once); anything else fails loudly.
 * ponytail: a scanner for this one object, not a JSON library.
 */
internal fun readVocab(json: String): Array<String?> {
    var i = json.indexOf("\"vocab\"", json.indexOf("\"model\""))
    require(i >= 0) { "expected model.vocab in tokenizer.json" }
    i = json.indexOf('{', i) + 1
    val vocab = arrayOfNulls<String>(PAD)          // ids 0..15999; 16000+ are added special tokens
    var count = 0
    fun skipWs() { while (json[i].isWhitespace() || json[i] == ',') i++ }
    while (true) {
        skipWs()
        if (json[i] == '}') break
        require(json[i] == '"') { "expected a vocab key at $i, got ${json[i]}" }
        val key = StringBuilder()
        i++
        while (json[i] != '"') {
            if (json[i] == '\\') {
                i++
                when (val e = json[i]) {
                    'u' -> { key.append(json.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                    'n' -> key.append('\n')
                    't' -> key.append('\t')
                    'r' -> key.append('\r')
                    'b' -> key.append('\b')
                    'f' -> key.append('\u000C')
                    else -> key.append(e)                // \" \\ \/
                }
            } else key.append(json[i])
            i++
        }
        i = json.indexOf(':', i) + 1
        while (json[i].isWhitespace()) i++
        val end = (i until json.length).first { !json[it].isDigit() }
        val id = json.substring(i, end).toInt()
        i = end
        require(id in vocab.indices && vocab[id] == null) { "expected unique vocab ids 0..${PAD - 1}, got $id" }
        vocab[id] = key.toString()
        count++
    }
    require(count == PAD) { "expected $PAD vocab entries, got $count" }
    return vocab
}

/** GPT-2 byte-level alphabet: the character each byte is written as in a token, inverted (char -> byte). */
private val BYTE_OF: Map<Char, Int> = run {
    val bs = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toMutableList()
    val cs = bs.toMutableList()
    var n = 0
    for (b in 0 until 256) if (b !in bs) { bs += b; cs += 256 + n++ }
    cs.indices.associate { cs[it].toChar() to bs[it] }
}

/**
 * Token ids -> text as tokenizers' decode(skip_special_tokens=True) with the ByteLevel decoder: special ids (0..3,
 * 16000+) dropped, each token's characters mapped back to bytes (a token with a character outside the alphabet
 * keeps its UTF-8 bytes), then UTF-8 with invalid bytes replaced, then all whitespace removed (a newline would split
 * the paragraph's pill into two columns).
 */
internal fun hayaiText(ids: List<Int>, vocab: Array<String?>): String {
    val out = java.io.ByteArrayOutputStream()
    for (id in ids) {
        if (id < 4 || id >= vocab.size) continue
        val t = vocab[id] ?: continue
        if (t.all { it in BYTE_OF }) t.forEach { out.write(BYTE_OF.getValue(it)) } else out.write(t.toByteArray(Charsets.UTF_8))
    }
    return out.toString(Charsets.UTF_8.name()).filterNot { it.isWhitespace() }
}
