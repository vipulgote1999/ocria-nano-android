package ocria

import ai.onnxruntime.OrtSession
import java.io.File

/**
 * The seven OCRia-nano-1 graphs plus their charsets, loaded once and shared.
 *
 * Layout matches the Hugging Face repository `llamaindex/OCRia-nano-1`
 * (`scripts/fetch-models.sh` copies it into `models/`).
 */
class Models(dir: File, private val rt: OrtRuntime, timings: Timings = Timings()) : AutoCloseable {

    private val dir = dir.also { require(it.isDirectory) { "model dir missing: $it" } }

    val det: OrtSession
    val router: OrtSession
    val recLatin: OrtSession
    val recCjk: OrtSession
    val recRtl: OrtSession
    val recWorld: OrtSession
    val tablenet: OrtSession
    val charsets: Map<String, List<String>>

    private val detMeta: Map<String, Any> = file("det.meta.json").takeIf { it.isFile }
        ?.let { Json.flatObject(it.readText()) } ?: emptyMap()

    /** det.meta.json carries per-release calibration overrides (ocria-nano 1.0.1 ships 0.55). */
    val detThreshold: Double = (detMeta["thresh"] as? Double) ?: DET_THRESH
    val detMerge: Double = (detMeta["merge"] as? Double) ?: DET_MERGE

    init {
        val loaded = timings.stage("load_models") {
            val s = arrayOf(
                rt.session(file("det.onnx")),
                rt.session(file("router.onnx")),
                rt.session(file("rec_latin.onnx")),
                rt.session(file("rec_cjk.onnx")),
                rt.session(file("rec_rtl.onnx")),
                rt.session(file("rec_world.onnx")),
                rt.session(file("tablenet.onnx")),
            )
            val sets = mapOf(
                "latin" to Json.stringArray(file("rec_latin.charset.json").readText()),
                "cjk" to Json.stringArray(file("rec_cjk.charset.json").readText()),
                "rtl" to Json.stringArray(file("rec_rtl.charset.json").readText()),
                "world" to Json.stringArray(file("rec_world.charset.json").readText()),
            )
            s to sets
        }
        val s = loaded.first
        det = s[0]
        router = s[1]
        recLatin = s[2]
        recCjk = s[3]
        recRtl = s[4]
        recWorld = s[5]
        tablenet = s[6]
        charsets = loaded.second
    }

    fun file(name: String): File = File(dir, name)

    private val recognizers = HashMap<String, Recognizer>()

    fun recognizer(script: String): Pair<OrtSession, List<String>> = when (script) {
        "cjk" -> recCjk to charsets.getValue("cjk")
        "rtl" -> recRtl to charsets.getValue("rtl")
        "world" -> recWorld to charsets.getValue("world")
        else -> recLatin to charsets.getValue("latin")
    }

    /** Cached recogniser for a router group ("latin", "cjk", "rtl", "world"). */
    fun recognizerFor(script: String): Recognizer = recognizers.getOrPut(script) {
        val (session, chars) = recognizer(script)
        val visualRtl = script == "rtl"
        Recognizer(session, rt.env, chars, visualRtl)
    }

    /** Input/output signatures, for the harness `--describe` output. */
    fun describe(): List<Map<String, Any?>> = listOf(
        "det" to det, "router" to router, "rec_latin" to recLatin, "rec_cjk" to recCjk,
        "rec_rtl" to recRtl, "rec_world" to recWorld, "tablenet" to tablenet,
    ).map { (name, s) ->
        mapOf(
            "name" to name,
            "inputs" to s.inputInfo.map { "${it.key}: ${it.value.info}" },
            "outputs" to s.outputInfo.map { "${it.key}: ${it.value.info}" },
        )
    }

    override fun close() {
        // Sessions are owned and closed by OrtRuntime.
    }

    companion object {
        const val DET_THRESH = 0.5
        const val DET_MERGE = 0.6
        val REQUIRED_FILES = listOf(
            "det.onnx", "router.onnx", "rec_latin.onnx", "rec_cjk.onnx",
            "rec_rtl.onnx", "rec_world.onnx", "tablenet.onnx",
            "rec_latin.charset.json", "rec_cjk.charset.json",
            "rec_rtl.charset.json", "rec_world.charset.json",
        )
    }
}
