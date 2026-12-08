package app.receiptdroid.ocr.paddle

/** A line read: its corners on the picture, its text, and how sure the recogniser is of it (0–1). */
data class TextLine(val corners: List<Point>, val text: String, val score: Double)

/**
 * PaddleOCR's PP-OCRv5 pipeline: lines found by [detection], each cut out and read by [recognition], with
 * the models run by [models]. Nothing here is Android's, so it runs, and is tested, on a computer too.
 */
class PaddleOcr(private val models: Models, private val detection: TextDetection, private val recognition: TextRecognition) {
    /**
     * The lines on [image], each with its text, top to bottom. [going] is asked between lines: once it says
     * no, the rest aren't read.
     */
    fun read(image: Rgb, going: () -> Boolean = { true }): List<TextLine> {
        val (w, h) = detection.inputSize(image.width, image.height)
        val prob = models.detect(detection.input(image, w, h), w, h)
        val quads = detection.boxes(prob, w, h, image.width, image.height)
        val out = ArrayList<TextLine>()
        for (quad in quads.sortedWith(compareBy({ it.corners[0].y }, { it.corners[0].x }))) {
            if (!going()) break
            val line = recognition.crop(image, quad.corners) ?: continue
            val (input, width) = recognition.input(line)
            val (output, steps) = models.recognise(input, width)
            val (text, score) = recognition.decode(output, steps)
            out.add(TextLine(quad.corners, text, score))
        }
        return out
    }
}
