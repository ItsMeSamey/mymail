package app.smallthings.email.legacy.contacts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.account.AccountImageModelLoaderFactory
import com.bumptech.glide.Glide
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture

@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeContactAvatarDecoderTest : RobolectricTest() {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        androidx.appcompat.R.style.Theme_AppCompat_Light,
    )
    private val photos = mock<ContactPhotoLoader>()
    private val address = Address("reader-avatar@example.invalid", "Q")
    private val backgroundColors = intArrayOf(Color.rgb(50, 69, 160))
    private val model = ContactImage(false, ContactLetterBitmapCreator(ContactLetterExtractor(), backgroundColors), address)
    private val decoder = NativeContactAvatarDecoder(context.resources, photos, BitmapPoolAdapter())
    private val options = Options().apply { set(NativeContactAvatarDecoder.PALETTE, context.nativePalette()) }

    @Test
    fun senderInitialsUseStableColorsWithReadableGlyphsInBothThemes() {
        val senders = ('a'..'z').map { Address("$it@example.invalid", it.toString()) }
        for (theme in listOf(R.style.Theme_Email_Light, R.style.Theme_Email_Dark)) {
            val creator = ContactLetterBitmapCreator(ContactLetterExtractor(), ContextThemeWrapper(context, theme))
            val colors = senders.map(creator::calcUnknownContactColor)
            assertTrue(colors.toSet().size > 1)
            assertEquals(colors, senders.map(creator::calcUnknownContactColor))
            assertTrue(colors.all { ColorUtils.calculateContrast(contactLetterForegroundColor(it), it) >= 4.5 })
        }
    }

    @Test
    fun retainedMonogramRefreshesAfterSharedTileRetirementAndKeepsTargetCallbacksSeparate() {
        val resource = decoder.decode(model, 64, 64, options)
        try {
            val first = resource.get().apply { setBounds(0, 0, 64, 64) }
            val second = resource.get().apply { setBounds(0, 0, 64, 64) }
            assertNotSame(first, second)
            val one = InvalidationCounter()
            val two = InvalidationCounter()
            first.callback = one
            second.callback = two

            val layer = first.drawable as LayerDrawable
            layer.getDrawable(0).invalidateSelf()
            assertEquals(1, one.count)
            assertEquals(0, two.count)

            awaitTile()
            val expected = pixels(first::draw)
            val blankArea = (8..20).flatMap { y -> (8..15).map { x -> expected[y * 64 + x] } }
            assertTrue("Grain must alter fallback pixels outside of the glyph", blankArea.toSet().size > 1)

            // Retire the actual shared cache with both drawables retained. Draw demand must restart it.
            NoiseTexture.releaseUiResources()
            assertEquals(null, NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND))
            one.count = 0
            two.count = 0
            pixels(first::draw)
            awaitTile()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (one.count == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (one.count == 0) Thread.sleep(10)
            }
            assertTrue("Tile readiness must invalidate the still-bound first avatar", one.count > 0)
            assertEquals("A target that did not redraw must not receive the first target notification", 0, two.count)
            assertArrayEquals(expected, pixels(first::draw))
            assertArrayEquals(expected, pixels(second::draw))
        } finally {
            resource.recycle()
        }
    }

    @Test
    fun contactPhotoKeepsItsPixelsCenterCropAndCircularClip() {
        val photo = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until photo.height) for (x in 0 until photo.width) {
            photo.setPixel(x, y, Color.rgb(x * 2, y * 4, 40))
        }
        whenever(photos.loadContactPhoto(address.address)).thenAnswer { photo.copy(photo.config!!, true) }
        val pictures = ContactPictureLoader(context, model.contactLetterBitmapCreator)
        Glide.tearDown()
        startKoin {
            modules(module {
                single { ContactImageBitmapDecoderFactory(photos) }
                single { AccountImageModelLoaderFactory(photos, mock()) }
            })
        }
        try {
            val original = sizedAvatar()
            val candidate = sizedAvatar()
            val manager = Glide.with(context)
            manager.resumeRequests()
            try {
                // The original reader delegated directly to this unchanged ImageView overload.
                // Keep that reference path even when other native avatar callers become textured.
                // Glide infers CENTER_CROP and transforms the legacy bitmap before drawing it.
                pictures.setContactPicture(original.imageView, address)
                awaitPhoto(original)
                val originalBitmap = (original.imageView.drawable as BitmapDrawable).bitmap
                assertEquals(64, originalBitmap.width)
                assertEquals(64, originalBitmap.height)
                val expected = pixels(original::draw)

                pictures.setReaderContactPicture(candidate, address)
                awaitPhoto(candidate)
                assertTrue(candidate.imageView.drawable is NativeContactAvatarDrawable)
                val actual = pixels(candidate::draw)
                assertArrayEquals(expected, actual)
                assertEquals("Native circular clip must still clear the corner", Color.TRANSPARENT, actual.first())
                assertEquals(255, Color.alpha(actual[32 * 64 + 32]))
                verify(photos, times(2)).loadContactPhoto(address.address)
            } finally {
                manager.clear(original.imageView)
                manager.clear(candidate.imageView)
            }
        } finally {
            Glide.tearDown()
            stopKoin()
            photo.recycle()
        }
    }

    @Test
    fun cachedPhotosMatchTargetSizeAndEachBitmapIsReturnedOnce() {
        for ((width, height) in listOf(128 to 64, 64 to 128, 64 to 64)) {
            val pool = spy(BitmapPoolAdapter())
            val photoDecoder = NativeContactAvatarDecoder(context.resources, photos, pool)
            val photo = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            whenever(photos.loadContactPhoto(address.address)).thenReturn(photo)

            val resource = photoDecoder.decode(model, 64, 64, options)
            val displayed = (resource.get().drawable as BitmapDrawable).bitmap
            try {
                assertEquals("Cached width for ${width}x$height", 64, displayed.width)
                assertEquals("Cached height for ${width}x$height", 64, displayed.height)
                assertEquals(displayed.allocationByteCount, resource.size)
                assertEquals(width == 64 && height == 64, displayed === photo)
                assertEquals(displayed !== photo, photo.isRecycled)
                assertFalse(displayed.isRecycled)
            } finally {
                resource.recycle()
            }
            verify(pool).put(photo)
            if (displayed !== photo) verify(pool).put(displayed)
            assertTrue(displayed.isRecycled)
        }
    }

    private fun sizedAvatar(): NativeContactAvatarView = NativeContactAvatarView(context).apply {
        imageView.layoutParams = FrameLayout.LayoutParams(64, 64)
        val exact = View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY)
        measure(exact, exact)
        layout(0, 0, 64, 64)
    }

    private fun awaitPhoto(view: NativeContactAvatarView) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (view.imageView.drawable == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            view.dispatchImagePreDraw()
            if (view.imageView.drawable == null) Thread.sleep(10)
        }
        assertTrue("Glide must deliver the reader contact photo", view.imageView.drawable != null)
    }

    private fun awaitTile() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        check(NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) != null) { "Shared grain tile did not become ready" }
    }

    private fun pixels(draw: (Canvas) -> Unit): IntArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bitmap))
            return IntArray(64 * 64).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 64) }
        } finally {
            bitmap.recycle()
        }
    }

    private class InvalidationCounter : Drawable.Callback {
        var count = 0
        override fun invalidateDrawable(who: Drawable) { count++ }
        override fun scheduleDrawable(who: Drawable, what: Runnable, whenMillis: Long) = Unit
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }
}
