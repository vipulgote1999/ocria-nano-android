package ocria

/**
 * Image helpers ported from LiteParse's `ocr/ocria/img.rs` (Apache-2.0, © LlamaIndex):
 * area resampling and 4-connected component labelling.
 */
object ImgOps {

    class Component(
        var x0: Int, var y0: Int, var x1: Int, var y1: Int,
        val pixels: ArrayList<Pair<Int, Int>>,
    )

    /** 4-connected components of `mask`, row-major scan order like the Rust version. */
    fun components4(mask: BooleanArray, w: Int, h: Int): List<Component> {
        val seen = BooleanArray(w * h)
        val out = ArrayList<Component>()
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (!mask[start] || seen[start]) continue
            seen[start] = true
            var sp = 0
            stack[sp++] = start
            val comp = Component(Int.MAX_VALUE, Int.MAX_VALUE, 0, 0, ArrayList())
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                if (x < comp.x0) comp.x0 = x
                if (y < comp.y0) comp.y0 = y
                if (x > comp.x1) comp.x1 = x
                if (y > comp.y1) comp.y1 = y
                comp.pixels.add(x to y)
                if (x > 0 && mask[p - 1] && !seen[p - 1]) { seen[p - 1] = true; stack[sp++] = p - 1 }
                if (x + 1 < w && mask[p + 1] && !seen[p + 1]) { seen[p + 1] = true; stack[sp++] = p + 1 }
                if (y > 0 && mask[p - w] && !seen[p - w]) { seen[p - w] = true; stack[sp++] = p - w }
                if (y + 1 < h && mask[p + w] && !seen[p + w]) { seen[p + w] = true; stack[sp++] = p + w }
            }
            out.add(comp)
        }
        return out
    }

    /**
     * Area resampling. Integer downscale factors use exact block means (OpenCV
     * `resizeAreaFast`); everything else bilinearly samples, which is within a couple of
     * levels of the reference for this pipeline.
     */
    fun resizeArea(img: Img, w: Int, h: Int): Img {
        if (w == img.width && h == img.height) return img
        val scaleX = img.width.toDouble() / w
        val scaleY = img.height.toDouble() / h
        if (scaleX >= 1.0 && scaleY >= 1.0) {
            val kx = Math.rint(scaleX).toInt()
            val ky = Math.rint(scaleY).toInt()
            if (kotlin.math.abs(scaleX - kx) < 1e-9 && kotlin.math.abs(scaleY - ky) < 1e-9) {
                val out = IntArray(w * h)
                val area = kx * ky
                for (dy in 0 until h) {
                    for (dx in 0 until w) {
                        var r = 0; var g = 0; var b = 0
                        for (yy in 0 until ky) {
                            val sy = dy * ky + yy
                            val row = sy * img.width
                            for (xx in 0 until kx) {
                                val p = img.rgb[row + dx * kx + xx]
                                r += (p shr 16) and 0xFF
                                g += (p shr 8) and 0xFF
                                b += p and 0xFF
                            }
                        }
                        val rr = if (area == 4) (r + 2) shr 2 else Math.round(r.toDouble() / area).toInt()
                        val gg = if (area == 4) (g + 2) shr 2 else Math.round(g.toDouble() / area).toInt()
                        val bb = if (area == 4) (b + 2) shr 2 else Math.round(b.toDouble() / area).toInt()
                        out[dy * w + dx] = (rr.coerceIn(0, 255) shl 16) or
                            (gg.coerceIn(0, 255) shl 8) or bb.coerceIn(0, 255)
                    }
                }
                return Img(w, h, out)
            }
        }
        return bilinear(img, w, h)
    }

    fun bilinear(img: Img, w: Int, h: Int): Img {
        val out = IntArray(w * h)
        val fx = if (w > 1) (img.width - 1).toDouble() / (w - 1) else 0.0
        val fy = if (h > 1) (img.height - 1).toDouble() / (h - 1) else 0.0
        // precomputed taps keep the inner loop to integer work
        val x0s = IntArray(w); val x1s = IntArray(w); val wxs = FloatArray(w)
        for (x in 0 until w) {
            val sx = x * fx
            val i = sx.toInt().coerceIn(0, img.width - 1)
            x0s[x] = i
            x1s[x] = (i + 1).coerceAtMost(img.width - 1)
            wxs[x] = (sx - i).toFloat()
        }
        val src = img.rgb
        val iw = img.width
        for (y in 0 until h) {
            val sy = y * fy
            val y0 = sy.toInt().coerceIn(0, img.height - 1)
            val y1 = (y0 + 1).coerceAtMost(img.height - 1)
            val wy = (sy - y0).toFloat()
            val row0 = y0 * iw
            val row1 = y1 * iw
            val o = y * w
            for (x in 0 until w) {
                val a = x0s[x]; val b = x1s[x]; val wx = wxs[x]
                val p00 = src[row0 + a]; val p01 = src[row0 + b]
                val p10 = src[row1 + a]; val p11 = src[row1 + b]
                val r = mix((p00 shr 16) and 0xFF, (p01 shr 16) and 0xFF, (p10 shr 16) and 0xFF, (p11 shr 16) and 0xFF, wx, wy)
                val g = mix((p00 shr 8) and 0xFF, (p01 shr 8) and 0xFF, (p10 shr 8) and 0xFF, (p11 shr 8) and 0xFF, wx, wy)
                val bl = mix(p00 and 0xFF, p01 and 0xFF, p10 and 0xFF, p11 and 0xFF, wx, wy)
                out[o + x] = (r shl 16) or (g shl 8) or bl
            }
        }
        return Img(w, h, out)
    }

    private fun mix(a: Int, b: Int, c: Int, d: Int, wx: Float, wy: Float): Int {
        val top = a + (b - a) * wx
        val bot = c + (d - c) * wx
        return (top + (bot - top) * wy + 0.5f).toInt()
    }
}
