package app.receiptdroid.ocr

import android.content.Context
import android.graphics.Bitmap
import app.receiptdroid.core.OcrLine
import app.receiptdroid.ocr.paddle.OrtModels
import app.receiptdroid.ocr.paddle.PaddleOcr
import app.receiptdroid.ocr.paddle.Rgb
import app.receiptdroid.ocr.paddle.TextDetection
import app.receiptdroid.ocr.paddle.TextRecognition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * The OCR engine when `receipts.ocr=paddle` (gradle.properties): PaddleOCR's PP-OCRv5 mobile models (text
 * detection, and recognition for Latin-script languages) run by ONNX Runtime. Open source throughout:
 * the models are Apache 2.0, ONNX Runtime MIT. The models are in this folder's assets/paddle, converted
 * from PaddlePaddle's by scripts/paddle-models.sh; what's done around them is in the paddle package,
 * which runs, and is tested, on a computer as well.
 */

/** This build's engine: PaddleOCR. */
fun createOcrEngine(context: Context): OcrEngine = PaddleEngine(context)

private class PaddleEngine(private val context: Context) : OcrEngine {
    override val name = "PaddleOCR"

    // One reading at a time: each needs the models' working memory. The models, loaded at the first.
    private val lock = Mutex()
    private var ocr: PaddleOcr? = null

    override suspend fun read(photo: Bitmap): List<OcrLine> = withContext(Dispatchers.Default) {
        lock.withLock {
            val ocr = loaded()
            // Very large photos read no better: smaller, for memory (the text's found at 960 pixels anyway).
            val scale = minOf(1.0, MAX_SIDE / max(photo.width, photo.height).toDouble())
            val image = if (scale == 1.0) photo
            else Bitmap.createScaledBitmap(photo, (photo.width * scale).roundToInt(), (photo.height * scale).roundToInt(), true)
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            val rgb = Rgb(image.width, image.height, pixels)
            if (image !== photo) image.recycle()
            // Given up between lines when the reading's cancelled: a model that's running can't be stopped.
            ocr.read(rgb) { isActive }
                .filter { it.score >= MIN_SCORE && it.text.isNotBlank() }
                .map { line ->
                    val xs = line.corners.map { it.x / scale }
                    val ys = line.corners.map { it.y / scale }
                    OcrLine(line.text.trim(), xs.min().toFloat(), ys.min().toFloat(), xs.max().toFloat(), ys.max().toFloat())
                }
        }
    }

    private fun loaded(): PaddleOcr = ocr ?: try {
        fun asset(name: String) = context.assets.open("paddle/$name").use { it.readBytes() }
        val dictionary = String(asset("dict.txt"), Charsets.UTF_8).split('\n').dropLastWhile { it.isEmpty() }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        PaddleOcr(OrtModels(asset("det.onnx"), asset("rec.onnx"), threads), TextDetection(), TextRecognition(dictionary))
            .also { ocr = it }
    } catch (e: Exception) {
        throw OcrException("PaddleOCR's models couldn't be loaded: " + (e.message ?: e.javaClass.simpleName), e)
    }

    private companion object {
        /** Photos larger than this (on their longer side, in pixels) are read at this size. */
        const val MAX_SIDE = 2400.0
        /** Lines the recogniser is less sure of than this (0–1) are left out: mostly the table or the paper's grain. */
        const val MIN_SCORE = 0.5
    }
}
