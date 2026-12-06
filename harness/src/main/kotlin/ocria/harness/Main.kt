package ocria.harness

import ocria.Json
import ocria.Models
import ocria.OcriaEngine
import ocria.OrtRuntime
import ocria.Timings
import ocria.Img
import java.io.File
import javax.imageio.ImageIO

/**
 * Headless parity harness: runs the engine over one fixture and prints JSON.
 *
 * Usage:
 *   run-harness.sh --models models --image fixtures/receipt-scan.png [--threads 3]
 *                  [--dpi 150] [--describe] [--out build/harness.json]
 */
fun main(argv: Array<String>) {
    val a = Args(argv)
    val modelsDir = File(a.get("--models", "models"))
    val imagePath = a.getOrNull("--image")
    val threads = a.get("--threads", "3").toInt()
    val explicitDpi = a.getOrNull("--dpi")?.toDouble()
    val out = a.getOrNull("--out")

    val timings = Timings()
    val runtime = OrtRuntime(threads)
    val models = Models(modelsDir, runtime, timings)

    val json: String
    if (a.has("--describe")) {
        json = Json.obj(
            "models" to models.describe(),
            "threads" to runtime.threads,
            "detThreshold" to models.detThreshold,
            "detMerge" to models.detMerge,
        )
    } else {
        val file = File(imagePath ?: die("--image is required"))
        val bytes = file.readBytes()
        val sourceDpi = explicitDpi ?: ocria.ImageDpi.detect(bytes)
        val img = timings.stage("decode") { decode(bytes) }
        val engine = OcriaEngine(models, runtime, OcriaEngine.Config(sourceDpi = sourceDpi))
        if (a.has("--det")) {
            val boxes = engine.detectLines(img, timings)
            println(
                "{\"fixture\":" + Json.raw(file.name) +
                    ",\"detCount\":" + boxes.size +
                    ",\"boxes\":" + Json.raw(boxes.map { listOf(it.x, it.y, it.w, it.h) }) +
                    ",\"timings\":" + Json.raw(timings.snapshot()) + "}",
            )
            runtime.close()
            return
        }
        val doc = engine.parse(img, file.name, timings)
        json = "{\"fixture\":" + Json.raw(file.name) +
            ",\"image\":" + Json.obj("width" to img.width, "height" to img.height, "dpi" to sourceDpi) +
            ",\"threads\":" + runtime.threads +
            ",\"models\":" + Json.raw(models.describe()) +
            ",\"result\":" + doc.toJson() + "}"
    }

    if (out != null) {
        File(out).apply { parentFile?.mkdirs() }.writeText(json)
        System.err.println("[harness] wrote $out")
    }
    println(json)
    runtime.close()
}

private fun decode(bytes: ByteArray): Img {
    val bi = ImageIO.read(java.io.ByteArrayInputStream(bytes)) ?: error("unreadable image")
    val w = bi.width
    val h = bi.height
    val rgb = IntArray(w * h)
    bi.getRGB(0, 0, w, h, rgb, 0, w)
    return Img(w, h, rgb)
}

private class Args(argv: Array<String>) {
    private val map = HashMap<String, String>()
    private val flags = HashSet<String>()

    init {
        var i = 0
        while (i < argv.size) {
            val k = argv[i]
            if (k.startsWith("--")) {
                if (i + 1 < argv.size && !argv[i + 1].startsWith("--")) {
                    map[k] = argv[i + 1]; i += 2
                } else {
                    flags.add(k); i += 1
                }
            } else {
                i += 1
            }
        }
    }

    fun has(k: String) = flags.contains(k) || map.containsKey(k)
    fun getOrNull(k: String): String? = map[k]
    fun get(k: String, def: String): String = map[k] ?: def
}

private fun die(msg: String): Nothing {
    System.err.println("[harness] $msg")
    kotlin.system.exitProcess(2)
}
