package ocria.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import ocria.Doc
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes one JSON report per parse into shared storage (`Download/OCRia/`), through MediaStore so
 * no storage permission is needed. It is the app's own record of what it did on the device:
 * device, thread count, page, per-stage timings, line/table/block counts.
 */
object RunReport {

    fun write(context: Context, doc: Doc, threads: Int): String? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "run-$stamp.json"
        val json = """
            {
             "app": "ocria.app",
             "generatedAt": "${SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())}",
             "device": {"model": "${Build.MODEL}", "device": "${Build.DEVICE}", "sdk": ${Build.VERSION.SDK_INT},
                        "abis": ${Build.SUPPORTED_ABIS.joinToString(",", "[", "]") { "\"$it\"" }}},
             "engine": "kotlin port, onnxruntime-android, intra_op_threads=$threads",
             "input": "${doc.name.replace("\"", "")}",
             "page": {"width": ${doc.pageWidth}, "height": ${doc.pageHeight}, "upsideDown": ${doc.flip}},
             "counts": {"lines": ${doc.lines.size}, "blocks": ${doc.blocks.size}, "tables": ${doc.tables.size}},
             "timingsMs": ${doc.timings.entries.joinToString(",", "{", "}") { "\"${it.key}\": ${it.value}" }},
             "markdownChars": ${doc.markdown.length}
            }
        """.trimIndent()

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OCRia")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                "Download/OCRia/$name"
            } else {
                val dir = context.getExternalFilesDir("runs") ?: return null
                dir.mkdirs()
                val file = java.io.File(dir, name)
                file.writeText(json)
                file.absolutePath
            }
        } catch (t: Throwable) {
            android.util.Log.w("OCRiaNano", "run report failed: ${t.message}")
            null
        }
    }
}
