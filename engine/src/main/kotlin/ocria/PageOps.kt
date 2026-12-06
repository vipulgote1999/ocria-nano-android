package ocria

/**
 * Page-level image steps ported from LiteParse's `ocr/ocria/{page,img}.rs`
 * (Apache-2.0, © LlamaIndex): perspective line crops and 90° rotations.
 */
object PageOps {

    /** Grayscale with the reference weights (`to_gray`, 14-bit fixed point). */
    fun toGray(img: Img): Img {
        val out = IntArray(img.rgb.size)
        for (i in img.rgb.indices) {
            val p = img.rgb[i]
            val v = (((p shr 16) and 0xFF) * 4899 + ((p shr 8) and 0xFF) * 9617 + (p and 0xFF) * 1868 + (1 shl 13)) shr 14
            val g = v.coerceIn(0, 255)
            out[i] = (g shl 16) or (g shl 8) or g
        }
        return Img(img.width, img.height, out)
    }

    fun grayAt(img: Img, x: Int, y: Int): Int = (img.rgb[y * img.width + x] shr 16) and 0xFF

    /** `rot90`: k=1 clockwise, k=2 half turn. */
    fun rot90(img: Img, k: Int): Img {
        return when (((k % 4) + 4) % 4) {
            0 -> img
            1 -> {
                val out = IntArray(img.width * img.height)
                // out is h x w turned: out(x=i*width+j) samples (w-1-i, j)
                for (i in 0 until img.width) {
                    for (j in 0 until img.height) {
                        out[i * img.height + j] = img.rgb[j * img.width + (img.width - 1 - i)]
                    }
                }
                Img(img.height, img.width, out)
            }
            2 -> {
                val out = IntArray(img.width * img.height)
                for (y in 0 until img.height) {
                    for (x in 0 until img.width) {
                        out[y * img.width + x] = img.rgb[(img.height - 1 - y) * img.width + (img.width - 1 - x)]
                    }
                }
                Img(img.width, img.height, out)
            }
            else -> rot90(rot90(img, 1), 2)
        }
    }

    /** Homography mapping the four `src` corners onto `dst`, via 8x8 elimination. */
    fun perspectiveTransform(src: List<Geom.P>, dst: List<Geom.P>): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = src[i].x; val y = src[i].y
            val u = dst[i].x; val v = dst[i].y
            a[i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -x * u, -y * u, u)
            a[i + 4] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -x * v, -y * v, v)
        }
        for (col in 0 until 8) {
            var piv = col
            for (p in col until 8) if (kotlin.math.abs(a[p][col]) > kotlin.math.abs(a[piv][col])) piv = p
            val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
            val d = a[col][col]
            if (kotlin.math.abs(d) < 1e-300) continue
            for (r in 0 until 8) {
                if (r == col) continue
                val f = a[r][col] / d
                if (f != 0.0) for (k in col until 9) a[r][k] -= f * a[col][k]
            }
        }
        val m = DoubleArray(9)
        for (i in 0 until 8) m[i] = if (a[i][i] != 0.0) a[i][8] / a[i][i] else 0.0
        m[8] = 1.0
        return m
    }

    private fun invert3(m: DoubleArray): DoubleArray {
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])
        if (det == 0.0) return DoubleArray(9)
        val i = 1.0 / det
        return doubleArrayOf(
            (m[4] * m[8] - m[5] * m[7]) * i,
            (m[2] * m[7] - m[1] * m[8]) * i,
            (m[1] * m[5] - m[2] * m[4]) * i,
            (m[5] * m[6] - m[3] * m[8]) * i,
            (m[0] * m[8] - m[2] * m[6]) * i,
            (m[2] * m[3] - m[0] * m[5]) * i,
            (m[3] * m[7] - m[4] * m[6]) * i,
            (m[1] * m[6] - m[0] * m[7]) * i,
            (m[0] * m[4] - m[1] * m[3]) * i,
        )
    }

    /**
     * Perspective warp with bilinear sampling. LiteParse samples cubic; on 32 px line crops the
     * difference is a fraction of a grey level and the CTC decoder is insensitive to it.
     */
    fun warpBilinear(img: Img, m: DoubleArray, w: Int, h: Int): Img {
        val mi = invert3(m)
        val out = IntArray(w * h)
        for (v in 0 until h) {
            for (u in 0 until w) {
                val den = mi[6] * u + mi[7] * v + mi[8]
                val sx: Double
                val sy: Double
                if (kotlin.math.abs(den) < 1e-12) {
                    sx = 0.0; sy = 0.0
                } else {
                    sx = (mi[0] * u + mi[1] * v + mi[2]) / den
                    sy = (mi[3] * u + mi[4] * v + mi[5]) / den
                }
                if (sx < -1 || sy < -1 || sx > img.width || sy > img.height) {
                    out[v * w + u] = 0xFFFFFF
                    continue
                }
                val x0 = kotlin.math.floor(sx).toInt().coerceIn(0, img.width - 1)
                val y0 = kotlin.math.floor(sy).toInt().coerceIn(0, img.height - 1)
                val x1 = (x0 + 1).coerceAtMost(img.width - 1)
                val y1 = (y0 + 1).coerceAtMost(img.height - 1)
                val wx = (sx - x0).coerceIn(0.0, 1.0)
                val wy = (sy - y0).coerceIn(0.0, 1.0)
                val p00 = img.rgb[y0 * img.width + x0]
                val p01 = img.rgb[y0 * img.width + x1]
                val p10 = img.rgb[y1 * img.width + x0]
                val p11 = img.rgb[y1 * img.width + x1]
                var rgb = 0
                for (shift in intArrayOf(16, 8, 0)) {
                    val a = (p00 shr shift) and 0xFF
                    val b = (p01 shr shift) and 0xFF
                    val c = (p10 shr shift) and 0xFF
                    val d = (p11 shr shift) and 0xFF
                    val top = a + (b - a) * wx
                    val bot = c + (d - c) * wx
                    val val8 = Math.round(top + (bot - top) * wy).toInt().coerceIn(0, 255)
                    rgb = rgb or (val8 shl shift)
                }
                out[v * w + u] = rgb
            }
        }
        return Img(w, h, out)
    }

    /** Perspective-crop a (possibly rotated) quad, turning portrait crops horizontal. */
    fun crop(img: Img, q: Quad): Img {
        val w = maxOf(
            kotlin.math.hypot(q[0].x - q[1].x, q[0].y - q[1].y),
            kotlin.math.hypot(q[2].x - q[3].x, q[2].y - q[3].y),
        ).toInt().coerceAtLeast(2)
        val h = maxOf(
            kotlin.math.hypot(q[0].x - q[3].x, q[0].y - q[3].y),
            kotlin.math.hypot(q[1].x - q[2].x, q[1].y - q[2].y),
        ).toInt().coerceAtLeast(2)
        val dst = listOf(Geom.P(0.0, 0.0), Geom.P(w.toDouble(), 0.0), Geom.P(w.toDouble(), h.toDouble()), Geom.P(0.0, h.toDouble()))
        val m = perspectiveTransform(q, dst)
        val c = warpBilinear(img, m, w, h)
        return if (h.toDouble() / w >= 1.5) rot90(c, 1) else c
    }
}
