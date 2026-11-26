package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeR
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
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
