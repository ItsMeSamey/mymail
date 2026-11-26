package app.smallthings.email.legacy.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeR
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeReaderAccountBadgeRenderTest {
    @Test
    fun accountBadgePaintMatchesSharedForegroundGrainInsideRoundedBounds() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), ThemeR.style.Theme2_Main_DayNight)
        NoiseTexture.prepare()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) != null)

        val fill = Color.rgb(35, 75, 150)
        val badge = NativeReaderAccountBadge(context).apply { setAccountColor(fill); layout(0, 0, 128, 48) }
        val expected = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        NativeForeground.foregroundBackground(context.reverbUiEnvironment().colors.pageControls, fill).apply {
            setBounds(0, 0, 128, 48)
            draw(Canvas(expected))
        }
        val actual = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        badge.draw(Canvas(actual))
        val tones = mutableSetOf<Int>()
        for (x in 32..95) for (y in 12..35) {
            val pixel = actual.getPixel(x, y)
            tones.add(pixel)
            assertEquals(expected.getPixel(x, y), pixel)
        }
        assertTrue("Opaque badge must visibly carry the selected foreground grain", tones.size > 1)
        assertEquals(Color.TRANSPARENT, actual.getPixel(0, 0))
    }
}
