package ocria

/**
 * The OCRia-nano-1 pipeline: detector → script router → recognisers → LayoutNet.
 *
 * Milestone 3 wires the shell only: page geometry, shared timing hooks and the
 * result document. The detector lands in milestone 4, routing/recognition in 5-6,
 * projection in 7 and LayoutNet in 9.
 */
class OcriaEngine(private val models: Models, private val config: Config = Config()) : AutoCloseable {

    data class Config(
        /** DPI Android reports for the input bitmap; 150 is LiteParse's default for images. */
        val sourceDpi: Double = 150.0,
        /** Pages are rendered at 250 DPI for OCR, matching LiteParse's ocria-nano default. */
        val targetDpi: Double = 250.0,
    )

    fun parse(img: Img, name: String, timings: Timings): Doc {
        val pageWidth = img.width * 72.0 / config.sourceDpi
        val pageHeight = img.height * 72.0 / config.sourceDpi

        val lines = timings.stage("det") { emptyList<TextLine>() }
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
