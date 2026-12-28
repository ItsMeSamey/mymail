package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.view.ParagraphView
import java.time.Duration

/** The real Activity in an isolated synthetic Robolectric app; no mail JNI or accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowThemeOwnershipTest {
    @Test fun oneConfiguredWindowSnapshotOwnsActualButtonsAndRecreatesWithModel() {
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val getScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply { isAccessible = true }
        val oldScale = getScale.invoke(null) as Float
        setScale.invoke(null, 0f)
        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
            try {
                // Test fixture must not have a native online backend available.
                assertFalse(MailEngine.available)
                settle()
                val first = controller.get()
                val model = first.model
                assertTrue(model.accounts.value.isEmpty())
                val theme = first.controls
                assertWindowResources(first, theme)
                val connect = button(first, "getConnect")
                val compose = button(first, "getCompose")
                assertTrue(connect.isAttachedToWindow && compose.isAttachedToWindow)
                assertTypography(connect, theme)
                assertTypography(compose, theme)
                var undone = 0
                first.notice("Synthetic feedback") { ++undone }
                settle()
                val undo = descendants(first.findViewById<ViewGroup>(android.R.id.content))
                    .filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == "Undo" }
                assertTypography(undo, theme)
                assertTrue(undo.performClick())
                assertEquals(1, undone)
                settle()

                // No user account or sign-in; retain the actual model/route across
                // the normal Activity configuration recreation path.
                model.route = "settings"
                val nextConfig = Configuration(first.resources.configuration).apply {
                    fontScale = 1.25f
                    densityDpi = 240
                }
                controller.configurationChange(nextConfig)
                settle()
                val next = controller.get()
                assertNotSame(first, next)
                assertSame(model, next.model)
                assertEquals("settings", model.route)
                assertNotSame(theme, next.controls)
                assertWindowResources(next, next.controls)
                assertEquals(next.resources.configuration.fontScale, next.controls.textDensity.fontScale, .001f)
                assertEquals(next.resources.displayMetrics.density, next.controls.textDensity.density, .001f)
                assertTypography(button(next, "getCompose"), next.controls)
                assertEquals(1, undone)
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            setScale.invoke(null, oldScale)
        }
    }
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun assertWindowResources(activity: MainActivity, theme: ControlTheme) {
        assertSame(theme, activity.controls)
        assertSame(theme.palette, activity.palette)
        assertEquals(theme.textDensity.density, activity.resources.displayMetrics.density, .001f)
        assertEquals(theme.textDensity.fontScale, activity.resources.configuration.fontScale, .001f)
        assertEquals(activity.dp(48), (48 * theme.textDensity.density + .5f).toInt())
    }
    private fun button(activity: MainActivity, getter: String): NativeMaterialButtonView =
        MainActivity::class.java.getDeclaredMethod(getter).apply { isAccessible = true }
            .invoke(activity) as NativeMaterialButtonView

    private fun assertTypography(button: NativeMaterialButtonView, theme: ControlTheme) {
        val density = NativeMaterialButtonView::class.java.getDeclaredField("density").apply { isAccessible = true }
        val labelDensity = ParagraphView::class.java.getDeclaredField("density").apply { isAccessible = true }
        val resolver = ParagraphView::class.java.getDeclaredField("fontResolver").apply { isAccessible = true }
        assertSame(theme.textDensity, density.get(button))
        assertSame(theme.textDensity, labelDensity.get(button.label))
        assertSame(theme.sharedFontResolver, resolver.get(button.label))
    }
    private fun descendants(root: ViewGroup): Sequence<View> = sequence {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            yield(child)
            if (child is ViewGroup) yieldAll(descendants(child))
        }
    }
}
