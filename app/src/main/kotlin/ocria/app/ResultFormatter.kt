package ocria.app

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Typesets the parser's Markdown into a readable document: headings step in size and weight,
 * bullets become real bullets, HTML tables fall back to a monospace block (the app has no HTML
 * layout engine and a table is data), paragraphs keep their spacing.
 */
object ResultFormatter {

    fun format(context: Context, markdown: String, palette: Design.Palette): Spanned {
        val out = SpannableStringBuilder()
        val lines = markdown.split('\n')
        var i = 0
        var inTable = false
        val table = StringBuilder()

        fun appendParagraphText(text: String) {
            val start = out.length
            out.append(text)
            applyInline(out, start, out.length, palette)
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (inTable) {
                table.append(line).append('\n')
                if (trimmed.startsWith("</table")) {
                    inTable = false
                    val start = out.length
                    val block = table.toString().trim().let { html ->
                        // one row per line reads better than raw tags in a monospace block
                        html.replace("</tr>", "\n").replace(Regex("<[^>]+>"), " ")
                            .replace(Regex("[ \t]+"), " ").trim()
                    }
                    out.append(block)
                    out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(0.82f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.append("\n\n")
                }
                i++
                continue
            }

            if (trimmed.startsWith("<table")) {
                inTable = true
                table.setLength(0)
                i++
                continue
            }

            when {
                trimmed.isEmpty() -> {
                    if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append("\n\n")
                }
                trimmed.startsWith("#") -> {
                    val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                    val text = trimmed.drop(level).trim()
                    if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append("\n\n")
                    val start = out.length
                    val size = when (level) {
                        1 -> 1.35f
                        2 -> 1.18f
                        3 -> 1.06f
                        else -> 1.0f
                    }
                    out.append(text)
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(size), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.append("\n\n")
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    out.append("•  ")
                    appendParagraphText(trimmed.drop(2))
                    out.append('\n')
                }
                else -> {
                    appendParagraphText(line)
                    out.append('\n')
                }
            }
            i++
        }
        // collapse the trailing blank line
        while (out.isNotEmpty() && out[out.length - 1] == '\n') out.delete(out.length - 1, out.length)
        return out
    }

    /**
     * Inline `**bold**` and `` `code` `` inside one paragraph. Applied one span at a time over the
     * live buffer, so a replacement can never leave a span range past the end.
     */
    private fun applyInline(sb: SpannableStringBuilder, start: Int, end: Int, palette: Design.Palette) {
        var i = start
        while (i < end) {
            val bold = sb.indexOf("**", i)
            if (bold < 0 || bold + 2 > end) break
            val close = sb.indexOf("**", bold + 2)
            if (close < 0 || close + 2 > end) break
            sb.delete(close, close + 2)
            sb.delete(bold, bold + 2)
            val length = close - bold
            sb.setSpan(StyleSpan(Typeface.BOLD), bold, bold + length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = bold + length
        }
        i = start
        while (i < end) {
            val open = sb.indexOf("`", i)
            if (open < 0 || open >= sb.length) break
            val close = sb.indexOf("`", open + 1)
            if (close < 0) break
            sb.delete(close, close + 1)
            sb.delete(open, open + 1)
            sb.setSpan(TypefaceSpan("monospace"), open, close - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = close
        }
    }
}
