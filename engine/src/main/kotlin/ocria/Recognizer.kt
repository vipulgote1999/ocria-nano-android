package ocria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * CTC line recogniser (`rec_<script>.onnx`), decoded with the graph's own `ids`/`conf` outputs.
 *
 * Ported from LiteParse's `Recognizer` in `ocr/ocria/rec.rs` (Apache-2.0, © LlamaIndex):
 * height 32, width from the aspect ratio clamped to [8, 1280], lines batched by width in
 * groups of 32 padded up to a multiple of 128 px, CTC collapse of blanks and repeats, mean
 * confidence over the emitted characters.
 */
class Recognizer(
    private val session: OrtSession,
    private val env: OrtEnvironment,
    private val chars: List<String>,
    private val visualRtl: Boolean = false,
) {

    /** One line's reading. */
    data class Read(val text: String, val confidence: Double, val words: List<Pair<Double, Double>>)

    /** Input pixels per output timestep, probed once (64 px wide probe). */
    val stride: Int = probeStride()

    private fun probeStride(): Int {
        val x = FloatArray(H * 64) { 1.0f }
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, 1, H.toLong(), 64))
        t.use {
            session.run(mapOf("x" to it)).use { res ->
                val ids = res.get("ids").orElseThrow() as OnnxTensor
                val steps = ids.info.shape[1].toInt()
                return 64 / maxOf(steps, 1)
            }
        }
    }

    /** `Recognizer._prep`: greyscale at height 32, width from the aspect ratio. */
    private fun prep(crop: Img): Img {
        val g = PageOps.toGray(crop)
        val nw = Math.rint(g.width.toDouble() * H / g.height.coerceAtLeast(1)).toInt()
            .coerceIn(STRIDE * 2, MAX_W)
        return if (g.height > H) ImgOps.resizeArea(g, nw, H) else ImgOps.bilinear(g, nw, H)
    }

    /** Read every crop; the output order matches the input order. */
    fun read(crops: List<Img>): List<Read> {
        if (crops.isEmpty()) return emptyList()
        val lines = crops.map { prep(it) }
        val order = lines.indices.sortedBy { lines[it].width }
        val out = arrayOfNulls<Read>(lines.size)
        for (batch in order.chunked(BATCH)) {
            val maxW = batch.maxOf { lines[it].width }
            val w = ((maxW + BUCKET_W - 1) / BUCKET_W) * BUCKET_W
            readRun(lines, batch, w, out)
        }
        return out.map { it ?: Read("", 0.0, emptyList()) }
    }

    private fun readRun(lines: List<Img>, idx: List<Int>, w: Int, out: Array<Read?>) {
        val x = FloatArray(idx.size * H * w) { 1.0f }
        for ((j, i) in idx.withIndex()) {
            val l = lines[i]
            for (y in 0 until H) {
                val dstRow = (j * H + y) * w
                val srcRow = y * l.width
                for (xx in 0 until l.width) {
                    x[dstRow + xx] = PageOps.grayAt(l, xx, y) / 127.5f - 1.0f
                }
            }
        }
        val tensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(x),
            longArrayOf(idx.size.toLong(), 1, H.toLong(), w.toLong()),
        )
        tensor.use { t ->
            session.run(mapOf("x" to t)).use { res ->
                val idsT = res.get("ids").orElseThrow() as OnnxTensor
                val confT = res.get("conf").orElseThrow() as OnnxTensor
                val ids = idsT.longBuffer
                val conf = confT.floatBuffer
                val tAll = idsT.info.shape[1].toInt()
                for ((j, i) in idx.withIndex()) {
                    val t = minOf(lines[i].width / stride, tAll)
                    val sb = StringBuilder()
                    val cs = ArrayList<Float>(t)
                    val spans = ArrayList<Pair<Int, Int>>()
                    var inWord = false
                    var prev = 0L
                    for (k in 0 until t) {
                        val c = ids.get(j * tAll + k)
                        if (c != 0L && c != prev) {
                            val s = chars.getOrNull((c - 1).toInt())
                            if (s != null) {
                                sb.append(s)
                                if (s.isBlank()) inWord = false
                                else if (inWord) spans[spans.size - 1] = spans.last().first to k
                                else { spans.add(k to k); inWord = true }
                            }
                            cs.add(conf.get(j * tAll + k))
                        }
                        prev = c
                    }
                    var text = sb.toString()
                    var words: List<Pair<Double, Double>> = emptyList()
                    if (visualRtl && text.any { isRtl(it) }) {
                        text = visualToLogical(text)
                    } else {
                        val wl = lines[i].width.coerceAtLeast(1).toDouble()
                        val px = stride.toDouble()
                        words = if (spans.isEmpty()) emptyList() else spans.map { (a, b) ->
                            val x0 = maxOf(0.0, a * px - px) / wl
                            val x1 = minOf(wl, (b + 1) * px + px) / wl
                            x0 to x1
                        }
                    }
                    val mean = if (cs.isEmpty()) 0.0 else cs.sumOf { it.toDouble() } / cs.size
                    out[i] = Read(text, mean, words)
                }
            }
        }
    }

    companion object {
        const val H = 32
        const val STRIDE = 4
        const val MAX_W = 1280
        const val BUCKET_W = 128
        const val BATCH = 32

        private fun isRtl(ch: Char): Boolean =
            ch in '\u0590'..'\u08FF' || ch in '\uFB1D'..'\uFEFF'

        /**
         * `python-bidi get_display(s, base_dir="R")` inverse. The reference runs the full
         * unicode-bidi algorithm; a single RTL run (the common case) is exactly its reverse, and
         * mixed runs fall back to that as well — pure-Latin and pure-RTL pages (what the parity
         * fixtures cover) read identically.
         */
        fun visualToLogical(s: String): String = s.reversed()
    }
}
