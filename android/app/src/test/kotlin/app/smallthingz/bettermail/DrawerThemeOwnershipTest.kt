package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.components.NativeAnchoredDropdown
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.email.MailAccountCounts
import smallthingz.ui.email.NativeMailDrawer
import smallthingz.ui.email.NativeMailToolbar
import java.time.Duration

/** Actual Activity toolbar, actual account/folder choice popup and synthetic receipt only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class DrawerThemeOwnershipTest {
    @Test fun accountChangesRetireStaleChoicesAndUnifiedKeepsFolderOrder() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            controller.windowFocusChanged(true)
            settle()
            val toolbar = owner.toolbar
            toolbar.setNavigationIcon(android.R.drawable.ic_menu_more)
            toolbar.setNavigationOnClickListener { }
            toolbar.setHeading("Fixture", "Inbox")
            NativeMailDrawer(toolbar, owner.controls).use { drawer ->
                val page = Any()
                drawer.bind("First", {}, page)
                layout(owner)
                val labels = mutableListOf("First · server", "Second · Sign in")
                val picked = mutableListOf<Int>()
                fun show() {
                    drawer.accounts(labels, labels.indexOf("First · server"), counts = {
                        check(it == labels.size || !labels[it].endsWith("Sign in"))
                        MailAccountCounts()
                    }, add = { fail() }, unified = { picked.add(99) }, select = { picked.add(it) })
                    repeat(8) { settle() }
                }
                show()
                val unified = option(owner, "Unified inbox")
                val first = option(owner, "First")
                val pending = option(owner, "Sign in · Second")
                assertTrue(unified.y < first.y && first.y < pending.y)
                labels.reverse()
                drawer.onAccountsChanged(labels)
                assertFalse(drawer.isShowing)
                pending.performClick()
                assertTrue(picked.isEmpty())
                show()
                val replacement = option(owner, "Sign in · Second")
                assertTrue(replacement.y < option(owner, "First").y)
                assertTrue(replacement.performClick())
                repeat(8) { settle() }
                assertEquals(listOf(0), picked)
                show()
                val old = option(owner, "Unified inbox")
                drawer.bind("Unified inbox", {}, page)
                assertFalse(drawer.isShowing)
                old.performClick()
                assertEquals(listOf(0), picked)
                layout(owner)
                drawer.folders(page, listOf("Inbox", "Sent", "Drafts"), 1, { 0 }) { picked.add(it) }
                repeat(8) { settle() }
                val inbox = option(owner, "Inbox")
                assertTrue(inbox.y < option(owner, "Sent").y)
                drawer.bind("Unified inbox", {}, Any())
                assertFalse(drawer.isShowing)
                inbox.performClick()
                assertEquals(listOf(0), picked)
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun allDrawerChoicesUseTheOwnerAndDefaultStillWorks() {
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).apply { isAccessible = true }
        val getScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply { isAccessible = true }
        val oldScale = getScale.invoke(null) as Float
        setScale.invoke(null, 0f)
        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
            try {
                val owner = controller.get()
                assertFalse(MailEngine.available)
                assertTrue(owner.model.accounts.value.isEmpty())
                settle()
                controller.windowFocusChanged(true)
                settle()
                val drawer = owner.javaClass.getDeclaredMethod("getDrawer").apply { isAccessible = true }.invoke(owner) as NativeMailDrawer
                val toolbar = owner.toolbar
                val theme = owner.controls
                val page = Any()
                toolbar.setNavigationIcon(android.R.drawable.ic_menu_more)
                toolbar.setNavigationOnClickListener { }
                toolbar.setHeading("Fixture mailbox", "Inbox")
                drawer.bind("fixture@example.invalid", { }, page)
                layout(owner)
                var selected = -1
                var unread = 7L
                fun accounts(target: NativeMailDrawer) = target.accounts(listOf("fixture@example.invalid · server.invalid", "other@example.invalid · server.invalid"), 0,
                    counts = { MailAccountCounts(unread + it, 3L + it) }, add = { selected = 99 }, unified = { selected = 88 }, select = { selected = it })
                accounts(drawer)
                settle()
                val account = popup(drawer,"accountMenu")
                assertTheme(account,theme)
                assertSame(theme.palette,field<Any>(drawer,"colors"))
                val first = option(owner,"fixture@example.invalid")
                assertEquals("7 unread in Inbox, 3 starred", ViewCompat.getStateDescription(first).toString())
                unread = 12
                drawer.refreshAccountCounts()
                settle()
                assertSame(first, option(owner,"fixture@example.invalid"))
                assertEquals("12 unread in Inbox, 3 starred", ViewCompat.getStateDescription(first).toString())
                assertTrue(option(owner,"other@example.invalid").performClick())
                repeat(24) { if (account.isShowing || selected != 1) settle() }
                assertEquals(1,selected)
                assertFalse(account.isShowing)

                toolbar.setNavigationIcon(null as android.graphics.drawable.Drawable?)
                layout(owner)
                selected = -1
                accounts(drawer)
                settle()
                val fallback = popup(drawer,"fallbackMenu")
                assertTheme(fallback,theme)
                drawer.close()
                assertFalse(fallback.isShowing)
                assertEquals(-1,selected)

                toolbar.setHeading("Fixture mailbox", "Inbox")
                drawer.bind("fixture@example.invalid", { },page)
                layout(owner)
                var folder = -1
                drawer.folders(page,listOf("Inbox","Archive"),0,{ if (it==0) 4 else 0 }) { folder=it }
                settle()
                val folders = popup(drawer,"folderMenu")
                assertTheme(folders,theme)
                assertEquals("4 unread",ViewCompat.getStateDescription(option(owner,"Inbox")).toString())
                assertTrue(option(owner,"Archive").performClick())
                repeat(24) { if (folders.isShowing || folder != 1) settle() }
                assertEquals(1,folder)
                assertFalse(folders.isShowing)

                // Existing one-argument API continues to own an equivalent independent default theme.
                val legacy = NativeMailDrawer(toolbar)
                toolbar.setNavigationIcon(android.R.drawable.ic_menu_more)
                toolbar.setNavigationOnClickListener { }
                legacy.bind("fixture@example.invalid", { },page)
                layout(owner)
                accounts(legacy)
                settle()
                val defaultPopup = popup(legacy,"accountMenu")
                assertEquals(theme.palette,field<Any>(defaultPopup,"colors"))
                val metrics = field<smallthingz.ui.unit.Density>(defaultPopup,"density")
                assertEquals(theme.textDensity.density,metrics.density,0f)
                assertEquals(theme.textDensity.fontScale,metrics.fontScale,0f)
                assertEquals("12 unread in Inbox, 3 starred", ViewCompat.getStateDescription(option(owner,"fixture@example.invalid")).toString())
                legacy.close()
                assertFalse(defaultPopup.isShowing)
                drawer.close()
            } finally { controller.pause().stop().destroy() }
        } finally { setScale.invoke(null, oldScale) }
    }
    private fun popup(drawer:NativeMailDrawer,name:String):NativeAnchoredDropdown {
        val choice = field<Any>(drawer,name)
        val popup = field<NativeAnchoredDropdown?>(choice,"dropdown")
        assertNotNull("$name must open a real native popup",popup)
        assertTrue(popup!!.isShowing)
        return popup
    }
    private fun assertTheme(popup:NativeAnchoredDropdown,theme:ControlTheme) {
        assertSame("actual popup palette must be the owner snapshot",theme.palette,field<Any>(popup,"colors"))
        assertSame(theme.textDensity,field<Any>(popup,"density"))
        assertSame(theme.sharedFontResolver,field<Any>(popup,"resolver"))
    }
    private fun option(owner:MainActivity,label:String):NativeDropdown<*> {
        val root = owner.findViewById<ViewGroup>(android.R.id.content)
        return descendants(root).filterIsInstance<NativeDropdown<*>>().single { row ->
            row.createAccessibilityNodeInfo().let { info ->
                try { info.contentDescription?.toString() == label && row.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES }
                finally { info.recycle() }
            }
        }
    }
    private fun layout(owner:MainActivity) {
        val root = owner.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY))
        root.layout(0,0,360,640)
        settle()
    }
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner:Any,name:String):T = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
    private fun descendants(root:ViewGroup):Sequence<View> = sequence {
        for (i in 0 until root.childCount) {
            val child=root.getChildAt(i); yield(child)
            if (child is ViewGroup) yieldAll(descendants(child))
        }
    }
}
