package ocria

/**
 * The DPI a raster image declares, which decides the page size LiteParse assigns it
 * (`page_size = pixels * 72 / dpi`). PNG `pHYs` and JPEG `JFIF`/`EXIF` density are read;
 * anything else falls back to LiteParse's default of 150 dpi.
 */
object ImageDpi {

    const val DEFAULT = 150.0

    fun detect(bytes: ByteArray): Double {
        if (bytes.size < 32) return DEFAULT
        return when {
            bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> png(bytes) ?: DEFAULT
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> jpeg(bytes) ?: DEFAULT
            else -> DEFAULT
        }
    }

    private fun u32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    /** PNG: walk the chunks to `pHYs` (pixels per metre, unit 1 = metre). */
    private fun png(b: ByteArray): Double? {
        var off = 8
        while (off + 8 <= b.size) {
            val len = u32(b, off).toInt()
            val type = String(b, off + 4, 4, Charsets.US_ASCII)
            val data = off + 8
            if (type == "pHYs" && data + 9 <= b.size) {
                val ppuX = u32(b, data)
                val unit = b[data + 8].toInt()
                if (unit == 1 && ppuX > 0) return ppuX * 0.0254
            }
            if (type == "IDAT" || type == "IEND") break
            off = data + len + 4
            if (len < 0) break
        }
        return null
    }

    /** JPEG: JFIF APP0 density (units 1 = dpi, 2 = pixels/cm). */
    private fun jpeg(b: ByteArray): Double? {
        var off = 2
        while (off + 4 <= b.size) {
            if (b[off] != 0xFF.toByte()) { off++; continue }
            val marker = b[off + 1].toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || (marker in 0xD0..0xD7)) { off += 2; continue }
            if (marker == 0xDA) return null // start of scan: no metadata before the pixels
            val len = ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
            if (marker == 0xE0 && len >= 14 && off + 16 <= b.size) {
                val id = String(b, off + 4, 4, Charsets.US_ASCII)
                if (id == "JFIF") {
                    val units = b[off + 11].toInt()
                    val xDensity = ((b[off + 12].toInt() and 0xFF) shl 8) or (b[off + 13].toInt() and 0xFF)
                    // units 0 means "aspect ratio only": the density is meaningless there, and
                    // the file is sized by the 150 dpi default like LiteParse does
                    val dpi = when (units) {
                        1 -> xDensity.toDouble()
                        2 -> xDensity * 2.54
                        else -> 0.0
                    }
                    if (dpi in 12.0..2400.0) return dpi
                }
            }
            off += 2 + len
        }
        return null
    }
}
