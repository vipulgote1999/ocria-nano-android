package ocria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/**
 * Thin wrapper around ONNX Runtime's Java API.
 *
 * ONNX Runtime is loaded dynamically (the AAR ships `libonnxruntime.so`), which is
 * what lets the identical engine run inside the APK and under the Termux JVM for
 * the headless parity harness.
 *
 * Threads: measured on this device (MT6896Z, 4x A78 + 4x A55), the detector gets
 * *slower* past 2 threads because ORT schedules work onto the little cores and
 * spin-waits there (1536x1536: 281 ms @1t, 163 ms @2t, 735 ms @4t, 2.2 s @8t).
 * One shared intra-op pool is used for every session, so the cap applies globally.
 */
class OrtRuntime(requestedThreads: Int = DEFAULT_THREADS) : AutoCloseable {

    val env: OrtEnvironment = OrtEnvironment.getEnvironment()

    /** Effective thread count after clamping to the measured sweet spot. */
    val threads: Int = requestedThreads.coerceIn(1, MAX_THREADS)

    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setMemoryPatternOptimization(true)
        setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
    }

    private val sessions = ArrayList<OrtSession>()

    fun session(file: File): OrtSession {
        require(file.isFile) { "missing model file: ${file.absolutePath}" }
        return env.createSession(file.absolutePath, options).also { sessions.add(it) }
    }

    fun session(bytes: ByteArray): OrtSession =
        env.createSession(bytes, options).also { sessions.add(it) }

    fun float(values: FloatArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

    fun bool(values: BooleanArray): OnnxTensor =
        OnnxTensor.createTensor(env, values) as OnnxTensor

    override fun close() {
        for (s in sessions) runCatching { s.close() }
        sessions.clear()
        runCatching { options.close() }
        // OrtEnvironment is a process-wide singleton; closing it breaks later runs.
    }

    companion object {
        const val MAX_THREADS = 4
        const val DEFAULT_THREADS = 2
    }
}
