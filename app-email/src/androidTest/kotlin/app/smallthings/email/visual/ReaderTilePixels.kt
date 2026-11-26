package app.smallthings.email.visual

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.roundToInt

/** Two separately decoded copies of a seven-bit row number, with opposite polarity. */
internal object ReaderTilePixels {
    fun marker(): Bitmap = Bitmap.createBitmap(80, 512, Bitmap.Config.ARGB_8888).also { image ->
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val row = y / 4
            val cell = x / 4
            val bit = when (val column = cell % 10) {
                0 -> 0
                1 -> 1
                9 -> Integer.bitCount(row) % 2
                else -> (row shr (column - 2)) and 1
            }
            image.setPixel(x, y, if (bit == cell / 10) Color.BLACK else Color.WHITE)
        }
    }

    class Calibration(val inset: Int, val pitch: Double, val centerId: Int, val initialOffset: Int)

    private fun decode(image: Bitmap, y: Int, inset: Int): Int? {
        var row = 0
        for (col in 0 until 10) {
            fun bit(column: Int): Int? {
                val x = inset + ((column + .5) * (image.width - 2 * inset) / 20).toInt()
                val level = Color.red(image.getPixel(x, y))
                return when { level < 64 -> 0; level > 192 -> 1; else -> null }
            }
            val value = bit(col) ?: return null
            if (bit(col + 10) != 1 - value) return null
            when (col) {
                0 -> if (value != 0) return null
                1 -> if (value != 1) return null
                9 -> if (value != Integer.bitCount(row) % 2) return null
                else -> row = row or (value shl (col - 2))
            }
        }
        return row
    }

    fun calibrate(image: Bitmap, offset: Int): Calibration {
        for (inset in 0..image.width / 8 step 2) {
            val changes = mutableListOf<Pair<Int, Int>>()
            for (y in 0 until image.height) {
                val id = decode(image, y, inset) ?: continue
                if (changes.lastOrNull()?.second != id) changes += y to id
            }
            if (changes.size < 5 || changes.zipWithNext().any { (a, b) -> b.second != a.second + 1 }) continue
            val complete = changes.drop(1)
            val pitch = (complete.last().first - complete.first().first).toDouble() / (complete.size - 1)
            if (pitch < 4 || complete.zipWithNext().any { (a, b) -> abs(b.first - a.first - pitch) > 2 }) continue
            val center = decode(image, image.height / 2, inset) ?: continue
            return Calibration(inset, pitch, center, offset)
        }
        error("Synthetic marker calibration inconclusive")
    }

    data class Observation(val code: Int, val row: Int? = null)

    // 0 matches, 1 has no readable marker, 2 has a valid marker outside the offset bracket.
    fun classify(image: Bitmap, calibration: Calibration, start: Int, end: Int): Observation {
        val center = image.height / 2
        // The expected offset must never determine which physical row counts as observed.
        val observed = decode(image, center, calibration.inset) ?: return Observation(1)
        fun expected(at: Int) = calibration.centerId + ((at - calibration.initialOffset) / calibration.pitch).roundToInt()
        val range = (minOf(expected(start), expected(end)) - 1)..(maxOf(expected(start), expected(end)) + 1)
        return Observation(if (observed in range) 0 else 2, observed)
    }
}

/** Classifies a single monotonic gesture. Null observations have ambiguous timing. */
internal class ReaderTileProgress(private val direction: Int) {
    val counts = IntArray(3)
    var repeatedAnomalies = 0
        private set
    var advanced = false
        private set
    var regressed = false
        private set
    private var lastRow: Int? = null
    private var lastAnomaly = false

    fun record(value: ReaderTilePixels.Observation?) {
        if (value != null) {
            counts[value.code]++
            if (value.code == 0) {
                val row = checkNotNull(value.row)
                lastRow?.let {
                    val progress = (row - it) * direction
                    if (progress > 0) advanced = true
                    if (progress < 0) regressed = true
                }
                lastRow = row
            } else if (lastAnomaly) {
                repeatedAnomalies++
            }
        }
        lastAnomaly = value != null && value.code != 0
    }

    fun passes(endpoint: Int) =
        endpoint == 0 && counts[0] >= 2 && advanced && !regressed && repeatedAnomalies == 0
}
