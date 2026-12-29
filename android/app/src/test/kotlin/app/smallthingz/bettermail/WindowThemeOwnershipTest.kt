package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.text.view.ParagraphView
import java.time.Duration

/** The real Activity in an isolated synthetic Robolectric app; no mail JNI or accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowThemeOwnershipTest {
    @Test @Config(qualifiers = "w360dp-h640dp-night-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun darkWindowAndControlsHaveSolidBackdrops() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            settle()
            assertTrue(owner.dark)
            assertEquals(Color.BLACK, owner.palette.background)
            val root = owner.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            for (background in listOf(root.background, owner.toolbar.background)) {
                val bitmap = Bitmap.createBitmap(256, 48, Bitmap.Config.ARGB_8888)
                val bounds = background.copyBounds()
                background.setBounds(0, 0, bitmap.width, bitmap.height)
                try { background.draw(Canvas(bitmap)) } finally { background.bounds = bounds }
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertTrue("uniform black surface", pixels.all { it == Color.BLACK })
            }
            val connect = button(owner, "getConnect")
            val label = connect.label
            assertEquals("Add account", label.getText().toString())
            val ink = Bitmap.createBitmap(label.width, label.height, Bitmap.Config.ARGB_8888)
            label.draw(Canvas(ink))
            val coverage = (0 until ink.height).map { y ->
                (0 until ink.width).count { x -> Color.alpha(ink.getPixel(x, y)) > 0 }
            }
            assertTrue("label painted", coverage.any { it > 0 })
            assertTrue("no strip behind label", coverage.all { it < ink.width })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun signInStatusSurvivesEmptyAndMailboxRendersUntilWorkEnds() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            settle()
            assertFalse(MailEngine.available)
            val root = owner.findViewById<ViewGroup>(android.R.id.content)
            // Only exercise the presentation state, with no lease or browser request.
            MainActivity::class.java.getDeclaredField("authorizing").apply {
                isAccessible = true
                setBoolean(owner, true)
            }
            owner.model.busy.value = true
            owner.model.page.value = org.json.JSONObject()
            settle()
            fun status() = descendants(root).filterIsInstance<android.widget.TextView>()
                .single { it.isShown && it.text.toString() == "Waiting for sign-in" }
            val waiting = status()
            val cancel = descendants(root).filterIsInstance<NativeMaterialButtonView>()
                .single { it.isShown && it.label.getText().toString() == "Cancel" }
            assertTrue(waiting.width > 0 && cancel.isEnabled)
            owner.model.page.value = org.json.JSONObject("""{"folders":[{"id":0,"name":"Inbox","key":"INBOX"}],"folder":0,"rows":[]}""")
            settle()
            assertSame(waiting, status())
            assertTrue(cancel.isShown)
            owner.model.busy.value = false
            settle()
            assertFalse(waiting.isShown)
            assertFalse(cancel.isShown)
        } finally { controller.pause().stop().destroy() }
    }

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
                assertModalResources(first, theme)
                controller.windowFocusChanged(true)
                var undone = 0
                first.notice("Synthetic feedback") { ++undone }
                first.notice("Background status")
                settle()
                val undo = descendants(first.findViewById<ViewGroup>(android.R.id.content))
                    .filterIsInstance<NativeSettingsRow>().single { it.valueView.text.toString() == "Undo" }
                assertEquals("Synthetic feedback", undo.titleView.text.toString())
                val rowPalette = NativeSettingsRow::class.java.getDeclaredField("appliedPalette").apply { isAccessible = true }
                assertSame(theme.palette.settingsControls, rowPalette.get(undo))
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
                assertModalResources(next, next.controls)
                assertEquals(1, undone)
            } finally {
                controller.pause().stop().destroy()
                settle()
            }
        } finally {
            setScale.invoke(null, oldScale)
        }
    }
    private fun assertModalResources(owner: MainActivity, theme: ControlTheme) {
        var confirmed = 0
        var dismissed = 0
        val sheet = MailSheet(owner).setTitle("Synthetic choice")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm fixture") { _, _ -> ++confirmed }
            .setOnDismissListener { ++dismissed }.show()
        try {
            val native = MailSheet::class.java.getDeclaredField("sheet").apply { isAccessible = true }
                .get(sheet) as NativeActionSheet
            assertSame(theme.textDensity, native.style.textDensity)
            assertSame(theme.sharedFontResolver, native.style.sharedFontResolver)
            settle()
            val decor = requireNotNull(native.window).decorView as ViewGroup
            val actions = descendants(decor).filterIsInstance<NativeMaterialButtonView>().toList()
            val accept = actions.single { it.label.getText() == "Confirm fixture" }
            val cancel = actions.single { it.label.getText() == "Cancel" }
            assertTrue(accept.isAttachedToWindow && cancel.isAttachedToWindow)
            assertTypography(accept, theme)
            assertTypography(cancel, theme)
            val bounds = android.graphics.Rect()
            repeat(24) { if (!accept.getGlobalVisibleRect(bounds) || bounds.height() != accept.height) settle() }
            assertTrue(native.acceptsContentActions)
            assertTrue(accept.performClick())
            repeat(24) { if (native.isShowing || confirmed == 0) settle() }
            assertEquals(1, confirmed)
            assertEquals(1, dismissed)
            assertFalse(native.isShowing)
        } finally {
            sheet.dismiss()
        }

        // Secure owner admission still protects the actual sheet window.
        owner.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        try {
            val secure = MailSheet(owner).setTitle("Synthetic protected sheet").setPositiveButton("Done", null).show()
            try {
                assertTrue(requireNotNull(secure.window).attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            } finally {
                secure.dismiss()
            }
        } finally {
            owner.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
