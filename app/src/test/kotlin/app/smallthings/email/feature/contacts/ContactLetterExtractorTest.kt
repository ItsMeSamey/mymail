package app.smallthings.email.legacy.contacts

import android.graphics.Bitmap
import android.graphics.Color
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class ContactLetterExtractorTest : RobolectricTest() {
    val letterExtractor = ContactLetterExtractor()

    @Test
    fun extractContactLetter_withNoNameUsesAddress() {
        assertExtractedLetterEquals("C", "<c@d.com>")
    }

    @Test
    fun extractContactLetter_withAsciiName() {
        assertExtractedLetterEquals("A", "abcd <a@b.com>")
    }

    @Test
    fun extractContactLetter_withLstroke() {
        assertExtractedLetterEquals("Ł", "Łatynka <a@b.com>")
    }

    @Test
    fun extractContactLetter_withChinese() {
        assertExtractedLetterEquals("千", "千里之行﹐始于足下 <a@b.com>")
    }

    @Test
    fun extractContactLetter_withCombinedGlyphs() {
        assertExtractedLetterEquals("\u0041\u0300", "\u0061\u0300 <a@b.com>")
    }

    @Test
    fun extractContactLetter_withSurrogatePair() {
        assertExtractedLetterEquals("\uD800\uDFB5", "\uD800\uDFB5 <a@b.com>")
    }

    @Test
    fun extractContactLetter_ignoresSpace() {
        assertExtractedLetterEquals("A", " abcd <a@b.com>")
    }

    @Test
    fun extractContactLetter_ignoresUsePunctuation() {
        assertExtractedLetterEquals("A", "-a <a@b.com>")
    }

    @Test
    fun extractContactLetter_ignoresMatchEmoji() {
        assertExtractedLetterEquals("?", "\uD83D\uDE00 <a@b.com>")
    }

    @Test
    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fallbackCentersTheWholeVisibleInitialRatherThanItsFirstUtf16Unit() {
        val creator = ContactLetterBitmapCreator(letterExtractor, intArrayOf(Color.BLACK))
        for (size in listOf(48, 97)) {
            val tile = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            try {
                // Ascender, descender, two accents, supplementary letter and uppercase expansion.
                for (personal in listOf("A", "Q", "a\u0302\u0301", "𐐀", "ß")) {
                    creator.drawGlyph(tile, size, Address("avatar@example.invalid", personal, parse = false))
                    val rows = (0 until size).filter { y ->
                        (0 until size).any { x -> Color.alpha(tile.getPixel(x, y)) > 32 }
                    }
                    assertTrue("missing glyph: $personal", rows.isNotEmpty())
                    val imbalance = rows.first() - (size - 1 - rows.last())
                    assertTrue("$personal at ${size}px: top/bottom differ by $imbalance",
                        kotlin.math.abs(imbalance) <= 3)
                }
            } finally {
                tile.recycle()
            }
        }
    }

    private fun assertExtractedLetterEquals(expected: String, address: String) {
        assertThat(letterExtractor.extractContactLetter(Address(address))).isEqualTo(expected)
    }
}
