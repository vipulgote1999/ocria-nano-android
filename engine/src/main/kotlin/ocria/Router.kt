package ocria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Script router: picks one of the four recognisers per line and detects upside-down pages.
 *
 * Ported from LiteParse's `Router` in `ocr/ocria/rec.rs` (Apache-2.0, © LlamaIndex).
 * Group order is `GROUPS = ["latin", "cjk", "rtl", "world"]`.
 */
class Router(
    private val session: OrtSession,
    private val env: OrtEnvironment,
) {

    data class PageRoute(
        /** Group index per crop. */
        val groups: List<Int>,
        /** Read the page upside down. */
        val flip: Boolean,
        /** Each group's share of the page's line width, in GROUPS order. */
        val share: DoubleArray,
    )

    /** Tiles a line to the router width: (crop → 32 px tall greyscale → wrapped to 512). */
    private fun prep(crop: Img): FloatArray {
        val g = PageOps.toGray(crop)
        val nw = ((g.width.toDouble() * H / g.height.coerceAtLeast(1)).let { Math.rint(it).toInt() })
            .coerceIn(8, Int.MAX_VALUE)
        val resized = if (g.height > H) ImgOps.resizeArea(g, nw, H) else ImgOps.bilinear(g, nw, H)
        val x = FloatArray(H * ROUTER_W)
        for (y in 0 until H) {
            for (xx in 0 until ROUTER_W) {
                val v = PageOps.grayAt(resized, xx % resized.width, y)
                x[y * ROUTER_W + xx] = v / 127.5f - 1.0f
            }
        }
        return x
    }

    private fun softmax(z: FloatArray): FloatArray {
        var m = -Float.MAX_VALUE
        for (v in z) if (v > m) m = v
        var s = 0.0f
        val e = FloatArray(z.size)
        for (i in z.indices) { e[i] = Math.exp((z[i] - m).toDouble()).toFloat(); s += e[i] }
        for (i in z.indices) e[i] /= s
        return e
    }

    private fun probs(crops: List<Img>): Pair<List<FloatArray>, List<Float>> {
        val gs = ArrayList<FloatArray>(crops.size)
        val fs = ArrayList<Float>(crops.size)
        for (part in crops.chunked(ROUTER_BATCH)) {
            val x = FloatArray(part.size * H * ROUTER_W)
            for ((j, c) in part.withIndex()) {
                val p = prep(c)
                System.arraycopy(p, 0, x, j * H * ROUTER_W, p.size)
            }
            val tensor = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(x),
                longArrayOf(part.size.toLong(), 1, H.toLong(), ROUTER_W.toLong()),
            )
            tensor.use { t ->
                session.run(mapOf("x" to t)).use { res ->
                    val g = (res.get("group").orElseThrow() as OnnxTensor).floatBuffer
                    val f = (res.get("flip").orElseThrow() as OnnxTensor).floatBuffer
                    for (j in part.indices) {
                        val gv = FloatArray(4) { g.get(j * 4 + it) }
                        gs.add(softmax(gv))
                        val fv = FloatArray(2) { f.get(j * 2 + it) }
                        fs.add(softmax(fv)[1])
                    }
                }
            }
        }
        return gs to fs
    }

    /**
     * Page-level routing (`LineRouter.route`): every line takes the page's dominant group unless
     * it is long enough to judge and confidently another; Latin unless another group holds a
     * clear majority of the line width.
     */
    fun route(crops: List<Img>): PageRoute {
        if (crops.isEmpty()) return PageRoute(emptyList(), false, DoubleArray(4))
        val (gp, fp) = probs(crops)
        val widths = crops.map { it.width.toDouble() }
        val wsum = widths.sum()
        val share = DoubleArray(4)
        for ((i, p) in gp.withIndex()) for (k in 0 until 4) share[k] += p[k] * widths[i]
        for (k in 0 until 4) share[k] /= wsum

        var dom = argmax(share)
        if (dom != 0 && share[dom] <= OTHER_SHARE) dom = 0

        val groups = gp.mapIndexed { i, p ->
            val own = argmax(p.map { it.toDouble() }.toDoubleArray())
            val pmax = p.max()
            if (own != dom && pmax > OVERRIDE && widths[i] >= MIN_ASPECT * crops[i].height) own else dom
        }

        var vote = 0.0
        for (i in fp.indices) vote += fp[i] * widths[i]
        val flip = crops.size >= FLIP_MIN_LINES && vote > FLIP_VOTE * wsum
        return PageRoute(groups, flip, share)
    }

    companion object {
        const val H = 32
        const val ROUTER_W = 512
        const val ROUTER_BATCH = 64
        val GROUPS = listOf("latin", "cjk", "rtl", "world")

        private const val OVERRIDE = 0.9f
        private const val MIN_ASPECT = 4.0
        private const val FLIP_MIN_LINES = 3
        private const val FLIP_VOTE = 0.7
        private const val OTHER_SHARE = 0.65

        /** `np.argmax`: the first maximum. */
        fun argmax(v: DoubleArray): Int {
            var best = 0
            for (i in 1 until v.size) if (v[i] > v[best]) best = i
            return best
        }
    }
}
