package ocria.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import ocria.ImageDpi
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.InputStream

/**
 * A page source that the UI can walk: a PDF (all pages, rendered on demand with Android's own
 * PdfRenderer) or a single raster image (decoded, EXIF-corrected and pixel-capped).
 *
 * The type is decided by the file's magic bytes, not by its name, because the document picker
 * happily returns `report` or `scan.tif.jpg`.
 */
class PageSource private constructor(
    val name: String,
    private val renderer: PdfRenderer?,
    private val pfd: ParcelFileDescriptor?,
    private val image: Bitmap?,
    private val imageDpi: Double,
) : AutoCloseable {

    val pageCount: Int get() = renderer?.pageCount ?: 1
    val isPdf: Boolean get() = renderer != null

    /**
     * Render page [index] at 250 dpi, capped so the long side stays under [maxSide] pixels.
     * Returns the bitmap and the source DPI that keeps the page size in points unchanged.
     */
    fun render(index: Int, maxSide: Int): Pair<Bitmap, Double> {
        renderer?.let { r ->
            require(index in 0 until r.pageCount) { "page ${index + 1} does not exist" }
            r.openPage(index).use { page ->
                val wPt = page.width.toDouble()
                val hPt = page.height.toDouble()
                val target = 250.0 / 72.0
                val cap = maxSide / maxOf(wPt, hPt).coerceAtLeast(1.0)
                val scale = minOf(target, cap)
                val w = (wPt * scale).toInt().coerceAtLeast(1)
                val h = (hPt * scale).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                // 72 dpi at scale 1: the page keeps its size in points whatever the clamp did
                return bmp to (72.0 * scale)
            }
        }
        val bmp = image ?: error("no page in this source")
        return bmp to imageDpi
    }

    override fun close() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
    }

    companion object {
        private const val MAX_DECODE_PIXELS = 20_000_000

        fun openAsset(context: Context, asset: String): PageSource {
            val name = asset.substringAfterLast('/')
            val bytes = context.assets.open(asset).use { it.readBytes() }
            return if (isPdf(bytes)) {
                val tmp = File(context.cacheDir, "asset-${name.hashCode()}.pdf")
                tmp.writeBytes(bytes)
                fromPdf(context, tmp, name)
            } else {
                fromImage(bytes, name)
            }
        }

        fun open(context: Context, uri: Uri): PageSource {
            val name = displayName(context, uri) ?: "document"
            val head = context.contentResolver.openInputStream(uri)?.use { readHead(it) }
                ?: error("cannot read this file")
            return if (isPdf(head)) {
                val fd = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: error("cannot open this PDF")
                fromDescriptor(fd, name)
            } else {
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                fromImage(bytes, name)
            }
        }

        private fun fromPdf(context: Context, file: File, name: String): PageSource {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return fromDescriptor(fd, name)
        }

        private fun fromDescriptor(fd: ParcelFileDescriptor, name: String): PageSource {
            try {
                val renderer = PdfRenderer(fd)
                require(renderer.pageCount > 0) { "this PDF has no pages" }
                return PageSource(name, renderer, fd, null, 0.0)
            } catch (t: Throwable) {
                runCatching { fd.close() }
                throw IllegalStateException(
                    "Android could not open this PDF (${t.message ?: "encrypted or malformed"}). " +
                        "Try re-saving it with a PDF viewer.",
                    t,
                )
            }
        }

        private fun fromImage(bytes: ByteArray, name: String): PageSource {
            if (isTiff(bytes)) {
                error("TIFF images are not supported by Android's decoder. Convert it to PNG or JPEG.")
            }
            if (isOffice(bytes)) {
                error("Word, Excel and PowerPoint files are not supported. Export the page to PDF first.")
            }
            if (isSvg(bytes)) {
                error("SVG is a vector format, not a page image. Export it to PDF first.")
            }
            // bounds first: a 12 MP phone photo is 48 MB decoded, so cap what we keep
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) {
                "this file is not a PDF or an image Android can decode"
            }
            var sample = 1
            while ((bounds.outWidth.toLong() * bounds.outHeight) / (sample * sample) > MAX_DECODE_PIXELS) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: error("this image could not be decoded")
            val oriented = applyExif(decoded, bytes)
            // sampling shrinks the pixels, so the DPI shrinks with them and the page keeps its size
            val dpi = ImageDpi.detect(bytes) / sample
            return PageSource(name, null, null, oriented, dpi)
        }

        private fun applyExif(bmp: Bitmap, bytes: ByteArray): Bitmap {
            val orientation = try {
                ExifInterface(java.io.ByteArrayInputStream(bytes))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (t: Throwable) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                else -> return bmp
            }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            return rotated
        }

        /** First 1 KB, without `InputStream.readNBytes` (API 33+). */
        private fun readHead(input: InputStream): ByteArray {
            val buf = ByteArray(1024)
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r <= 0) break
                n += r
            }
            return if (n == buf.size) buf else buf.copyOf(n)
        }

        private fun isPdf(bytes: ByteArray): Boolean =
            bytes.size >= 5 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()

        /** Office documents are ZIP containers; `PK\u0003\u0004`. */
        private fun isOffice(bytes: ByteArray): Boolean =
            bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
                bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

        private fun isSvg(bytes: ByteArray): Boolean {
            val head = String(bytes.copyOf(minOf(bytes.size, 512)), Charsets.UTF_8).trimStart()
            return head.startsWith("<?xml") || head.startsWith("<svg")
        }

        private fun isTiff(bytes: ByteArray): Boolean =
            bytes.size >= 4 && ((bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 0x2A.toByte() && bytes[3] == 0x00.toByte()) ||
                (bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() &&
                    bytes[2] == 0x00.toByte() && bytes[3] == 0x2A.toByte()))

        private fun displayName(context: Context, uri: Uri): String? {
            val cursor = context.contentResolver.query(uri, null, null, null, null) ?: return null
            cursor.use {
                val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                return if (idx >= 0 && it.moveToFirst()) it.getString(idx) else null
            }
        }
    }
}
