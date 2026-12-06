package ocria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * LayoutNet (`tablenet.onnx`): joint table/layout model over a page's text units.
 *
 * Ported from LiteParse's `table_model/features.rs` and `table_model/net.rs` (Apache-2.0,
 * © LlamaIndex). Feature layout is [N, 68]: 21 geometry/text/style, 32 Fourier terms of the
 * centre, 8 projection signals, 5 ruling-line features, then block and leaf ids.
 *
 * Differences from the reference: no ruling-line detection (the model supports it — `pairf`
 * stays zero and the rule flag is 0), and projection signals are absent (`proj = None`), which
 * is the same code path LiteParse takes for OCR-only pages.
 */
class LayoutNet(
    private val session: OrtSession,
    private val env: OrtEnvironment,
) {

    data class Unit(val bx: DoubleArray, val text: String, val h: Double) {
        init { require(bx.size == 4) }
    }

    data class Logits(
        val n: Int,
        val node: FloatArray,
        val pair: FloatArray,
        val cls: FloatArray,
        val nCls: Int,
        val nPair: Int,
    ) {
        fun node(i: Int, k: Int): Float = node[i * 2 + k]
        fun pairHead(k: Int, i: Int, j: Int): Float = pair[(k * n + i) * n + j]
    }

    /** Run the model; `page` is the rendered page used for the image branch. */
    fun run(units: List<Unit>, wh: Pair<Double, Double>, page: Img, scale: Double): Logits? {
        val n = units.size
        if (n < 2) return null
        val feats = unitFeatures(units, wh)
        val pairf = FloatArray(n * n * 2)
        val (canvas, boxes, valid, side) = imageInput(units, page, scale)

        val inputs = HashMap<String, OnnxTensor>()
        try {
            inputs["feats"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(feats), longArrayOf(1, n.toLong(), FEAT_DIM.toLong()),
            )
            inputs["mask"] = env.createTensorOfBooleans(BooleanArray(n) { true })
            inputs["pairf"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(pairf), longArrayOf(1, n.toLong(), n.toLong(), 2),
            )
            inputs["image"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(canvas), longArrayOf(1, 1, side.toLong(), side.toLong()),
            )
            inputs["boxes"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(boxes), longArrayOf(1, n.toLong(), 4),
            )
            inputs["valid"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(valid), longArrayOf(1, 2),
            )
            session.run(inputs).use { res ->
                val node = res.get("node").orElseThrow() as OnnxTensor
                val pair = res.get("pair").orElseThrow() as OnnxTensor
                val cls = res.get("cls").orElseThrow() as OnnxTensor
                val nodeArr = floats(node)
                val pairArr = floats(pair)
                val clsArr = floats(cls)
                return Logits(
                    n = n,
                    node = nodeArr,
                    pair = pairArr,
                    cls = clsArr,
                    nCls = cls.info.shape[2].toInt(),
                    nPair = pair.info.shape[1].toInt(),
                )
            }
        } finally {
            for (t in inputs.values) runCatching { t.close() }
        }
    }

    /** Boolean tensor through the generic overload (ORT's Java API has no bool buffer factory). */
    private fun OrtEnvironment.createTensorOfBooleans(values: BooleanArray): OnnxTensor =
        OnnxTensor.createTensor(this, arrayOf(values)) as OnnxTensor

    private fun floats(t: OnnxTensor): FloatArray {
        val fb = t.floatBuffer
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    // ------------------------------------------------------------------ inputs

    /**
     * `PageImage::input`: ink on a 1024 square canvas and the unit boxes as fractions of the
     * page's longest side (the canvas covers the page, padding the shorter side).
     */
    private fun imageInput(
        units: List<Unit>,
        page: Img,
        scale: Double,
    ): Quadruple<FloatArray, FloatArray, FloatArray, Int> {
        val side = IMG_SIDE
        val longSide = maxOf(page.width, page.height)
        val f = side.toDouble() / longSide
        val w = (page.width * f).toInt().coerceAtLeast(1)
        val h = (page.height * f).toInt().coerceAtLeast(1)
        val gray = ImgOps.resizeArea(PageOps.toGray(page), w, h)
        val canvas = FloatArray(side * side)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val g = PageOps.grayAt(gray, x, y)
                canvas[y * side + x] = (255 - g) / 255f
            }
        }
        val pageLongPoints = (maxOf(page.width, page.height) / scale)
        val boxes = FloatArray(units.size * 4)
        for ((i, u) in units.withIndex()) {
            for (k in 0 until 4) {
                boxes[i * 4 + k] = (u.bx[k] / pageLongPoints).coerceIn(0.0, 1.0).toFloat()
            }
        }
        return Quadruple(canvas, boxes, floatArrayOf(w.toFloat() / side, h.toFloat() / side), side)
    }

    /** Port of `tn_core.unit_features` with `rules = None` and no projection signals. */
    fun unitFeatures(units: List<Unit>, wh: Pair<Double, Double>): FloatArray {
        val (wPg, hPg) = wh
        val n = units.size
        val f = FloatArray(n * FEAT_DIM)
        if (n == 0) return f
        val b = units.map { it.bx }
        val h = units.map { maxOf(it.h, 0.5) }
        val hm = median(h)
        val mid = b.map { (it[1] + it[3]) / 2.0 }
        for (i in 0 until n) {
            var nRow = 0.0
            var gapL = 20.0
            var gapR = 20.0
            var lmax = Double.NEGATIVE_INFINITY
            var rmin = Double.POSITIVE_INFINITY
            var hasL = false
            var hasR = false
            for (j in 0 until n) {
                val same = kotlin.math.abs(mid[j] - mid[i]) < 0.5 * maxOf(h[j], h[i])
                if (!same) continue
                nRow += 1.0
                if (j == i) continue
                if (b[j][2] <= b[i][0] + 0.5 * h[i]) {
                    hasL = true
                    if (b[j][2] > lmax) lmax = b[j][2]
                }
                if (b[j][0] >= b[i][2] - 0.5 * h[i]) {
                    hasR = true
                    if (b[j][0] < rmin) rmin = b[j][0]
                }
            }
            if (hasL) gapL = minOf(20.0, (b[i][0] - lmax) / hm)
            if (hasR) gapR = minOf(20.0, (rmin - b[i][2]) / hm)

            val cx = (b[i][0] + b[i][2]) / 2.0 / wPg
            val cy = (b[i][1] + b[i][3]) / 2.0 / hPg
            val t = units[i].text
            val len = t.length.toDouble()
            val nAlpha = t.count { it.isLetter() }.toDouble()
            val dig = t.count { it.isDigit() } / maxOf(1.0, len)
            val alpha = nAlpha / maxOf(1.0, len)
            val upper = if (nAlpha > 0) t.count { it.isUpperCase() } / nAlpha else 0.0
            val words = t.split(Regex("\\s+")).filter { it.isNotEmpty() }.size.toDouble()
            val numeric = if (isNumericText(t)) 1.0 else 0.0
            val tr = t.trimEnd()
            val endp = if (tr.endsWith('.') || tr.endsWith(':') || tr.endsWith(';') || tr.endsWith(',')) 1.0 else 0.0

            val row = i * FEAT_DIM
            val base = doubleArrayOf(
                cx, cy,
                (b[i][2] - b[i][0]) / wPg,
                (b[i][3] - b[i][1]) / hPg,
                b[i][0] / wPg, b[i][2] / wPg,
                b[i][1] / hPg, b[i][3] / hPg,
                h[i] / hm,
                Math.log1p(len) / 5.0,
                Math.log1p(words) / 3.0,
                dig, alpha, upper, numeric, endp,
                Math.log1p(nRow) / 3.0,
                gapL / 20.0, gapR / 20.0,
                0.0, 0.0, // bold unknown: 0,0
            )
            for (k in base.indices) f[row + k] = base[k].toFloat()
            var k = 21
            for (q in 0 until N_FOURIER) {
                val fr = Math.pow(2.0, q.toDouble()) * Math.PI
                f[row + k] = Math.sin(fr * cx).toFloat()
                f[row + k + 1] = Math.cos(fr * cx).toFloat()
                f[row + k + 2] = Math.sin(fr * cy).toFloat()
                f[row + k + 3] = Math.cos(fr * cy).toFloat()
                k += 4
            }
            k += 8   // projection signals absent
            k += 5   // ruling-line features absent (flag stays 0)
            f[row + k] = -1f  // block id
            f[row + k + 1] = -1f // leaf id
        }
        return f
    }

    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return 1.0
        val s = v.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /** `tn_core._NUM`. */
    private fun isNumericText(t: String): Boolean {
        val lead = " \t([$€£¥+\u2013\u2212±<>\u2264\u2265~-"
        val body = ".,"
        val tail = "%)\\]*†‡§abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var i = 0
        while (i < t.length && t[i] in lead) i++
        val start = i
        var digits = 0
        while (i < t.length && (t[i].isDigit() || t[i] in body)) {
            if (t[i].isDigit()) digits++
            i++
        }
        if (digits == 0) return false
        while (i < t.length && t[i] in tail) i++
        return i == t.length && start < i
    }

    /** Per-unit block class probabilities (softmax over the class head). */
    fun classes(l: Logits): List<FloatArray> = (0 until l.n).map { i ->
        val row = FloatArray(l.nCls) { l.cls[i * l.nCls + it] }
        val m = row.max()
        var sum = 0.0f
        for (k in row.indices) { row[k] = Math.exp((row[k] - m).toDouble()).toFloat(); sum += row[k] }
        for (k in row.indices) row[k] /= sum
        row
    }

    /** Layout blocks: units grouped by the same_block head, labelled by their summed classes. */
    fun blocks(units: List<Unit>, l: Logits): List<DocBlock> {
        if (l.nPair < 5) return emptyList()
        val p = DoubleArray(l.n * l.n) { i ->
            val a = i / l.n
            val b = i % l.n
            l.pairHead(4, a, b).toDouble()
        }
        val groups = TableDecode.avgLink(p, l.n, 0.0)
        val cls = classes(l)
        return groups.mapNotNull { g ->
            if (g.isEmpty()) return@mapNotNull null
            val sums = FloatArray(l.nCls)
            for (i in g) for (k in 0 until l.nCls) sums[k] += cls[i][k]
            val best = sums.indices.maxBy { sums[it] }
            val boxes = g.map { units[it].bx }
            val order = TableDecode.readingOrder(boxes)
            val b = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
            for (i in g) {
                val u = units[i].bx
                if (u[0] < b[0]) b[0] = u[0]
                if (u[1] < b[1]) b[1] = u[1]
                if (u[2] > b[2]) b[2] = u[2]
                if (u[3] > b[3]) b[3] = u[3]
            }
            DocBlock(
                kind = BLOCK_CLASSES.getOrElse(best) { "Text" },
                bbox = BBox(b[0], b[1], b[2] - b[0], b[3] - b[1]),
                text = order.joinToString(" ") { units[g[it]].text },
                units = order.map { g[it] },
            )
        }.sortedWith(compareBy({ it.bbox.y }, { it.bbox.x }))
    }

    data class DocBlock(val kind: String, val bbox: BBox, val text: String, val units: List<Int>)

    data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    companion object {
        const val IMG_SIDE = 1024
        const val FEAT_DIM = 68
        const val N_FOURIER = 8

        /** Block classes of the class head (`build_grounded.py BLOCK_CLASSES`). */
        val BLOCK_CLASSES = listOf(
            "Text", "Heading", "Title", "PageHeader", "PageFooter", "List", "Table",
            "Caption", "Footnote", "Formula", "Code", "FigureText", "KeyValue",
        )
    }
}
