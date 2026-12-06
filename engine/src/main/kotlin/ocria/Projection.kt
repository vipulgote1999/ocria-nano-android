package ocria

/**
 * Reading order and paragraph projection.
 *
 * This is a deliberately small stand-in for LiteParse's `projection.rs` (7.3k lines: a grid
 * projection with column, gutter and table structure detection). It clusters baselines into
 * rows, orders a row left-to-right, then folds rows into paragraphs on column alignment and
 * line spacing. It reproduces reading order for single-column and tabular pages (the parity
 * fixtures) but does not detect text columns or grid structure.
 */
object Projection {

    /** A row's tolerance as a share of the page's median line height. */
    private const val ROW_SLACK = 0.5
    /** Vertical gap, in line heights, under which two rows belong to one paragraph. */
    private const val PARA_GAP = 0.7
    /** Horizontal offset, in line heights, allowed between a paragraph's first and later lines. */
    private const val PARA_INDENT = 1.5

    fun medianHeight(lines: List<TextLine>): Double {
        if (lines.isEmpty()) return 1.0
        val hs = lines.map { it.bbox.h }.sorted()
        return hs[hs.size / 2].coerceAtLeast(1.0)
    }

    /** Lines in reading order: rows top to bottom, each row left to right. */
    fun readingOrder(lines: List<TextLine>): List<TextLine> =
        readingOrderIndexes(lines).map { lines[it] }

    /** The permutation that puts `lines` in reading order. */
    fun readingOrderIndexes(lines: List<TextLine>): List<Int> {
        if (lines.size < 2) return lines.indices.toList()
        val h = medianHeight(lines)
        val sorted = lines.indices.sortedBy { lines[it].bbox.y + lines[it].bbox.h / 2 }
        val rows = ArrayList<MutableList<Int>>()
        var rowCentre = 0.0
        for (i in sorted) {
            val cy = lines[i].bbox.y + lines[i].bbox.h / 2
            val current = rows.lastOrNull()
            if (current != null && kotlin.math.abs(cy - rowCentre) <= ROW_SLACK * h) {
                current.add(i)
                rowCentre = current.sumOf { lines[it].bbox.y + lines[it].bbox.h / 2 } / current.size
            } else {
                rows.add(mutableListOf(i))
                rowCentre = cy
            }
        }
        return rows.flatMap { row -> row.sortedBy { lines[it].bbox.x } }
    }

    /** Consecutive rows fold into a paragraph while they stay aligned and tightly spaced. */
    fun paragraphs(lines: List<TextLine>): List<List<TextLine>> {
        if (lines.isEmpty()) return emptyList()
        val h = medianHeight(lines)
        val out = ArrayList<MutableList<TextLine>>()
        var para = mutableListOf(lines[0])
        out.add(para)
        for (i in 1 until lines.size) {
            val prev = para.last()
            val cur = lines[i]
            val gap = cur.bbox.y - prev.bbox.bottom
            val aligned = kotlin.math.abs(cur.bbox.x - para[0].bbox.x) <= PARA_INDENT * h
            if (gap <= PARA_GAP * h && gap >= -1.5 * h && aligned) {
                para.add(cur)
            } else {
                para = mutableListOf(cur)
                out.add(para)
            }
        }
        return out
    }

    /** Markdown with one blank line between paragraphs. */
    fun toMarkdown(lines: List<TextLine>): String = paragraphs(lines).joinToString("\n\n") { para ->
        buildString {
            for ((i, l) in para.withIndex()) {
                val t = l.text.trim()
                if (i > 0 && !endsWith("-")) append(' ')
                append(t)
            }
        }
    }

    /** Plain text: one line per detected line. */
    fun toText(lines: List<TextLine>): String = lines.joinToString("\n") { it.text.trim() }
}
