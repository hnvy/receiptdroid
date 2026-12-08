package app.receiptdroid.ocr.paddle

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer

/**
 * The two models PaddleOCR runs: text detection and text recognition. Behind this so that the runtime can
 * change (eg to Paddle Lite) without touching what's done around them.
 */
interface Models : Closeable {
    /** The detector on a 1 × 3 × [h] × [w] input: how likely each of the h × w pixels is text. */
    fun detect(input: FloatArray, w: Int, h: Int): FloatArray

    /** The recogniser on a 1 × 3 × 48 × [w] input: the likelihoods, steps × classes, and the number of steps. */
    fun recognise(input: FloatArray, w: Int): Pair<FloatArray, Int>
}

/**
 * The models with ONNX Runtime: the same API on Android (onnxruntime-android) and on a computer
 * (onnxruntime), so the whole reading can be tested off the phone.
 *
 * @param threads how many of the processor's cores each model may use
 */
class OrtModels(detector: ByteArray, recogniser: ByteArray, threads: Int) : Models {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val det = env.createSession(detector, options)
    private val rec = env.createSession(recogniser, options)

    override fun detect(input: FloatArray, w: Int, h: Int): FloatArray =
        run(det, input, longArrayOf(1, 3, h.toLong(), w.toLong())).first

    override fun recognise(input: FloatArray, w: Int): Pair<FloatArray, Int> {
        val (out, shape) = run(rec, input, longArrayOf(1, 3, TextRecognition.HEIGHT.toLong(), w.toLong()))
        return out to shape[1].toInt()
    }

    private fun run(session: OrtSession, input: FloatArray, shape: LongArray): Pair<FloatArray, LongArray> =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val buffer = out.floatBuffer
                FloatArray(buffer.remaining()).also { buffer.get(it) } to out.info.shape
            }
        }

    override fun close() {
        det.close()
        rec.close()
        options.close()
    }
}
