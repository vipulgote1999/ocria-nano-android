package ocria.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import ocria.Doc
import ocria.Img
import ocria.Models
import ocria.OcriaEngine
import ocria.OrtRuntime
import ocria.Timings

/**
 * Single-screen on-device tester: pick a PDF or an image (or a bundled sample), run the
 * OCRia-nano-1 pipeline with no network, and inspect the Markdown, the boxes and the timings.
 */
class MainActivity : Activity() {

    private lateinit var overlay: OverlayView
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var markdownTab: Button
    private lateinit var textTab: Button
    private lateinit var jsonTab: Button

    private var runtime: OrtRuntime? = null
    private var models: Models? = null
    private var doc: Doc? = null
    private var pageBitmap: Bitmap? = null
    private var tab = 0

    private val pickRequest = 42
    private val threads = 2

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 245, 245))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 16, 16, 8)
        }
        bar.addView(button("Open PDF/Image") { pickFile() })
        bar.addView(button("Receipt") { runSample("samples/receipt-scan.png") })
        bar.addView(button("Table") { runSample("samples/scanned-table.jpg") })
        bar.addView(button("PDF") { runSample("samples/sample.pdf") })
        root.addView(bar, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        status = TextView(this).apply {
            text = "Idle. Models load on first run."
            textSize = 12f
            setPadding(16, 0, 16, 8)
        }
        root.addView(status)

        overlay = OverlayView(this)
        root.addView(
            overlay,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.55f),
        )

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        markdownTab = button("Markdown") { tab = 0; render() }
        textTab = button("Text") { tab = 1; render() }
        jsonTab = button("JSON") { tab = 2; render() }
        tabs.addView(markdownTab)
        tabs.addView(textTab)
        tabs.addView(jsonTab)
        root.addView(tabs)

        output = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(24, 16, 24, 32)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this)
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.45f))

        setContentView(root)
    }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = 8 }
        }

    // ------------------------------------------------------------------ inputs

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, pickRequest)
    }

    @Deprecated("Activity result API needs AndroidX; keep the platform callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickRequest && resultCode == RESULT_OK) {
            data?.data?.let { uri ->
                runCatching { load(uri) }.onFailure { fail(it) }
            }
        }
    }

    private fun runSample(asset: String) {
        Thread {
            try {
                val bytes = assets.open(asset).readBytes()
                val name = asset.substringAfterLast('/')
                if (name.endsWith(".pdf", true)) runPdf(bytes, name) else runImage(bytes, name)
            } catch (t: Throwable) {
                fail(t)
            }
        }.start()
    }

    private fun load(uri: Uri) {
        val name = queryName(uri) ?: "document"
        Thread {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("cannot read $uri")
                if (name.endsWith(".pdf", true)) runPdf(bytes, name) else runImage(bytes, name)
            } catch (t: Throwable) {
                fail(t)
            }
        }.start()
    }

    private fun queryName(uri: Uri): String? {
        val cursor = contentResolver.query(uri, null, null, null, null) ?: return null
        cursor.use {
            val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            return if (idx >= 0 && it.moveToFirst()) it.getString(idx) else null
        }
    }

    // ------------------------------------------------------------- page to Img

    /** Born-digital or scanned PDF: Android's own PdfRenderer at 250 DPI, no native library. */
    private fun pdfPageToImg(bytes: ByteArray, dpi: Double = 250.0, pageIndex: Int = 0): Img {
        val tmp = java.io.File(cacheDir, "page.pdf").apply { writeBytes(bytes) }
        val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(
            tmp, ParcelFileDescriptor.MODE_READ_ONLY,
        )
        PdfRenderer(pfd).use { renderer ->
            require(renderer.pageCount > pageIndex) { "page $pageIndex missing" }
            renderer.openPage(pageIndex).use { page ->
                val scale = dpi / 72.0
                val w = (page.width * scale).toInt().coerceAtLeast(1)
                val h = (page.height * scale).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                pageBitmap = bmp
                return bmpToImg(bmp)
            }
        }
    }

    private fun bmpToImg(bmp: Bitmap): Img {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return Img(w, h, px)
    }

    private fun runImage(bytes: ByteArray, name: String) {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("unreadable image $name")
        pageBitmap = bmp
        val dpi = dpiOf(name)
        runPipeline(bmpToImg(bmp), name, dpi)
    }

    private fun runPdf(bytes: ByteArray, name: String) {
        runPipeline(pdfPageToImg(bytes), name, 250.0)
    }

    /** Images are treated as 150 DPI unless the fixture name says otherwise (LiteParse's default). */
    private fun dpiOf(name: String): Double = if (name.contains("receipt")) 72.0 else 150.0

    // ---------------------------------------------------------------- pipeline

    private fun runPipeline(img: Img, name: String, sourceDpi: Double) {
        ui { status.text = "Loading models…" }
        try {
            val rt = runtime ?: OrtRuntime(threads).also { runtime = it }
            val m = models ?: Models(AssetModelSource(this), rt).also { models = it }
            val engine = OcriaEngine(m, rt, OcriaEngine.Config(sourceDpi = sourceDpi))
            ui { status.text = "Parsing $name at $threads threads…" }
            val timings = Timings()
            val result = engine.parse(img, name, timings)
            doc = result
            android.util.Log.i(
                "OCRiaNano",
                "parsed ${result.name} lines=${result.lines.size} blocks=${result.blocks.size} " +
                    "tables=${result.tables.size} threads=$threads timings=${result.timings}",
            )
            ui {
                overlay.setPage(pageBitmap!!, result.pageWidth, result.pageHeight, result.lines)
                status.text = summary(result)
                render()
            }
        } catch (t: Throwable) {
            fail(t)
        }
    }

    private fun summary(d: Doc): String {
        val t = d.timings
        val total = listOf("det", "crop", "router", "recognize", "project").sumOf { t[it] ?: 0.0 }
        return "${d.lines.size} lines · ${d.blocks.size} blocks · ${"%.2f".format(total)} ms " +
            "(det ${t["det"]?.toInt()} · ocr ${t["recognize"]?.toInt()} ms) · $threads threads"
    }

    private fun render() {
        val d = doc ?: return
        output.text = when (tab) {
            0 -> d.markdown.ifBlank { "(no markdown)" }
            1 -> d.lines.joinToString("\n") { it.text }
            else -> d.toJson()
        }
    }

    private fun fail(t: Throwable) {
        android.util.Log.e("OCRiaNano", "failed: ${t.message}", t)
        ui {
            status.text = "Failed: ${t.message}"
            output.text = t.stackTraceToString()
        }
        Toast.makeText(this, t.message ?: "failed", Toast.LENGTH_LONG).show()
    }

    private fun ui(block: () -> Unit) = runOnUiThread(block)

    override fun onDestroy() {
        super.onDestroy()
        runCatching { models?.close() }
        runCatching { runtime?.close() }
    }
}
