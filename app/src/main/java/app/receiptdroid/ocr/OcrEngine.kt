package app.receiptdroid.ocr

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.receiptdroid.core.OcrLine

/**
 * What reads the text on a receipt's photo. There are three, and a build has exactly one of them:
 *
 *  - ML Kit, in `src/ocr-mlkit`: Google's recogniser, the more accurate on photos.
 *  - Tesseract, in `src/ocr-tesseract`: open source throughout.
 *  - PaddleOCR, in `src/ocr-paddle`: its PP-OCRv5 models with ONNX Runtime, open source throughout.
 *
 * Which one is set by `receipts.ocr` in `gradle.properties`, the one place to change. The build then
 * compiles that engine's folder and adds its library, and leaves the others out of the app entirely. Each
 * folder has an `Engine.kt` with [createOcrEngine]; nothing outside these files knows which it is.
 *
 * Either works on the phone, with no connection: the app has no permission to use the network.
 */
interface OcrEngine {
    /** Its name, to show in the app. */
    val name: String

    /**
     * The lines of text on [photo], which is upright, in its pixels. A line may be a whole printed line or
     * part of one: a label and its amount at the far side may come apart, which the reading copes with.
     * In any order; empty when there's no text. Cancelling the call stops the work, as far as the engine can.
     */
    suspend fun read(photo: Bitmap): List<OcrLine>

    /** The languages it reads, when you can add to them and choose among them (Tesseract's); else null. */
    val languages: OcrLanguages? get() = null
}

/**
 * A language an engine can read: [builtIn] if it came with the app, [added] if you added it (in place of
 * the built-in one, when both), [on] if receipts are read in it, and its data's size.
 */
data class OcrLanguage(val code: String, val name: String, val builtIn: Boolean, val added: Boolean, val on: Boolean, val bytes: Long)

/** Language data you can add to an engine yourself, from files on the phone: nothing is downloaded. */
interface OcrLanguages {
    /** The languages there are, in the order they're read in. */
    suspend fun list(): List<OcrLanguage>

    /** Add the language data at [uri]. Throws an IOException saying what's wrong, if it can't be used. */
    suspend fun add(uri: Uri): OcrLanguage

    /** Remove a language you added; a built-in one it replaced comes back. */
    suspend fun remove(code: String)

    /** Read receipts in [code] or not. The last one on stays on. */
    suspend fun use(code: String, on: Boolean)
}

/**
 * The engine failed, not the receipt: eg its language data couldn't be loaded. The receipt's kept waiting,
 * to read again once that's put right (where a receipt whose file can't be opened is set aside).
 */
class OcrException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The engine this build has (from the folder `receipts.ocr` picks), for [context]'s app. */
private var engine: OcrEngine? = null

fun ocrEngine(context: Context): OcrEngine = synchronized(OcrEngine::class) {
    engine?.let { return it }
    // From src/ocr-<engine>/…/Engine.kt, whichever the build compiled.
    val made: OcrEngine = createOcrEngine(context.applicationContext)
    engine = made
    made
}
