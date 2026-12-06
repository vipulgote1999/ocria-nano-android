package ocria

/**
 * The OCRia-nano-1 pipeline: detector → script router → recognisers → LayoutNet.
 *
 * Milestone 3 wires the shell only: page geometry, shared timing hooks and the
 * result document. The detector lands in milestone 4, routing/recognition in 5-6,
 * projection in 7 and LayoutNet in 9.
 */
class OcriaEngine(
    private val models: Models,
    private val rt: OrtRuntime,
    private val config: Config = Config(),
) : AutoCloseable {

    private val detector = Detector(models.det, rt.env, models.detThreshold, models.detMerge)

    data class Config(
        /** DPI Android reports for the input bitmap; 150 is LiteParse's default for images. */
        val sourceDpi: Double = 150.0,
        /** Pages are rendered at 250 DPI for OCR, matching LiteParse's ocria-nano default. */
        val targetDpi: Double = 250.0,
    )

    /** Render the page at the OCR DPI (LiteParse renders at 250 DPI for ocria-nano). */
    fun render(img: Img): Img {
        val f = config.targetDpi / config.sourceDpi
        if (kotlin.math.abs(f - 1.0) < 1e-3) return img
        return ImgOps.bilinear(img, Math.round(img.width * f).toInt(), Math.round(img.height * f).toInt())
    }

    /** Line quads in page points (72/inch), the space the golden fixtures use. */
    fun detectLines(img: Img, timings: Timings): List<BBox> {
        val rendered = timings.stage("render") { render(img) }
        val toPage = 72.0 / config.targetDpi
        return timings.stage("det") {
            detector.detect(rendered, timings).map { q ->
                val b = Geom.aabb(q)
                BBox(b.x * toPage, b.y * toPage, b.w * toPage, b.h * toPage)
            }
        }
    }

    fun parse(img: Img, name: String, timings: Timings): Doc {
        val pageWidth = img.width * 72.0 / config.sourceDpi
        val pageHeight = img.height * 72.0 / config.sourceDpi

        val lines = detectLines(img, timings).map { TextLine("", it, null) }
        timings.stage("router") { }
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
        )
    }

    override fun close() {
        // Owned by the caller (Models / OrtRuntime).
    }
}
