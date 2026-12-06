package ocria

/**
 * Minimal JSON emitter/parser used by the engine and the harness.
 *
 * Deliberately dependency-free: the APK should not pull a JSON library just to
 * write result documents, and the harness has to run on a plain JVM.
 */
object Json {

    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun raw(v: Any?): String = when (v) {
        null -> "null"
        is String -> "\"" + esc(v) + "\""
        is Boolean -> v.toString()
        is Int -> v.toString()
        is Long -> v.toString()
        is Float -> num(v.toDouble())
        is Double -> num(v)
        is Map<*, *> -> obj(*v.entries.map { it.key.toString() to it.value }.toTypedArray())
        is Iterable<*> -> arr(v.toList())
        is Array<*> -> arr(v.toList())
        is DoubleArray -> arr(v.toList())
        is IntArray -> arr(v.toList())
        else -> "\"" + esc(v.toString()) + "\""
    }

    private fun num(d: Double): String =
        if (d.isNaN() || d.isInfinite()) "null"
        else if (d == d.toLong().toDouble()) d.toLong().toString()
        else String.format("%.4f", d).trimEnd('0').trimEnd('.')

    fun obj(vararg pairs: Pair<String, Any?>): String =
        pairs.joinToString(",", "{", "}") { "\"" + esc(it.first) + "\":" + raw(it.second) }

    fun arr(items: List<Any?>): String = items.joinToString(",", "[", "]") { raw(it) }

    // ---------------------------------------------------------------- parsing

    /** Parses the charset files, which are plain JSON arrays of strings. */
    fun stringArray(text: String): List<String> {
        val out = ArrayList<String>(1024)
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        ws()
        require(i < text.length && text[i] == '[') { "expected array" }
        i++
        while (true) {
            ws()
            if (i < text.length && text[i] == ']') { i++; break }
            require(i < text.length && text[i] == '"') { "expected string at $i" }
            i++
            val sb = StringBuilder()
            while (i < text.length && text[i] != '"') {
                val c = text[i]
                if (c == '\\') {
                    i++
                    when (val e = text[i]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'u' -> {
                            sb.append(text.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(e)
                    }
                    i++
                } else {
                    sb.append(c); i++
                }
            }
            i++ // closing quote
            out.add(sb.toString())
            ws()
            if (i < text.length && text[i] == ',') i++
        }
        return out
    }

    /** Parses a flat `{"key": number|string}` object, enough for `*.meta.json`. */
    fun flatObject(text: String): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        ws(); require(i < text.length && text[i] == '{'); i++
        while (true) {
            ws()
            if (i < text.length && text[i] == '}') break
            require(text[i] == '"')
            val kEnd = text.indexOf('"', i + 1)
            val key = text.substring(i + 1, kEnd)
            i = kEnd + 1
            ws(); require(text[i] == ':'); i++
            ws()
            if (text[i] == '"') {
                val vEnd = text.indexOf('"', i + 1)
                out[key] = text.substring(i + 1, vEnd)
                i = vEnd + 1
            } else {
                val start = i
                while (i < text.length && (text[i].isDigit() || text[i] in "-+.eE")) i++
                out[key] = text.substring(start, i).toDouble()
            }
            ws()
            if (i < text.length && text[i] == ',') i++
        }
        return out
    }
}
