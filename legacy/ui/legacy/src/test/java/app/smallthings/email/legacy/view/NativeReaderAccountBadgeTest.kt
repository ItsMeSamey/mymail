package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeR
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class NativeReaderAccountBadgeTest : RobolectricTest() {
    @Test
    fun lightThemeBadgeKeepsAccountTextReadable() {
        checkBadge(Configuration.UI_MODE_NIGHT_NO)
    }

    @Test
    fun darkThemeBadgeKeepsAccountTextReadable() {
        checkBadge(Configuration.UI_MODE_NIGHT_YES)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    private fun checkBadge(nightMode: Int) {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(application.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
        }
        val context = ContextThemeWrapper(
            application.createConfigurationContext(configuration),
            ThemeR.style.Theme2_Main_DayNight,
        )
        assertEquals(nightMode == Configuration.UI_MODE_NIGHT_YES, context.nativeThemeIsDark())
        val badge = NativeReaderAccountBadge(context).apply {
            text = "Preview account"
            setTextColor(Color.WHITE)
        }
        assertEquals(nightMode, badge.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        // Rebind the same label, including a final light accent after a dark accent.
        for ((fill, expectedInk) in listOf(
            Color.WHITE to Color.BLACK,
            Color.rgb(35, 55, 75) to Color.WHITE,
            Color.rgb(255, 235, 59) to Color.BLACK,
        )) {
            badge.setAccountColor(fill)
            assertEquals(expectedInk, badge.currentTextColor)
            assertTrue(ColorUtils.calculateContrast(badge.currentTextColor, fill) >= 4.5)
            assertFalse(badge.isClickable)
            assertFalse(badge.isFocusable)
            val node = badge.createAccessibilityNodeInfo()
            assertEquals("Preview account", node.text.toString())
            assertFalse(node.isClickable)
            assertEquals(0, node.childCount)
        }
    }
}
