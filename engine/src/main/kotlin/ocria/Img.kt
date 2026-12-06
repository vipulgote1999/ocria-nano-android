package ocria

/**
 * Portable RGB image, one `0xRRGGBB` int per pixel, row-major.
 *
 * Kept free of Android types so the exact same engine sources compile for the
 * headless JVM harness and for the APK (the app converts a Bitmap into this).
 */
class Img(val width: Int, val height: Int, val rgb: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty image" }
        require(rgb.size == width * height) { "rgb.size=${rgb.size} != ${width * height}" }
    }

    fun r(x: Int, y: Int): Int = (rgb[y * width + x] shr 16) and 0xFF
    fun g(x: Int, y: Int): Int = (rgb[y * width + x] shr 8) and 0xFF
    fun b(x: Int, y: Int): Int = rgb[y * width + x] and 0xFF

    /** Integer box-blur free rescale; good enough for fixture parity work. */
    fun scaledTo(newW: Int, newH: Int): Img {
        if (newW == width && newH == height) return this
        val out = IntArray(newW * newH)
        for (y in 0 until newH) {
            val sy = ((y + 0.5) * height / newH).toInt().coerceIn(0, height - 1)
            for (x in 0 until newW) {
                val sx = ((x + 0.5) * width / newW).toInt().coerceIn(0, width - 1)
                out[y * newW + x] = rgb[sy * width + sx]
            }
        }
        return Img(newW, newH, out)
    }

    fun copy(): Img = Img(width, height, rgb.copyOf())

    companion object {
        fun ofGray(width: Int, height: Int, gray: IntArray): Img {
            val rgb = IntArray(gray.size) { i -> val g = gray[i].coerceIn(0, 255); (g shl 16) or (g shl 8) or g }
            return Img(width, height, rgb)
        }
    }
}
