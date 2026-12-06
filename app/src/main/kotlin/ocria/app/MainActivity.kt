package ocria.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import ocria.Doc
import ocria.ImageDpi
import ocria.Img
import ocria.Models
import ocria.OcriaEngine
import ocria.OrtRuntime
import ocria.Timings

/**
 * The bench: pick a page, watch the stages run, read the result with the boxes on it.
 * All parsing happens on this device; the app declares no permissions at all.
 */
class MainActivity : Activity() {

    private lateinit var palette: Design.Palette

    private lateinit var statusChip: Chip
    private lateinit var overlay: OverlayView
    private lateinit var emptyLayer: View
    private lateinit var loadingLayer: View
    private lateinit var stageLabel: TextView
    private lateinit var pageSizeChip: Chip
    private lateinit var boxesChip: Chip
    private lateinit var pageCard: FrameLayout

    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView

    private lateinit var resultSection: LinearLayout
    private lateinit var segmented: Segmented
    private lateinit var resultText: TextView
    private lateinit var instrument: LinearLayout
    private lateinit var copyChip: TextView

    private var runtime: OrtRuntime? = null
    private var models: Models? = null
    private var doc: Doc? = null
    private var pageBitmap: Bitmap? = null
    private var tab = 0
    private var busy = false

    private sealed class Input {
        data class Asset(val path: String) : Input()
        data class Doc(val uri: Uri) : Input()
    }

    private var lastInput: Input? = null
    private var source: PageSource? = null
    private var pageIndex = 0
    private val docs = HashMap<Int, Doc>()
    private lateinit var pageNav: LinearLayout
    private lateinit var pageLabel: TextView
    private lateinit var prevChip: TextView
    private lateinit var nextChip: TextView

    private val threads = 2
    private val maxRenderSide = 3200
    private val pickRequest = 42

