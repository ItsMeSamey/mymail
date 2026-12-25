package app.smallthings.email.legacy.contacts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.bumptech.glide.Glide
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.NativeWindowBackdrop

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

@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeComposeContactAvatarTest : RobolectricTest() {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        androidx.appcompat.R.style.Theme_AppCompat_Light,
    )
    private val photos = mock<ContactPhotoLoader>()
    private val backgroundColors = intArrayOf(Color.rgb(50, 69, 160))
    private val loader = ContactPictureLoader(context, ContactLetterBitmapCreator(ContactLetterExtractor(), backgroundColors))
    private val recipient = Recipient(Address("compose-avatar@example.invalid", "Q"))

    @Before
    fun startGeneratedGlideRegistry() {
        Glide.tearDown()
        startKoin {
            modules(module {
                single { ContactImageBitmapDecoderFactory(photos) }
            })
        }
    }

    @After
    fun closeGeneratedGlideRegistry() {
        try {
            Glide.tearDown()
        } finally {
            stopKoin()
        }
    }

    @Test
    fun generatedDetachedRecipientChipDrawsSharedGrain() {
        val avatar = NativeContactAvatarView(context)
        layoutAvatar(avatar)
        val manager = Glide.with(avatar.imageView.context)
        manager.resumeRequests()
        assertFalse(manager.isPaused)
        try {
            loader.setContactPicture(avatar, recipient)
            await("Detached chip did not deliver its generated letter") {
                avatar.dispatchImagePreDraw()
                avatar.imageView.drawable != null
            }
            assertFalse(avatar.isAttachedToWindow)
            prepareAvatarGrain()
            val initial = avatarPixels(avatar)
            val blank = (9..13).flatMap { y -> (19..44).map { x -> initial[y * 64 + x] } }
            assertTrue("Generated chip must render shared grain outside the glyph", blank.toSet().size > 1)
            assertTrue(blank.all { Color.alpha(it) == 255 })

            verifyNoInteractions(photos)
        } finally {
            manager.clear(avatar.imageView)
        }
    }

    @Test
    fun detachedRecipientChipRepaintsItsExistingGlyphWhenGrainBecomesReady() {
        val avatar = NativeContactAvatarView(context)
        layoutAvatar(avatar)
        var imageBinds = 0
        var ownerRepaints = 0
        avatar.imageChanged = Runnable { imageBinds++ }
        avatar.detachedAvatarInvalidation = Runnable { ownerRepaints++ }
        val manager = Glide.with(avatar.imageView.context)
        manager.resumeRequests()
        assertFalse(manager.isPaused)
        try {
            loader.setContactPicture(avatar, recipient)
            await("Detached chip did not deliver its typed generated letter") {
                avatar.dispatchImagePreDraw()
                avatar.imageView.drawable is NativeContactAvatarDrawable
            }
            assertFalse(avatar.isAttachedToWindow)
            val drawable = avatar.imageView.drawable
            prepareAvatarGrain()
            val initial = avatarPixels(avatar)

            NativeWindowBackdrop.releaseHiddenGrain()
            avatarPixels(avatar)
            ownerRepaints = 0
            val originalBinds = imageBinds
            await("Ready shared grain did not repaint the detached chip owner") {
                ownerRepaints > 0
            }
            assertSame(drawable, avatar.imageView.drawable)
            assertEquals(originalBinds, imageBinds)
            assertArrayEquals(initial, avatarPixels(avatar))
            verifyNoInteractions(photos)
        } finally {
            manager.clear(avatar.imageView)
        }
    }

    @Test
    fun suppliedRecipientThumbnailStillUsesItsUriAndKeepsPhotoPixels() {
        val color = Color.rgb(31, 91, 151)
        val bytes = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        } finally {
            bitmap.recycle()
        }
        val uri = Uri.parse("content://fixture.avatars/thumbnail")
        shadowOf(context.contentResolver).registerInputStream(uri, bytes.toByteArray().inputStream())
        recipient.photoThumbnailUri = uri

        val avatar = NativeContactAvatarView(context)
        layoutAvatar(avatar)
        val manager = Glide.with(avatar.imageView.context)
        manager.resumeRequests()
        assertFalse(manager.isPaused)
        try {
            loader.setContactPicture(avatar, recipient)
            await("Recipient thumbnail URI did not produce the expected photo") {
                avatar.dispatchImagePreDraw()
                avatar.imageView.drawable is BitmapDrawable && avatarPixels(avatar)[32 * 64 + 32] == color
            }
            val pixels = avatarPixels(avatar)
            assertEquals(Color.TRANSPARENT, pixels.first())
            assertTrue((18..45).all { y -> (18..45).all { x -> pixels[y * 64 + x] == color } })
            verifyNoInteractions(photos)
        } finally {
            manager.clear(avatar.imageView)
        }
    }

    private fun layoutAvatar(avatar: NativeContactAvatarView) {
        val exact = View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY)
        avatar.imageView.layoutParams = FrameLayout.LayoutParams(64, 64)
        avatar.measure(exact, exact)
        avatar.layout(0, 0, 64, 64)
        avatar.imageView.measure(exact, exact)
        avatar.imageView.layout(0, 0, 64, 64)
    }

    private fun avatarPixels(avatar: View): IntArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            avatar.draw(Canvas(bitmap))
            return IntArray(64 * 64).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (ready()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error(message)
    }
}
