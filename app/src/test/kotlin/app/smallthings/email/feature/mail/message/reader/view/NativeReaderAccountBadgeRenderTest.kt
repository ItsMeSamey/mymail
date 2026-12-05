package app.smallthings.email.legacy.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R as ThemeR
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeWindowBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeReaderAccountBadgeRenderTest {
    @Test
    fun accountBadgePaintMatchesSharedForegroundGrainInsideRoundedBounds() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), ThemeR.style.Theme2_Main_DayNight)
        val fill = Color.rgb(35, 75, 150)
        val badge = NativeReaderAccountBadge(context).apply { setAccountColor(fill); layout(0, 0, 128, 48) }
        val expected = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        val reference = NativeWindowBackdrop.foreground(fill, context.nativeThemeIsDark()).apply {
            setBounds(0, 0, 128, 48)
            draw(Canvas(expected))
        }
        val actual = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(actual)
        badge.draw(canvas)
        assertEquals(Color.TRANSPARENT, actual.getPixel(0, 0))
        // The first frame starts the shared window-paper worker. Its full-period texture
        // must converge to the same reference on every sampled pixel of the settled badge.
        val settleDeadline = System.nanoTime() + 5_000_000_000L
        fun matches() = (32..95).all { x -> (12..35).all { y -> actual.getPixel(x, y) == expected.getPixel(x, y) } }
        while (!matches() && System.nanoTime() < settleDeadline) {
            Thread.sleep(10)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            reference.draw(Canvas(expected))
            actual.eraseColor(Color.TRANSPARENT)
            badge.draw(canvas)
        }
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
