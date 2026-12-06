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
    )

    /** A page's detector output, line crops and routing. */
    data class Detected(
        val rendered: Img,
        val quads: List<Quad>,
        val boxes: List<BBox>,
        val crops: List<Img>,
        val route: Router.PageRoute,
    )

    /** Render the page at the OCR DPI (LiteParse renders at 250 DPI for ocria-nano). */
    fun render(img: Img): Img {
        val f = config.targetDpi / config.sourceDpi
        if (kotlin.math.abs(f - 1.0) < 1e-3) return img
        return ImgOps.bilinear(img, Math.round(img.width * f).toInt(), Math.round(img.height * f).toInt())
    }

    /** Line boxes in page points (72/inch), the space the golden fixtures use. */
    fun detectLines(img: Img, timings: Timings): List<BBox> = detectPage(img, timings).boxes

    /** Detect, crop each line and route the page's script. */
    fun detectPage(img: Img, timings: Timings): Detected {
        val rendered = timings.stage("render") { render(img) }
        val toPage = 72.0 / config.targetDpi
        val quads = timings.stage("det") { detector.detect(rendered, timings) }
        val boxes = quads.map { q ->
            val b = Geom.aabb(q)
            BBox(b.x * toPage, b.y * toPage, b.w * toPage, b.h * toPage)
        }
        val crops = timings.stage("crop") { quads.map { PageOps.crop(rendered, it) } }
        val route = timings.stage("router") { router.route(crops) }
        return Detected(rendered, quads, boxes, crops, route)
    }

    fun parse(img: Img, name: String, timings: Timings): Doc {
        val pageWidth = img.width * 72.0 / config.sourceDpi
        val pageHeight = img.height * 72.0 / config.sourceDpi

        val det = detectPage(img, timings)
        val routed = if (det.route.flip) det.crops.map { PageOps.rot90(it, 2) } else det.crops
        val reads = arrayOfNulls<Recognizer.Read>(routed.size)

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

        val ordered = timings.stage("project") { Projection.readingOrder(kept) }
        val markdown = Projection.toMarkdown(ordered)

        return Doc(
            name = name,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            markdown = markdown,
            lines = ordered,
            blocks = emptyList(),
            timings = timings.snapshot(),
            flip = det.route.flip,
        )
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