    // ------------------------------------------------------------------ build

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Design.palette(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.paper)
        }

        root.addView(buildAppBar())
        root.addView(Rule(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this, 1)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 16),
                       Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 32))
        }
        content.addView(buildPageCard())
        content.addView(buildPageNav())
        content.addView(buildActions())
        content.addView(buildErrorCard())
        content.addView(buildResultSection())
        content.addView(buildFootnote())

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }

        renderState(State.Idle)
        RunReport.launch(this)
        handleIntentExtras(intent)
    }

    private fun buildAppBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 12),
                       Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 12))
            setBackgroundColor(palette.paper)
        }
        bar.addView(PageGlyph(this, sizeDp = 26), LinearLayout.LayoutParams(Design.dp(this, 26), Design.dp(this, 26)))

        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Design.dp(this@MainActivity, 12), 0, 0, 0)
        }
        titles.addView(TextView(this).apply {
            text = "OCRia nano"
            style(17f, palette.ink, Design.medium, -0.01f)
        })
        titles.addView(TextView(this).apply {
            text = "8.1M params · runs on this phone"
            style(11f, palette.muted)
        })
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        statusChip = Chip(this, "Idle")
        bar.addView(statusChip)
        return bar
    }

    private fun buildPageCard(): View {
        pageCard = FrameLayout(this).apply {
            background = Design.fill(palette.surface, Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 1), palette.hairline)
            elevation = Design.dp(this@MainActivity, 1).toFloat()
            clipToOutline = true
        }
        overlay = OverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this@MainActivity, 344))
            onDoubleTap = { syncBoxesChip() }
        }
        pageCard.addView(overlay)

        emptyLayer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this@MainActivity, 344))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(PageGlyph(this@MainActivity))
                addView(TextView(this@MainActivity).apply {
                    text = "No page yet"
                    style(15f, palette.ink, Design.medium)
                    gravity = Gravity.CENTER
                    setPadding(0, Design.dp(this@MainActivity, 12), 0, 0)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Pick a PDF or a photo of a page. Nothing leaves the device."
                    style(13f, palette.muted)
                    gravity = Gravity.CENTER
                    setPadding(Design.dp(this@MainActivity, 32), Design.dp(this@MainActivity, 4),
                               Design.dp(this@MainActivity, 32), 0)
                })
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        pageCard.addView(emptyLayer)

        loadingLayer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this@MainActivity, 344))
            setBackgroundColor(Design.tintOver(palette.surface, 0.94f))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                    layoutParams = LinearLayout.LayoutParams(Design.dp(this@MainActivity, 156), Design.dp(this@MainActivity, 3))
                })
                stageLabel = TextView(this@MainActivity).apply {
                    text = "loading models"
                    style(12f, palette.muted, Design.medium, 0.01f)
                    gravity = Gravity.CENTER
                    setPadding(0, Design.dp(this@MainActivity, 12), 0, 0)
                }
                addView(stageLabel)
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        pageCard.addView(loadingLayer)

        pageSizeChip = Chip(this, "no page")
        pageCard.addView(pageSizeChip, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = Design.dp(this@MainActivity, 10); leftMargin = Design.dp(this@MainActivity, 10)
        })

        boxesChip = Chip(this, "Boxes", onTap = {
            overlay.showBoxes = !overlay.showBoxes
            syncBoxesChip()
        }).apply { active = true; visibility = View.GONE }
        pageCard.addView(boxesChip, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = Design.dp(this@MainActivity, 10); rightMargin = Design.dp(this@MainActivity, 10)
        })
        return pageCard
    }

    private fun buildActions(): View {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Design.dp(this@MainActivity, 16), 0, 0)
        }

        val primary = TextView(this).apply {
            text = "Choose a page"
            gravity = Gravity.CENTER
            style(15f, palette.surface, Design.medium)
            background = Design.ripple(this@MainActivity, palette.ink, Design.dp(this@MainActivity, 10),
                Design.tintOver(palette.surface, 0.16f))
            isClickable = true
            isFocusable = true
            setOnClickListener { pickFile() }
        }
        block.addView(primary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Design.dp(this, 48)))

        val samples = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Design.dp(this@MainActivity, 10), 0, 0)
        }
        samples.addView(Chip(this, "Receipt") { runSample("receipt") }.apply { layoutParams = rowParams() })
        samples.addView(Chip(this, "Table") { runSample("table") }.apply { layoutParams = rowParams() })
        samples.addView(Chip(this, "PDF") { runSample("pdf") }.apply { layoutParams = rowParams() })
        samples.addView(TextView(this).apply {
            text = "bundled samples"
            style(11f, palette.muted)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Design.dp(this@MainActivity, 8), 0, 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        block.addView(samples)
        return block
    }

    private fun rowParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { marginEnd = Design.dp(this@MainActivity, 8) }

    private fun buildErrorCard(): View {
        errorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Design.fill(palette.dangerSurface, Design.dp(this@MainActivity, 10))
            setPadding(Design.dp(this@MainActivity, 14), Design.dp(this@MainActivity, 12),
                       Design.dp(this@MainActivity, 14), Design.dp(this@MainActivity, 12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Design.dp(this@MainActivity, 16) }
        }
        errorText = TextView(this).apply {
            style(13f, palette.danger)
            setLineSpacing(Design.spToPx(this@MainActivity, 3f), 1f)
        }
        errorCard.addView(errorText)
        errorCard.addView(TextView(this).apply {
            text = "Try again"
            style(13f, palette.danger, Design.medium)
            setPadding(0, Design.dp(this@MainActivity, 8), 0, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { lastInput?.let { open(it) } }
        })
        return errorCard
    }

    private fun buildResultSection(): View {
        resultSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Design.dp(this@MainActivity, 20) }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        segmented = Segmented(this, listOf("Markdown", "Text", "JSON")) { index ->
            tab = index
            renderResult()
        }
        header.addView(segmented, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        copyChip = Chip(this, "Copy") { copyCurrent() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = Design.dp(this@MainActivity, 8) }
        }
        header.addView(copyChip)
        resultSection.addView(header)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Design.fill(palette.surface, Design.dp(this@MainActivity, 12), Design.dp(this@MainActivity, 1), palette.hairline)
            setPadding(Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 14),
                       Design.dp(this@MainActivity, 16), Design.dp(this@MainActivity, 16))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Design.dp(this@MainActivity, 12) }
        }
        resultText = TextView(this).apply {
            style(15f, palette.ink)
            setLineSpacing(Design.spToPx(this@MainActivity, 6f), 1f)
            setTextIsSelectable(true)
        }
        card.addView(resultText)
        resultSection.addView(card)

        instrument = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Design.dp(this@MainActivity, 12) }
        }
        val strip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(instrument)
        }
        resultSection.addView(strip)
        return resultSection
    }

    private fun buildFootnote(): View = TextView(this).apply {
        text = "Detector · script router · four recognisers · LayoutNet — all on device, no network permission."
        style(11f, palette.muted)
        setLineSpacing(Design.spToPx(this@MainActivity, 3f), 1f)
        setPadding(0, Design.dp(this@MainActivity, 24), 0, 0)
    }

    // ----------------------------------------------------------------- states

    private enum class State { Idle, Working, Ready, EmptyResult, Failed }

    private fun renderState(state: State) {
        val showResult = state == State.Ready || state == State.EmptyResult
        fade(emptyLayer, state == State.Idle)
        fade(loadingLayer, state == State.Working)
        fade(resultSection, showResult)
        fade(errorCard, state == State.Failed)
        fade(boxesChip, doc != null)
        statusChip.text = when (state) {
            State.Idle -> "Idle"
            State.Working -> "Working"
            State.Ready -> "Done"
            State.EmptyResult -> "No text"
            State.Failed -> "Failed"
        }
    }

    private fun fade(view: View, visible: Boolean) {
        view.animate().cancel()
        if (visible) {
            if (view.visibility == View.VISIBLE) return
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(160).start()
        } else {
            if (view.visibility != View.VISIBLE) return
            view.animate().alpha(0f).setDuration(120).withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
            }.start()
        }
    }

    private fun syncBoxesChip() {
        boxesChip.active = overlay.showBoxes
    }

    // ------------------------------------------------------------- pipeline

    /** Open a new document/photo, replacing whatever was on screen. */
    private fun open(input: Input) {
        if (busy) return
        closeSource()
        lastInput = input
        errorCard.visibility = View.GONE
        renderState(State.Working)
        stageLabel.text = "opening the file"
        Thread {
            try {
                val src = when (input) {
                    is Input.Asset -> PageSource.openAsset(this, input.path)
                    is Input.Doc -> PageSource.open(this, input.uri)
                }
                runOnUiThread {
                    source = src
                    pageIndex = 0
                    docs.clear()
                    pageNav.visibility = if (src.pageCount > 1) View.VISIBLE else View.GONE
                    syncPageNav()
                    loadPage(0)
                }
            } catch (t: Throwable) {
                android.util.Log.e("OCRiaNano", "open failed", t)
                runOnUiThread { showError(t) }
            }
        }.start()
    }

    /** Render page [index] on a worker, parse it, and show it. Parsed pages are reused. */
    private fun loadPage(index: Int) {
        val src = source ?: return
        if (index !in 0 until src.pageCount || busy) return

        docs[index]?.let { cached ->
            busy = true
            renderState(State.Working)
            stageLabel.text = "rendering page ${index + 1}"
            Thread {
                try {
                    val (bmp, _) = src.render(index, maxRenderSide)
                    runOnUiThread {
                        pageIndex = index
                        showResult(cached, bmp)
                        busy = false
                    }
                } catch (t: Throwable) {
                    runOnUiThread { showError(t); busy = false }
                }
            }.start()
            return
        }

        busy = true
        renderState(State.Working)
        stageLabel.text = "rendering page ${index + 1} of ${src.pageCount}"
        Thread {
            try {
                val (bmp, dpi) = src.render(index, maxRenderSide)
                val rt = runtime ?: OrtRuntime(threads).also { runtime = it }
                val m = models ?: Models(AssetModelSource(this), rt).also { models = it }
                val engine = OcriaEngine(
                    m, rt,
                    OcriaEngine.Config(sourceDpi = dpi, maxRenderSide = maxRenderSide),
                )
                val timings = Timings()
                val name = if (src.pageCount > 1) "${src.name} · page ${index + 1}" else src.name
                val result = engine.parse(bmpToImg(bmp), name, timings) { stage ->
                    runOnUiThread { stageLabel.text = stage }
                }
                docs[index] = result
                android.util.Log.i(
                    "OCRiaNano",
                    "parsed $name lines=${result.lines.size} blocks=${result.blocks.size} " +
                        "tables=${result.tables.size} threads=$threads timings=${result.timings}",
                )
                runOnUiThread {
                    pageIndex = index
                    showResult(result, bmp)
                    busy = false
                }
            } catch (t: Throwable) {
                android.util.Log.e("OCRiaNano", "page failed", t)
                runOnUiThread { showError(t); busy = false }
            }
        }.start()
    }

    private fun closeSource() {
        runCatching { source?.close() }
        source = null
        docs.clear()
        pageBitmap?.recycle()
        pageBitmap = null
        overlay.clear()
    }

    private fun syncPageNav() {
        val count = source?.pageCount ?: 1
        pageLabel.text = if (count > 1) "page ${pageIndex + 1} of $count" else ""
        prevChip.isEnabled = pageIndex > 0 && !busy
        nextChip.isEnabled = pageIndex < count - 1 && !busy
        prevChip.alpha = if (prevChip.isEnabled) 1f else 0.4f
        nextChip.alpha = if (nextChip.isEnabled) 1f else 0.4f
    }

    private fun buildPageNav(): View {
        prevChip = Chip(this, "‹ previous") { loadPage(pageIndex - 1) }
        nextChip = Chip(this, "next ›") { loadPage(pageIndex + 1) }
        pageLabel = TextView(this).apply {
            text = ""
            style(12f, palette.muted, Design.medium)
            gravity = Gravity.CENTER
        }
        pageNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, Design.dp(this@MainActivity, 10), 0, 0)
            addView(prevChip)
            addView(pageLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(nextChip)
        }
        return pageNav
    }

    private fun bmpToImg(bmp: Bitmap): Img {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return Img(w, h, px)
    }

    // ------------------------------------------------------------------ result

    private fun showResult(d: Doc, bmp: Bitmap) {
        if (pageBitmap != null && pageBitmap !== bmp) runCatching { pageBitmap?.recycle() }
        pageBitmap = bmp
        overlay.setPage(bmp, d.pageWidth, d.pageHeight, d.lines)
        pageSizeChip.text = "${d.pageWidth.toInt()} × ${d.pageHeight.toInt()} pt"
        syncBoxesChip()
        renderInstrument(d)
        renderState(if (d.lines.isEmpty()) State.EmptyResult else State.Ready)
        renderResult()
        syncPageNav()
        RunReport.write(this, d, threads)
    }

    private fun showError(t: Throwable) {
        RunReport.failure(this, t.message ?: t.javaClass.simpleName)
        errorText.text = buildString {
            append("Could not read this page. ")
            append(t.message ?: t.javaClass.simpleName)
        }
        renderState(State.Failed)
    }

    private fun renderInstrument(d: Doc) {
        instrument.removeAllViews()
        val t = d.timings
        val total = listOf("det", "crop", "router", "recognize", "project", "layoutnet").sumOf { t[it] ?: 0.0 }
        fun chip(label: String, mono: Boolean = true) {
            instrument.addView(Chip(this, label).apply {
                background = Design.fill(palette.codeSurface, Design.dp(this@MainActivity, 999))
                setTextColor(palette.ink)
                if (mono) typeface = Design.mono
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = Design.dp(this@MainActivity, 6) })
        }
        chip("${"%.2f".format(total / 1000.0)} s")
        t["det"]?.let { chip("det ${"%.2f".format(it / 1000.0)}") }
        t["recognize"]?.let { chip("ocr ${"%.2f".format(it / 1000.0)}") }
        t["layoutnet"]?.let { chip("layout ${"%.2f".format(it / 1000.0)}") }
        chip("${d.lines.size} lines")
        if (d.tables.isNotEmpty()) chip("${d.tables.size} table")
        if (d.blocks.isNotEmpty()) chip("${d.blocks.size} blocks")
        if (d.flip) chip("turned upright", mono = false)
    }

    private fun renderResult() {
        val d = doc ?: return
        if (d.lines.isEmpty()) {
            resultText.text = "No text found on this page.\n\nTry a sharper photo, or a page with more contrast between ink and paper."
            resultText.typeface = Design.sans
            resultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            return
        }
        when (tab) {
            0 -> {
                resultText.text = ResultFormatter.format(this, d.markdown, palette)
                resultText.typeface = Design.sans
                resultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            1 -> {
                resultText.text = d.lines.joinToString("\n") { it.text }
                resultText.typeface = Design.sans
                resultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            else -> {
                resultText.text = d.toJson()
                resultText.typeface = Design.mono
                resultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }
        }
    }

    private fun copyCurrent() {
        val d = doc ?: return
        val text = when (tab) {
            0 -> d.markdown
            1 -> d.lines.joinToString("\n") { it.text }
            else -> d.toJson()
        }
        if (text.isBlank()) return
        val clip = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText("OCRia output", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    // ----------------------------------------------------------------- inputs

    private fun pickFile() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            },
            pickRequest,
        )
    }

    @Deprecated("Platform result API keeps the APK free of AndroidX.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickRequest && resultCode == RESULT_OK) {
            data?.data?.let { open(Input.Doc(it)) }
        }
    }

    private fun runSample(kind: String) {
        val path = when (kind) {
            "table" -> "samples/scanned-table.jpg"
            "pdf" -> "samples/sample.pdf"
            else -> "samples/receipt-scan.png"
        }
        open(Input.Asset(path))
    }

    /** Automation hook: `am start --es sample receipt|table|pdf` runs a sample on launch. */
    private fun handleIntentExtras(intent: Intent?) {
        val sample = intent?.getStringExtra("sample") ?: return
        if (intent.hasExtra("boxes")) {
            overlay.showBoxes = intent.getBooleanExtra("boxes", true)
            syncBoxesChip()
        }
        runSample(sample)
    }

    override fun onDestroy() {
        super.onDestroy()
        closeSource()
        runCatching { models?.close() }
        runCatching { runtime?.close() }
    }
}
