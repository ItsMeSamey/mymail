package app.smallthings.email.legacy.contacts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.ColorUtils
import app.smallthings.email.android.R
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.getIntArray

/**
 * Draw a `Bitmap` containing the "contact letter" obtained by [ContactLetterExtractor].
 */
class ContactLetterBitmapCreator internal constructor(
    private val letterExtractor: ContactLetterExtractor,
    private val backgroundColors: IntArray,
) {
    constructor(letterExtractor: ContactLetterExtractor, context: Context) :
        this(letterExtractor, context.theme.getIntArray(R.attr.contactPictureFallbackBackgroundColors))

    fun drawBitmap(bitmap: Bitmap, pictureSizeInPx: Int, address: Address): Bitmap =
        drawBitmap(bitmap, pictureSizeInPx, address, drawBackground = true)

    internal fun drawGlyph(bitmap: Bitmap, pictureSizeInPx: Int, address: Address): Bitmap =
        drawBitmap(bitmap, pictureSizeInPx, address, drawBackground = false)

    private fun drawBitmap(bitmap: Bitmap, pictureSizeInPx: Int, address: Address, drawBackground: Boolean): Bitmap {
        val canvas = Canvas(bitmap)
        val backgroundColor = calcUnknownContactColor(address)
        bitmap.eraseColor(if (drawBackground) backgroundColor else Color.TRANSPARENT)

        val letter = letterExtractor.extractContactLetter(address)

        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            color = contactLetterForegroundColor(backgroundColor)
            textSize = pictureSizeInPx.toFloat() * 0.65f
        }

        val rect = Rect()
        paint.getTextBounds(letter, 0, letter.length, rect)

        val width = paint.measureText(letter)
        canvas.drawText(
            letter,
            pictureSizeInPx / 2f - width / 2f,
            pictureSizeInPx / 2f - rect.exactCenterY(),
            paint,
        )

        return bitmap
    }

    fun calcUnknownContactColor(address: Address): Int {
        val hash = address.hashCode()
        val colorIndex = (hash and Integer.MAX_VALUE) % backgroundColors.size
        return backgroundColors[colorIndex]
    }

    fun signatureOf(address: Address): String {
        val backgroundColor = calcUnknownContactColor(address)
        return "$backgroundColor:" + contactLetterForegroundColor(backgroundColor)
    }
}

/** Keep familiar white initials when readable; use black only on brighter sender colors. */
internal fun contactLetterForegroundColor(backgroundColor: Int): Int {
    val luminance = ColorUtils.calculateLuminance(backgroundColor)
    val whiteContrast = 1.05 / (luminance + 0.05)
    return if (whiteContrast >= CONTACT_LETTER_MIN_CONTRAST) Color.WHITE else Color.BLACK
}

private const val CONTACT_LETTER_MIN_CONTRAST = 4.5

