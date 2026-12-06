package ocria.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import ocria.Doc
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own record of what it did: one JSON per parse (and one per launch or failure) written
 * to `Android/media/ocria.app/runs/`, which is shared media — the app owns it, no permission is
 * needed to write, and another tool with storage access can read it. A user-facing copy also goes
 * to `Download/OCRia/` through MediaStore.
 */
object RunReport {

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())

    private fun device(): String =
        """"device": {"model": "${Build.MODEL}", "device": "${Build.DEVICE}", "sdk": ${Build.VERSION.SDK_INT},""" +
            """ "abis": ${Build.SUPPORTED_ABIS.joinToString(",", "[", "]") { "\"$it\"" }}}"""

    private fun writeMedia(context: Context, name: String, json: String): String? {
        val base = context.getExternalMediaDirs()?.firstOrNull() ?: return null
        val dir = File(base, "runs")
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, name)
        file.writeText(json)
        return file.absolutePath
    }

    /** User-facing copy; IS_PENDING keeps a half-written file out of view. */
    private fun writeDownloads(context: Context, name: String, json: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OCRia")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray())
                out.flush()
            } ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            "Download/OCRia/$name"
        } catch (t: Throwable) {
            android.util.Log.w("OCRiaNano", "downloads copy failed: ${t.message}")
            null
        }
    }

    private fun emit(context: Context, name: String, json: String): String? {
        val media = writeMedia(context, name, json)
        val downloads = writeDownloads(context, name, json)
        return media ?: downloads
    }

    /** Launch marker: proves the build installed and started, before any parsing. */
    fun launch(context: Context) {
        val json = """
            {"app": "ocria.app", "event": "launch", "generatedAt": "${now()}", ${device()},
             "engine": "kotlin port, onnxruntime-android", "note": "app started; no parse yet"}
        """.trimIndent()
        emit(context, "launch-${stamp()}.json", json)
    }

    fun write(context: Context, doc: Doc, threads: Int): String? {
        val json = """
            {"app": "ocria.app", "event": "parse", "generatedAt": "${now()}", ${device()},
             "engine": "kotlin port, onnxruntime-android, intra_op_threads=$threads",
             "input": "${doc.name.replace("\"", "")}",
             "page": {"width": ${doc.pageWidth}, "height": ${doc.pageHeight}, "upsideDown": ${doc.flip}},
             "counts": {"lines": ${doc.lines.size}, "blocks": ${doc.blocks.size}, "tables": ${doc.tables.size}},
             "timingsMs": ${doc.timings.entries.joinToString(",", "{", "}") { "\"${it.key}\": ${it.value}" }},
             "markdownChars": ${doc.markdown.length},
             "firstLine": ${doc.lines.firstOrNull()?.text?.take(80)?.let { "\"" + it.replace("\"", "") + "\"" } ?: "null"}}
        """.trimIndent()
        return emit(context, "run-${stamp()}.json", json)
    }

    fun failure(context: Context, message: String?) {
        val json = """
            {"app": "ocria.app", "event": "error", "generatedAt": "${now()}", ${device()},
             "message": "${(message ?: "unknown").replace("\"", "").take(300)}"}
        """.trimIndent()
        emit(context, "error-${stamp()}.json", json)
    }
}
