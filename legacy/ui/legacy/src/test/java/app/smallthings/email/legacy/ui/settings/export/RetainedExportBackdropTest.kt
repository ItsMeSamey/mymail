package app.smallthings.email.legacy.ui.settings.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper
import androidx.appcompat.R as AppCompatR
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
    fun sameExportViewPaintsLightGrainThenBlackThenLightGrain() {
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
        NativeSettingsExportView(owner) {}.use { view ->
            val backdrop = view.background
            val original = pixels(backdrop)
            assertTrue(original.size > 1)
            owner.theme.setTo(dark.theme)
            view.bindAppearance()
            assertSame(backdrop, view.background)
            assertEquals(setOf(Color.BLACK), pixels(backdrop))
            owner.theme.setTo(light.theme)
            view.bindAppearance()
            assertSame(backdrop, view.background)
            assertEquals(original, pixels(backdrop))
        }
    }

    private fun pixels(drawable: Drawable): Set<Int> {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, image.width, image.height)
            drawable.draw(Canvas(image))
            val colors = IntArray(image.width * image.height)
            image.getPixels(colors, 0, image.width, 0, 0, image.width, image.height)
            return colors.toSet()
        } finally {
            image.recycle()
        }
    }
}
