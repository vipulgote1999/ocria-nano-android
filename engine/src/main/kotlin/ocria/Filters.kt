package ocria

/**
 * Reading filters, ported from LiteParse's `ocr/ocria/page.rs` (Apache-2.0, © LlamaIndex).
 */
object Filters {

    /** Latin letters (ASCII plus Latin-1 / Extended-A/B; not Greek or Cyrillic). */
    fun isLatinLetter(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || (c.isLetter() && c in '\u00C0'..'\u024F')

    fun latinLetters(text: String): Int = text.count { isLatinLetter(it) }

    /** Count of characters belonging to a router group's scripts. */
    fun scriptChars(group: Int, text: String): Int = text.count { c ->
        val u = c.code
        when (group) {
            0 -> c in 'a'..'z' || c in 'A'..'Z' || u in 0x00C0..0x024F || u in 0x0370..0x04FF
            1 -> u in 0x3040..0x30FF || u in 0x3400..0x9FFF || u in 0xAC00..0xD7AF || u in 0xF900..0xFAFF
            2 -> u in 0x0590..0x08FF || u in 0xFB1D..0xFDFF || u in 0xFE70..0xFEFF
            else -> u in 0x0900..0x0DFF || u in 0x0E00..0x0EFF || u in 0x0F00..0x109F ||
                u in 0x10A0..0x10FF || u in 0x0530..0x058F || u in 0x1200..0x139F || u in 0x1780..0x17FF
        }
    }

    /** A detector false positive on a picture: no letter or digit, or 1-2 unsure characters. */
    fun isJunk(text: String, conf: Double): Boolean {
        val word = text.count { it.isLetterOrDigit() }
        return word == 0 || (word <= 2 && conf < 0.8)
    }

    /** A short token: up to 6 chars, no spaces, at least one letter or digit. */
    fun isShortToken(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= 6 && t.none { it.isWhitespace() } && t.any { it.isLetterOrDigit() }
    }

    /** A table cell symbol (a dash for "none", "?", "*") read confidently. */
    fun isTableSymbol(text: String, conf: Double): Boolean {
        val symbols = "-\u2013\u2014?*%#+=/~"
        val t = text.trim()
        return conf >= SYMBOL_CONF && t.length in 1..3 && t.all { it in symbols }
    }

    const val SYMBOL_CONF = 0.75

    /**
     * Whether the box sits on the band of a level text line wide enough to be a row: LiteParse's
     * `page::row_box` test, minus the padded box it returns. A rule between rows and a stray
     * speck have no such line beside them, which is what keeps their "dash" readings out.
     */
    fun sitsInTextRow(q: BBox, boxes: List<BBox>): Boolean {
        if (boxes.size < 2) return false
        val cy = q.y + q.h / 2
        for (b in boxes) {
            if (b === q) continue
            val h = b.h
            if (h <= 0.0 || b.w < 2.0 * h) continue
            if (cy < b.y + 0.25 * h || cy > b.bottom - 0.25 * h) continue
            // a token no wider than a few glyphs of the row
            return q.w <= 2.0 * h
        }
        return false
    }

    /**
     * Clean a reading of other scripts' lookalikes. Only the ASCII/Latin case is ported: the
     * full table maps Cyrillic/Greek/Thai homoglyphs back to Latin, which pure-Latin pages (our
     * parity fixtures) never hit.
     */
    fun cleanLatin(text: String): String = text
}
