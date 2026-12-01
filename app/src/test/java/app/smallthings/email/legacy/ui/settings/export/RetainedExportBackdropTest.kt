package app.smallthings.email.legacy.ui.settings.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper
import androidx.appcompat.R as AppCompatR
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RetainedExportBackdropTest {
    @Test
    fun retainedExportBackdropMatchesSharedGrainAcrossLightDarkLight() {
        NoiseTexture.prepare()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null) {
            check(System.nanoTime() < deadline) { "Background grain did not become ready" }
            Thread.sleep(10)
        }
        val base: Context = ApplicationProvider.getApplicationContext()
        val light = ContextThemeWrapper(base, AppCompatR.style.Theme_AppCompat_Light)
        val dark = ContextThemeWrapper(base, AppCompatR.style.Theme_AppCompat)
        val owner = ContextThemeWrapper(base, AppCompatR.style.Theme_AppCompat_Light)
        val expectedLight = freshPagePixels(light, darkTheme = false)
        val expectedDark = freshPagePixels(dark, darkTheme = true)
        assertFalse("Light and dark shared pages must differ", expectedLight.contentEquals(expectedDark))
        NativeSettingsExportView(owner) {}.use { view ->
            val backdrop = view.background
            val original = pixels(backdrop)
            assertArrayEquals("Initial light shared page", expectedLight, original)
            owner.theme.setTo(dark.theme)
            view.bindAppearance()
            assertSame(backdrop, view.background)
            assertArrayEquals("Retained page after dark rebind", expectedDark, pixels(backdrop))
            owner.theme.setTo(light.theme)
            view.bindAppearance()
            assertSame(backdrop, view.background)
            assertArrayEquals("Light grain round trip", original, pixels(backdrop))
        }
    }

    private fun freshPagePixels(context: Context, darkTheme: Boolean): IntArray {
        val ui = context.reverbUiEnvironment()
        assertEquals(darkTheme, ui.darkTheme)
        val sample = pixels(ui.appearance.backdrops.pageBackground(ui.colors))
        assertTrue("Shared page is opaque", sample.all { Color.alpha(it) == 255 })
        assertTrue("Shared page has visible grain", sample.any { it != sample.first() })
        return sample
    }

    private fun pixels(drawable: Drawable): IntArray {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, image.width, image.height)
            drawable.draw(Canvas(image))
            val colors = IntArray(image.width * image.height)
            image.getPixels(colors, 0, image.width, 0, 0, image.width, image.height)
            return colors
        } finally {
            image.recycle()
        }
    }
}
