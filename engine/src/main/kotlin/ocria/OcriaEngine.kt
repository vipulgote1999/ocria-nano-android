package ocria

/**
 * The OCRia-nano-1 pipeline: detector → script router → recognisers → LayoutNet.
 *
 * Milestones 4-5 cover detection, perspective line crops and page-level script routing;
 * recognition lands in milestone 6, projection in 7 and LayoutNet in 9.
 */
class OcriaEngine(
    private val models: Models,
    private val rt: OrtRuntime,
    private val config: Config = Config(),
) : AutoCloseable {

    private val detector = Detector(models.det, rt.env, models.detThreshold, models.detMerge)
    private val router = Router(models.router, rt.env)

    private companion object {
        /** A reading this confident is a real reading, not another script's junk. */
        const val KEEP_CONF = 0.75
    }

    data class Config(
        /** DPI Android reports for the input bitmap; 150 is LiteParse's default for images. */
        val sourceDpi: Double = 150.0,
        /** Pages are rendered at 250 DPI for OCR, matching LiteParse's ocria-nano default. */
        val targetDpi: Double = 250.0,
        /**
         * Longest side of the OCR render. A 12 MP phone photo at 72 dpi would otherwise be
         * enlarged to ~14k px (a 780 MB int array); the detector only ever sees 1600 px and the
         * adaptive pass at most 3200, so capping here costs no accuracy and prevents the OOM.
         */
        val maxRenderSide: Int = 3200,
    )

    /** The rendered page and the DPI it actually ended up at (the cap can lower it). */
    data class Rendered(val img: Img, val dpi: Double)

    /** A page's detector output, line crops and routing. */
    data class Detected(
        val rendered: Img,
        val quads: List<Quad>,
        val boxes: List<BBox>,
        val crops: List<Img>,
        val route: Router.PageRoute,
    )

    /** Render the page at the OCR DPI, capped at [Config.maxRenderSide] on the long side. */
    fun renderPage(img: Img): Rendered {
        val byDpi = config.targetDpi / config.sourceDpi
        val cap = config.maxRenderSide.toDouble() / maxOf(img.width, img.height)
        val f = minOf(byDpi, cap)
        val out = if (kotlin.math.abs(f - 1.0) < 1e-3) img
        else ImgOps.bilinear(img, Math.round(img.width * f).toInt(), Math.round(img.height * f).toInt())
        return Rendered(out, config.sourceDpi * f)
    }

    fun render(img: Img): Img = renderPage(img).img

    /** Line boxes in page points (72/inch), the space the golden fixtures use. */
    fun detectLines(img: Img, timings: Timings): List<BBox> = detectPage(img, timings).boxes

    /** Detect, crop each line and route the page's script. */
    fun detectPage(img: Img, timings: Timings): Detected {
        val renderedPage = timings.stage("render") { renderPage(img) }
        val rendered = renderedPage.img
        val toPage = 72.0 / renderedPage.dpi
        val quads = timings.stage("det") { detector.detect(rendered, timings) }
        val boxes = quads.map { q ->
            val b = Geom.aabb(q)
            BBox(b.x * toPage, b.y * toPage, b.w * toPage, b.h * toPage)
        }
        val crops = timings.stage("crop") { quads.map { PageOps.crop(rendered, it) } }
        val route = timings.stage("router") { router.route(crops) }
        return Detected(rendered, quads, boxes, crops, route)
    }

    /**
     * Parse one page. `onStage` receives short stage labels ("detecting lines", "reading text",
     * "building tables") so a UI can say what the model is doing instead of showing a dead spinner.
     */
    fun parse(
        img: Img,
        name: String,
        timings: Timings,
        onStage: ((String) -> Unit)? = null,
    ): Doc {
        val pageWidth = img.width * 72.0 / config.sourceDpi
        val pageHeight = img.height * 72.0 / config.sourceDpi

        onStage?.invoke("detecting lines")
        val det = detectPage(img, timings)
        val routed = if (det.route.flip) det.crops.map { PageOps.rot90(it, 2) } else det.crops
        val reads = arrayOfNulls<Recognizer.Read>(routed.size)

        onStage?.invoke("reading text")
        timings.stage("recognize") {
            for (g in Router.GROUPS.indices) {
                val idx = routed.indices.filter { det.route.groups[it] == g }
                if (idx.isEmpty()) continue
                val out = models.recognizerFor(Router.GROUPS[g]).read(idx.map { routed[it] })
                for ((k, i) in idx.withIndex()) reads[i] = out[k]
            }
            // The page's recogniser also reads the lines routed elsewhere: an off-script reading
            // has to win clearly (KEEP_CONF 0.75 and mostly that script) to stand.
            val dom = dominantGroup(det.route.groups)
            val odd = routed.indices.filter { det.route.groups[it] != dom }
            if (dom >= 0 && odd.isNotEmpty()) {
                val again = models.recognizerFor(Router.GROUPS[dom]).read(odd.map { routed[it] })
                for ((k, i) in odd.withIndex()) {
                    val mine = reads[i] ?: continue
                    val g = det.route.groups[i]
                    val routedOk = mine.confidence >= KEEP_CONF &&
                        Filters.scriptChars(g, mine.text) >= 2 &&
                        Filters.scriptChars(g, mine.text) > Filters.latinLetters(mine.text)
                    val replace = !routedOk &&
                        (mine.confidence < again[k].confidence + 0.1 || Filters.scriptChars(g, mine.text) < 3)
                    if (replace) reads[i] = again[k]
                }
            }
        }

        // reading filters: junk boxes and empty readings are dropped, table symbols are kept
        val kept = ArrayList<TextLine>(det.boxes.size)
        for (i in det.boxes.indices) {
            val r = reads[i] ?: continue
            val text = Filters.cleanLatin(r.text).trim()
            if (text.isEmpty()) continue
            val symbol = Filters.isTableSymbol(text, r.confidence) &&
                Filters.sitsInTextRow(det.boxes[i], det.boxes)
            if (Filters.isJunk(text, r.confidence) && !symbol) continue
            kept.add(TextLine(text, det.boxes[i], r.confidence, Router.GROUPS[det.route.groups[i]]))
        }

        val ordered = timings.stage("project") {
            if (det.route.flip) {
                // an upside-down page reads bottom-to-top in image space: order the lines in
                // their own reading frame, then hand back the original boxes for the overlay
                val flipped = kept.map {
                    it.copy(bbox = BBox(pageWidth - it.bbox.right, pageHeight - it.bbox.bottom, it.bbox.w, it.bbox.h))
                }
                Projection.readingOrderIndexes(flipped).map { kept[it] }
            } else {
                Projection.readingOrder(kept)
            }
        }

        // LayoutNet: tables and the 13 layout classes over the same units
        var blocks: List<Block> = emptyList()
        val tables = ArrayList<TableDecode.Grid>()
        val tableUnits = HashMap<Int, Int>()
        if (ordered.size >= 2) {
            onStage?.invoke("building tables")
            timings.stage("layoutnet") {
                val units = ordered.map {
                    LayoutNet.Unit(
                        doubleArrayOf(it.bbox.x, it.bbox.y, it.bbox.right, it.bbox.bottom),
                        it.text,
                        it.bbox.h,
                    )
                }
                val logits = models.layoutNet.run(
                    units, pageWidth to pageHeight, det.rendered, config.targetDpi / 72.0,
                )
                if (logits != null) {
                    for (g in TableDecode.decodeTables(units, logits)) {
                        val grid = TableDecode.decodeGrid(units, g, logits)
                        if (grid.cells.size >= 2) {
                            tables.add(grid)
                            for (u in g) tableUnits.putIfAbsent(u, tables.size - 1)
                        }
                    }
                    blocks = models.layoutNet.blocks(units, logits).map {
                        Block(it.kind, it.bbox, it.text)
                    }
                }
            }
        }

        val markdown = buildMarkdown(ordered, tables, tableUnits)

        return Doc(
            name = name,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            markdown = markdown,
            lines = ordered,
            blocks = blocks,
            timings = timings.snapshot(),
            flip = det.route.flip,
            tables = tables.map { g ->
                (0 until g.nRows).map { r ->
                    (0 until g.nCols).map { q ->
                        g.cells.firstOrNull { it.r0 == r && it.c0 == q }?.text ?: ""
                    }
                }
            },
        )
    }

    /** Paragraphs in reading order, with each table emitted where its first line sits. */
    private fun buildMarkdown(
        ordered: List<TextLine>,
        tables: List<TableDecode.Grid>,
        tableUnits: Map<Int, Int>,
    ): String {
        if (tables.isEmpty()) return Projection.toMarkdown(ordered)
        val sb = StringBuilder()
        val pending = ArrayList<TextLine>()
        fun flush() {
            if (pending.isEmpty()) return
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(Projection.toMarkdown(pending))
            pending.clear()
        }
        val emitted = BooleanArray(tables.size)
        for ((i, line) in ordered.withIndex()) {
            val t = tableUnits[i]
            if (t == null) {
                pending.add(line)
            } else {
                flush()
                if (!emitted[t]) {
                    emitted[t] = true
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append(TableDecode.toMarkdown(tables[t]))
                }
            }
        }
        flush()
        return sb.toString()
    }

    /** The group most lines were routed to (ties go to the lower index), or -1 for no lines. */
    private fun dominantGroup(groups: List<Int>): Int {
        if (groups.isEmpty()) return -1
        val counts = IntArray(4)
        for (g in groups) if (g in 0..3) counts[g]++
        var best = 0
        for (g in 1 until 4) if (counts[g] > counts[best]) best = g
        return best
    }

    override fun close() {
        // Owned by the caller (Models / OrtRuntime).
    }
}
