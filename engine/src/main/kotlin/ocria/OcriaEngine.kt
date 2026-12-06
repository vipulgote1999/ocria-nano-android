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
        val lines = det.boxes.mapIndexed { i, b ->
            TextLine("", b, null, Router.GROUPS[det.route.groups[i]])
        }
        timings.stage("recognize") { }
        timings.stage("project") { }

        return Doc(
            name = name,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            markdown = "",
            lines = lines,
            blocks = emptyList(),
            timings = timings.snapshot(),
            flip = det.route.flip,
        )
    }

    override fun close() {
        // Owned by the caller (Models / OrtRuntime).
    }
}
