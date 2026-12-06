package ocria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Text-line detector: `det.onnx` segmentation map → connected components → line quads.
 *
 * Ported from LiteParse's `ocr/ocria/det.rs` (Apache-2.0, © LlamaIndex). Milestone 4
 * covers the first pass at `long_side`; the adaptive fine pass for dense small print is
 * not ported yet.
 */
class Detector(
    private val session: OrtSession,
    private val env: OrtEnvironment,
    private val thresh: Double = Models.DET_THRESH,
    private val merge: Double = Models.DET_MERGE,
    val longSide: Int = DEFAULT_LONG_SIDE,
) {

    /** Kernel shrink ratio the detector targets were trained with. */
    private val shrink = 0.3
    private val minScore = 0.6

    /**
     * Second pass for pages of small print, as LiteParse's `Adaptive`: when the measured line
     * height (quantile 0.25, weighted by line length) is under 14 px at the first pass's scale
     * and the small lines cover at least 0.3% of the page, detect again with the long side
     * scaled to bring them to 22 px, then merge the two passes.
     */
    data class Adaptive(
        val minH: Double = 14.0,
        val targetH: Double = 22.0,
        val maxSide: Int = 3200,
        val quantile: Double = 0.25,
        val minCover: Double = 0.003,
    )

    var adaptive: Adaptive? = Adaptive()

    /** Long side for the fine pass and the small print's line height in image pixels. */
    private fun adaptiveSide(a: Adaptive, boxes: List<Quad>, scale: Double, img: Img): Pair<Int, Double>? {
        val smallH = smallPrintHeight(a, boxes, scale, img) ?: return null
        var side = (longSide * a.targetH / smallH).toInt().coerceAtMost(a.maxSide) / 32 * 32
        side = side.coerceAtMost(maxOf(img.width, img.height))
        if (side < longSide * ADAPTIVE_MIN_GAIN) return null
        return side to (smallH / scale)
    }

    /** The small print's line height at the first pass's scale, when the page has small print. */
    private fun smallPrintHeight(a: Adaptive, boxes: List<Quad>, scale: Double, img: Img): Double? {
        if (boxes.size < 8) return null
        val hs = boxes.map { q ->
            val len = Geom.norm(q[1].x - q[0].x, q[1].y - q[0].y)
            (Geom.quadH(q) * scale) to len
        }.filter { it.first >= ADAPTIVE_MIN_TEXT_H }
        if (hs.isEmpty()) return null
        val sorted = hs.sortedBy { it.first }
        val total = sorted.sumOf { it.second }
        var acc = 0.0
        var h = sorted.last().first
        for ((hk, len) in sorted) {
            acc += len
            if (acc >= a.quantile.coerceIn(0.0, 1.0) * total) { h = hk; break }
        }
        if (h >= a.minH) return null
        var cover = 0.0
        for (q in boxes) {
            val hq = Geom.quadH(q) * scale
            if (hq < ADAPTIVE_MIN_TEXT_H || hq >= a.minH) continue
            val e = Geom.extent(q)
            cover += (e[2] - e[0]) * (e[3] - e[1])
        }
        cover /= (img.width.toDouble() * img.height).coerceAtLeast(1.0)
        if (cover < a.minCover) return null
        return h
    }

    /**
     * Merge the two passes (LiteParse's `merge_scales`): every fine line, except that a coarse
     * line at least `displayH` tall replaces the fine pieces inside it when they are pieces of
     * the same line, and is kept when the fine pass found nothing under it.
     */
    fun mergeScales(coarse: List<Quad>, fine: List<Quad>, displayH: Double): List<Quad> {
        val dropFine = BooleanArray(fine.size)
        val kept = ArrayList<Quad>()
        for (b in coarse) {
            if (Geom.quadH(b) < displayH) continue
            val be = Geom.extent(b)
            val area = ((be[2] - be[0]) * (be[3] - be[1])).coerceAtLeast(1.0)
            var covered = 0.0
            for (f in fine) {
                val fe = Geom.extent(f)
                covered += maxOf(0.0, minOf(fe[2], be[2]) - maxOf(fe[0], be[0])) *
                    maxOf(0.0, minOf(fe[3], be[3]) - maxOf(fe[1], be[1]))
            }
            if (covered < MISSED * area) { kept.add(b); continue }
            val within = fine.indices.filter { i ->
                !dropFine[i] && Geom.centre(fine[i]).let { c ->
                    c.x >= be[0] && c.x <= be[2] && c.y >= be[1] && c.y <= be[3]
                }
            }
            val pieces = within.filter { Geom.quadH(fine[it]) >= SAME_LINE_H * Geom.quadH(b) }
            val lowerArea = within.filter { it !in pieces }.sumOf { i ->
                val e = Geom.extent(fine[i]); (e[2] - e[0]) * (e[3] - e[1])
            }
            if (pieces.isEmpty() || lowerArea >= BLOB * area) continue
            val span = pieces.maxOfOrNull { i -> Geom.extent(fine[i]).let { it[2] - it[0] } } ?: 0.0
            if (pieces.size >= 2 || span < WHOLE * (be[2] - be[0])) {
                for (i in pieces) dropFine[i] = true
                kept.add(b)
            }
        }
        for (i in fine.indices) if (!dropFine[i]) kept.add(fine[i])
        return kept
    }

    /** Line quads (TL, TR, BR, BL along the line) in image pixels, in reading-ish order. */
    fun detect(img: Img, timings: Timings? = null): List<Quad> {
        val (coarse, scale) = detectAt(img, longSide, timings)
        val a = adaptive ?: return coarse
        val side = adaptiveSide(a, coarse, scale, img) ?: return coarse
        val (fine, _) = detectAt(img, side.first, timings)
        val merged = mergeScales(coarse, fine, DISPLAY_RATIO * side.second).toMutableList()
        sortReading(merged)
        return merged
    }

    private fun detectAt(img: Img, longSide: Int, timings: Timings?): Pair<List<Quad>, Double> {
        val bigH = img.height.toDouble()
        val bigW = img.width.toDouble()
        val s = minOf(longSide / maxOf(bigH, bigW), 1.0)
        val h = maxOf(32, (Math.rint(bigH * s / 32.0).toInt()) * 32)
        val w = maxOf(32, (Math.rint(bigW * s / 32.0).toInt()) * 32)
        val sx = w / bigW
        val sy = h / bigH

        val small = timings?.stage("det_resize") { ImgOps.resizeArea(img, w, h) } ?: ImgOps.resizeArea(img, w, h)
        val x = FloatArray(3 * h * w)
        val plane = h * w
        for (i in 0 until plane) {
            val p = small.rgb[i]
            x[i] = ((p shr 16) and 0xFF) / 127.5f - 1.0f
            x[plane + i] = ((p shr 8) and 0xFF) / 127.5f - 1.0f
            x[2 * plane + i] = (p and 0xFF) / 127.5f - 1.0f
        }

        val tInfer = System.nanoTime()
        val input = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(x),
            longArrayOf(1, 3, h.toLong(), w.toLong()),
        )
        val prob: FloatArray
        val pw: Int
        val ph: Int
        input.use { t ->
            session.run(mapOf("x" to t)).use { res ->
                val out = res.get("prob").orElseThrow() as OnnxTensor
                val shape = out.info.shape
                ph = shape[2].toInt()
                pw = shape[3].toInt()
                val fb = out.floatBuffer
                prob = FloatArray(fb.remaining())
                fb.get(prob)
            }
        }

        val inferMs = (System.nanoTime() - tInfer) / 1_000_000.0
        timings?.add("det_infer", inferMs)
        val stride = (h.toFloat() / ph)
        val tPost = System.nanoTime()
        val mask = BooleanArray(prob.size) { prob[it] > thresh }
        val boxes = ArrayList<Quad>()

        for (comp in ImgOps.components4(mask, pw, ph)) {
            if (comp.pixels.size < 2) continue
            var sum = 0.0
            for ((px, py) in comp.pixels) sum += prob[py * pw + px]
            val mean = sum / comp.pixels.size
            if (mean < minScore) continue

            // hull of the component's pixel cells: each row's leftmost and rightmost cell
            val rows = comp.y1 - comp.y0 + 1
            val spanX0 = IntArray(rows) { Int.MAX_VALUE }
            val spanX1 = IntArray(rows) { 0 }
            for ((px, py) in comp.pixels) {
                val r = py - comp.y0
                if (px < spanX0[r]) spanX0[r] = px
                if (px > spanX1[r]) spanX1[r] = px
            }
            val pts = ArrayList<Geom.P>(rows * 4)
            for (i in 0 until rows) {
                val x0 = spanX0[i]
                if (x0 == Int.MAX_VALUE) continue
                val y = (comp.y0 + i).toDouble()
                val x1 = spanX1[i]
                for ((px, py) in listOf(
                    x0.toDouble() to y,
                    x0.toDouble() to y + 1.0,
                    x1.toDouble() + 1.0 to y,
                    x1.toDouble() + 1.0 to y + 1.0,
                )) {
                    pts.add(Geom.P(px * stride, py * stride))
                }
            }
            if (pts.size < 3) continue

            val r = Geom.minAreaRect(pts)
            // line height is the side nearer vertical, not the shorter side
            val wIsHorizontal = kotlin.math.abs(((r.angle + 90.0) % 180.0 + 180.0) % 180.0 - 90.0) < 45.0
            val kernelH = if (wIsHorizontal) r.h else r.w
            val lineH = kernelH / (1.0 - 2.0 * shrink)
            val d = shrink * lineH
            val expanded = r.copy(w = r.w + 2.0 * d, h = r.h + 2.0 * d)

            val quad = Geom.boxPoints(expanded).map { p ->
                Geom.P(
                    (p.x / sx).coerceIn(0.0, bigW),
                    (p.y / sy).coerceIn(0.0, bigH),
                )
            }
            boxes.add(Geom.orderQuad(quad))
        }

        var out: List<Quad> = boxes
        if (merge > 0.0) out = mergeCollinear(out, merge.toFloat())
        val sorted = out.toMutableList()
        sortReading(sorted)
        timings?.add("det_post", (System.nanoTime() - tPost) / 1_000_000.0)
        return sorted to s
    }

    // ------------------------------------------------------------------ merging

    /**
     * Join near-horizontal quads that continue one another (`lpocr_rec._merge_collinear`).
     * Each box links to its nearest qualifying right neighbour when that neighbour's nearest
     * left neighbour is the same box, and each chain becomes the rectangle spanning it along
     * its longest member's axis.
     */
    fun mergeCollinear(boxes: List<Quad>, gap: Float): List<Quad> {
        val maxTilt = 0.35f
        val maxPerp = 0.35f
        val minHRatio = 0.6f
        val maxDAngle = 0.07f
        val n = boxes.size
        if (n < 2) return boxes

        val c = boxes.map { Geom.centre(it) }
        val u = ArrayList<Geom.P>(n)
        val len = FloatArray(n)
        val hgt = FloatArray(n)
        for ((i, q) in boxes.withIndex()) {
            val dx = q[1].x - q[0].x
            val dy = q[1].y - q[0].y
            val l = maxOf(Geom.norm(dx, dy), 1e-3).toFloat()
            u.add(Geom.P(dx / l, dy / l))
            len[i] = l
            hgt[i] = maxOf(Geom.norm(q[3].x - q[0].x, q[3].y - q[0].y), 1e-3).toFloat()
        }
        val v = u.map { Geom.P(-it.y, it.x) }
        val flat = BooleanArray(n) { u[it].y.let { y -> kotlin.math.abs(y) <= maxTilt } && len[it] >= 0.5f * hgt[it] }
        val cosMin = 1.0f - maxDAngle * maxDAngle / 2.0f

        val right = IntArray(n) { -1 }
        val leftBest = FloatArray(n) { Float.POSITIVE_INFINITY }
        val leftBestIdx = IntArray(n) { -1 }

        for (a in 0 until n) {
            if (!flat[a]) continue
            var bestG = Float.POSITIVE_INFINITY
            var bestB = -1
            for (b in 0 until n) {
                if (a == b || !flat[b]) continue
                val dx = (c[b].x - c[a].x).toFloat()
                val dy = (c[b].y - c[a].y).toFloat()
                val along = dx * u[a].x.toFloat() + dy * u[a].y.toFloat()
                val perp = kotlin.math.abs(dx * v[a].x.toFloat() + dy * v[a].y.toFloat())
                val hm = (hgt[a] + hgt[b]) / 2.0f
                val g = along - (len[a] + len[b]) / 2.0f
                val ok = along > 0.0f &&
                    hgt[a].coerceAtMost(hgt[b]) / hgt[a].coerceAtLeast(hgt[b]) >= minHRatio &&
                    kotlin.math.abs((u[a].x * u[b].x + u[a].y * u[b].y).toFloat()) >= cosMin &&
                    perp <= maxPerp * hm &&
                    g <= gap * hm &&
                    g >= -0.5f * len[a].coerceAtMost(len[b])
                if (!ok) continue
                if (g < bestG) { bestG = g; bestB = b }
                if (g < leftBest[b]) { leftBest[b] = g; leftBestIdx[b] = a }
            }
            right[a] = bestB
        }

        val nxt = IntArray(n) { -1 }
        for (a in 0 until n) {
            val b = right[a]
            if (b >= 0 && leftBestIdx[b] == a) nxt[a] = b
        }
        val hasPrev = BooleanArray(n)
        for (b in nxt) if (b >= 0) hasPrev[b] = true

        val out = ArrayList<Quad>()
        val seen = BooleanArray(n)
        for (a in 0 until n) {
            if (hasPrev[a] || seen[a]) continue
            val chain = ArrayList<Int>()
            chain.add(a)
            seen[a] = true
            while (true) {
                val nx = nxt[chain.last()]
                if (nx < 0 || seen[nx]) break
                chain.add(nx)
                seen[nx] = true
            }
            if (chain.size == 1) { out.add(boxes[a]); continue }

            val pts = ArrayList<Geom.P>()
            for (i in chain) pts.addAll(boxes[i])
            var k = chain[0]
            for (i in chain) if (len[i] > len[k]) k = i
            val npf = pts.size.toFloat()
            val ca = Geom.P(pts.sumOf { it.x } / npf, pts.sumOf { it.y } / npf)
            val ua = u[k]
            val va = v[k]
            var a0 = Float.POSITIVE_INFINITY
            var a1 = Float.NEGATIVE_INFINITY
            var b0 = Float.POSITIVE_INFINITY
            var b1 = Float.NEGATIVE_INFINITY
            for (p in pts) {
                val dx = (p.x - ca.x).toFloat()
                val dy = (p.y - ca.y).toFloat()
                val pa = dx * ua.x.toFloat() + dy * ua.y.toFloat()
                val pb = dx * va.x.toFloat() + dy * va.y.toFloat()
                if (pa < a0) a0 = pa
                if (pa > a1) a1 = pa
                if (pb < b0) b0 = pb
                if (pb > b1) b1 = pb
            }
            val ac = (a0 + a1) / 2.0f
            val bc = (b0 + b1) / 2.0f
            val cx = (ac * ua.x + bc * va.x + ca.x).toFloat()
            val cy = (ac * ua.y + bc * va.y + ca.y).toFloat()
            val rr = Geom.RotRect(
                cx = cx.toDouble(), cy = cy.toDouble(),
                w = (a1 - a0).toDouble(), h = (b1 - b0).toDouble(),
                angle = Math.toDegrees(kotlin.math.atan2(ua.y, ua.x)),
            )
            out.add(Geom.orderQuad(Geom.boxPoints(rr)))
        }
        return out
    }

    /** Reading-ish order: row band of 8 px, then left edge (stable sort). */
    fun sortReading(boxes: MutableList<Quad>) {
        val order = boxes.indices.sortedWith(
            compareBy(
                { Math.rint(Geom.extent(boxes[it])[1] / 8.0) },
                { Geom.extent(boxes[it])[0] },
                { it },
            ),
        )
        val copy = boxes.toList()
        for (i in order.indices) boxes[i] = copy[order[i]]
    }

    companion object {
        /** LiteParse's native default (`det_long_side`). */
        const val DEFAULT_LONG_SIDE = 1600
        private const val ADAPTIVE_MIN_GAIN = 1.15
        private const val ADAPTIVE_MIN_TEXT_H = 6.0
        private const val DISPLAY_RATIO = 3.0
        // merge_scales thresholds
        private const val SAME_LINE_H = 0.6
        private const val MISSED = 0.2
        private const val BLOB = 0.4
        private const val WHOLE = 0.8
    }
}

typealias Quad = List<Geom.P>
