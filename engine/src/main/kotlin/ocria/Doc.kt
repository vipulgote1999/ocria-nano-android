package ocria

/** Axis-aligned box in page coordinates (points, 72 per inch). */
data class BBox(val x: Double, val y: Double, val w: Double, val h: Double) {
    val right: Double get() = x + w
    val bottom: Double get() = y + h

    fun iou(o: BBox): Double {
        val ix = maxOf(x, o.x)
        val iy = maxOf(y, o.y)
        val ax = minOf(right, o.right)
        val ay = minOf(bottom, o.bottom)
        if (ax <= ix || ay <= iy) return 0.0
        val inter = (ax - ix) * (ay - iy)
        val union = w * h + o.w * o.h - inter
        return if (union <= 0.0) 0.0 else inter / union
    }

    fun toMap(): Map<String, Any?> = mapOf("x" to x, "y" to y, "w" to w, "h" to h)

    companion object {
        fun fromLtrb(x1: Double, y1: Double, x2: Double, y2: Double): BBox =
            BBox(minOf(x1, x2), minOf(y1, y2), kotlin.math.abs(x2 - x1), kotlin.math.abs(y2 - y1))
    }
}

/** One recognised text line with its box and OCR confidence (null = PDF text layer). */
data class TextLine(
    val text: String,
    val bbox: BBox,
    val confidence: Double?,
    val script: String? = null,
)

/** One layout block: kind is one of LayoutNet's 13 classes. */
data class Block(
    val kind: String,
    val bbox: BBox?,
    val text: String? = null,
    val level: Int? = null,
    val rows: List<List<String>>? = null,
)

/** Result of parsing one page. */
data class Doc(
    val name: String,
    val pageWidth: Double,
    val pageHeight: Double,
    val markdown: String,
    val lines: List<TextLine>,
    val blocks: List<Block>,
    val timings: Map<String, Double>,
    val flip: Boolean = false,
    /** Reconstructed tables, one list of rows of cell texts each. */
    val tables: List<List<List<String>>> = emptyList(),
) {
    fun toJson(): String = Json.obj(
        "name" to name,
        "page" to mapOf("width" to pageWidth, "height" to pageHeight),
        "markdown" to markdown,
        "flip" to flip,
        "lines" to lines.map {
            mapOf(
                "text" to it.text,
                "bbox" to it.bbox.toMap(),
                "confidence" to it.confidence,
                "script" to it.script,
            )
        },
        "tables" to tables,
        "blocks" to blocks.map {
            mapOf(
                "kind" to it.kind,
                "bbox" to it.bbox?.toMap(),
                "text" to it.text,
                "level" to it.level,
                "rows" to it.rows,
            )
        },
        "timings" to timings,
    )
}
