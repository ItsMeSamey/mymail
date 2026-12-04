package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.descendants
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import org.smallthingz.ui.ChoiceAction

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w224dp-h700dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeDropdownShortWindowTest {
    private fun assertPaintedContent(viewport: View, views: Map<String, View>) {
        val bitmap = Bitmap.createBitmap(viewport.width, viewport.height, Bitmap.Config.ARGB_8888)
        val origin = IntArray(2).also(viewport::getLocationOnScreen)
        try {
            viewport.draw(Canvas(bitmap))
            for ((label, view) in views) {
                val location = IntArray(2).also(view::getLocationOnScreen)
                val x = location[0] - origin[0]
                val y = location[1] - origin[1]
                val area = Rect(x, y, x + view.width, y + view.height)
                if (label.endsWith(" count") && view is android.widget.TextView) {
                    if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) area.right -= view.compoundPaddingRight
                    else area.left += view.compoundPaddingLeft
                    println("COUNT $label text=${view.text} rect=$area size=${view.width}x${view.height} scroll=${view.scrollX},${view.scrollY} color=${view.currentTextColor} gravity=${view.gravity} textSize=${view.textSize} layout=${view.layout?.width}/${view.layout?.getLineLeft(0)}/${view.layout?.getLineRight(0)}")
                }
                if (label == "previous arrow") {
                    val center = area.centerX()
                    area.left = center - 5
                    area.right = center + 5
                    area.top += 3
                    area.bottom -= 3
                }
                assertThat(area.intersect(0, 0, bitmap.width, bitmap.height), "$label at $area must intersect the mounted viewport").isTrue()
                var ink = 0
                var surface = 0
                for (row in area.top until area.bottom) {
                    for (column in area.left until area.right) {
                        val pixel = bitmap.getPixel(column, row)
                        if (Color.alpha(pixel) < 245) continue
                        if (Color.red(pixel) < 110) ink++
                        if (Color.red(pixel) > 210) surface++
                    }
                }
                val minimumInk = if (label.endsWith(" count")) 10 else 3
                val minimumSurface = if (label == "previous arrow") area.width() * area.height() / 2 else 9
                assertThat(ink >= minimumInk && surface >= minimumSurface, "$label must paint contrasting ink and surface at $area (ink=$ink surface=$surface)").isTrue()
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h700dp-notnight-mdpi")
    fun darkWindowRetainsItsInkAndDetachingTheAnchorDiscardsBrowsing() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val paused = ShadowChoreographer.isPaused()
        try {
            ShadowChoreographer.setPaused(false)
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Dark) }
            controller.create()
            val anchor = View(activity)
            val content = FrameLayout(activity).apply {
                addView(anchor, FrameLayout.LayoutParams(96, 56))
            }
            activity.setContentView(content)
            controller.start().postCreate(null).resume().postResume().visible()
            controller.windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            val host = activity.findViewById<FrameLayout>(android.R.id.content)
            val delivered = mutableListOf<Int>()
            MailChoiceDropdown(anchor).use { chooser ->
                chooser.show(MailChoiceValues("Folders", 0, listOf(0, 1)) { if (it == 0) "Inbox" else "Archive" },
                    MailChoiceRows(280, { _, _ -> null })) { delivered += it }
                assertThat(chooser.isShowing).isTrue()
                val overlay = host.descendants.filterIsInstance<ViewGroup>().single { it.accessibilityPaneTitle == "Folders" }
                val label = overlay.descendants.filterIsInstance<android.widget.TextView>().single { it.text == "Inbox" }
                val material = org.smallthingz.ui.NativeSurfaceMaterial
                assertThat(label.currentTextColor).isEqualTo(material.color(activity, true, material.NEUTRAL_INK))
                overlay.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                overlay.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
                assertThat(delivered).isEqualTo(emptyList<Int>())
                content.removeView(anchor)
                content.addView(anchor, FrameLayout.LayoutParams(96, 56))
                assertThat(chooser.isShowing).isEqualTo(false)
                overlay.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                assertThat(delivered).isEqualTo(emptyList<Int>())
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(paused)
        }
    }

    @Test fun oneCurrentFolderRetainsItsIndependentCommandWithoutReselectingTheFolder() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val paused = ShadowChoreographer.isPaused()
        try {
            ShadowChoreographer.setPaused(false)
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val anchor = View(activity)
            activity.setContentView(FrameLayout(activity).apply {
                addView(anchor, FrameLayout.LayoutParams(96, 56))
            })
            controller.start().postCreate(null).resume().postResume().visible()
            controller.windowFocusChanged(true)
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(64))
            val host = activity.findViewById<FrameLayout>(android.R.id.content)
            var selected = 0
            var managed = 0
            val values = MailChoiceValues("Folders", 1, listOf(1)) { "Inbox" }
            MailChoiceDropdown(anchor).use { chooser ->
                fun open(footer: ChoiceAction?) {
                    chooser.show(values, MailChoiceRows(240, { _, _ -> null }, footer)) { selected++ }
                }
                val manage = ChoiceAction("Manage folders", { null }) { managed++ }
                open(null)
                assertThat(chooser.isShowing).isEqualTo(false)
                open(manage)
                assertThat(chooser.isShowing).isTrue()
                activity.onBackPressedDispatcher.onBackPressed()
                main.idleFor(Duration.ofMillis(500))
                assertThat(selected).isEqualTo(0)
                assertThat(managed).isEqualTo(0)
                open(manage)
                main.idleFor(Duration.ofMillis(500))
                val command = host.descendants.single { it.isClickable && it.contentDescription == "Manage folders" }
                assertThat(command.performClick()).isTrue()
                assertThat(managed).isEqualTo(1)
                assertThat(selected).isEqualTo(0)
                assertThat(chooser.isShowing).isEqualTo(false)
                command.performClick()
                assertThat(managed).isEqualTo(1)
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(paused)
        }
    }

    @Test fun largeTextLeavesCountsAndFooterReachableInAShortViewport() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val looper = shadowOf(Looper.getMainLooper())
        fun await(message: String, ready: () -> Boolean) {
            repeat(100) {
                if (ready()) return
                looper.idleFor(Duration.ofMillis(16))
            }
            assertThat(ready(), message).isTrue()
        }
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(false)
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val configuration = Configuration(activity.resources.configuration).apply { fontScale = 2f }
            val context = ContextThemeWrapper(activity.createConfigurationContext(configuration), R.style.Theme_Email_Light)
            val anchor = View(context)
            val viewport = FrameLayout(context).apply {
                addView(anchor, FrameLayout.LayoutParams(48, 48, Gravity.TOP or Gravity.START).apply { topMargin = 8 })
            }
            activity.setContentView(FrameLayout(activity).apply {
                addView(viewport, FrameLayout.LayoutParams(224, 190, Gravity.TOP or Gravity.START))
            })
            controller.start().postCreate(null).resume().postResume().visible()
            await("The hosted 224 × 190dp viewport must be attached") { anchor.isAttachedToWindow && viewport.height == 190 }
            controller.windowFocusChanged(true)
            ShadowChoreographer.setPaused(true)
            MailChoiceDropdown(anchor, viewport).use { chooser ->
                var commands = 0
                chooser.show(MailChoiceValues("Folders", 0, listOf(0, 1)) {
                    if (it == 0) "Personal correspondence" else "Archive"
                }, MailChoiceRows(minimumWidthDp = 280, optionContent = { _, previous ->
                    context.homeOptionContent(previous?.leading ?: context.homeOptionIcon(Icons.Outlined.Inbox),
                        123, 2, previous)
                }, footer = ChoiceAction("Manage folders", { context.homeOptionIcon(Icons.Outlined.Folder) }) {
                    commands++
                }), onTerminal = {}) { error("Opening and tapping the command must not commit a folder") }
                assertThat(chooser.isShowing, "Large fonts must still allow the two choice and command surfaces to open").isTrue()
                val overlay = viewport.getChildAt(1) as ViewGroup
                val wheel = overlay.getChildAt(1) as ViewGroup
                val footer = overlay.getChildAt(2)
                val command = overlay.choiceFooterCommand()
                await("The command must become reachable") { command.isFocusable && command.width > 0 }
                assertThat(command.height >= 48).isTrue()
                val row = (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<ViewGroup>()
                    .single { it.isSelected }
                assertThat(row.width).isEqualTo(224)
                assertThat(row.height >= 48 && footer.height >= 48).isTrue()
                assertThat(wheel.y + row.y + row.height <= footer.y).isTrue()
                assertThat(footer.y + footer.height <= viewport.height).isTrue()
                val badges = (0 until row.childCount).map(row::getChildAt).filterIsInstance<org.smallthingz.ui.ChoiceCounts>().single()
                assertThat(badges.childCount).isEqualTo(2)
                assertThat((0 until badges.childCount).map(badges::getChildAt).all { it.height > 0 && it.width > 0 }).isTrue()
                assertThat(ViewCompat.getStateDescription(row)).isEqualTo("123 unread, 2 starred")
                recordHomeDropdownFrame(viewport, "home-folder-default-short-224dp-2x")
                val slotTop = wheel.y + row.y
                for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertThat(overlay.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                }
                val previousLabel = context.getString(R.string.mcp_previous)
                await("The previous arrow must be visible above the browsed option") {
                    val children = (0 until wheel.childCount).map(wheel::getChildAt)
                    (0 until overlay.childCount).map(overlay::getChildAt).any { it.isShown && it.contentDescription == previousLabel } &&
                        children.filterIsInstance<ViewGroup>().any {
                            wheel.top + it.top == slotTop.toInt() && it.createAccessibilityNodeInfo()?.contentDescription == "Archive"
                        }
                }
                val archive = (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<ViewGroup>()
                    .single { it.isShown && it.contentDescription == "Archive" }
                assertThat(wheel.y + archive.y, "The announced sole row must occupy the opening slot in this frame").isEqualTo(slotTop)
                val counts = archive.descendants.filterIsInstance<org.smallthingz.ui.ChoiceCounts>().single()
                val previous = (0 until overlay.childCount).map(overlay::getChildAt)
                    .single { it.isShown && it.contentDescription == previousLabel }
                recordHomeDropdownFrame(viewport, "home-folder-browsed-up-arrow-224dp-2x")
                val painted = mapOf(
                    "folder icon" to archive.descendants.filterIsInstance<android.widget.ImageView>().single(),
                    "Archive label" to archive.descendants.filterIsInstance<android.widget.TextView>().single { it.text == "Archive" },
                    "unread count" to counts.getChildAt(0),
                    "starred count" to counts.getChildAt(1),
                    "previous arrow" to previous,
                )
                assertPaintedContent(viewport, painted)
                looper.idleFor(Duration.ofMillis(320))
                recordHomeDropdownFrame(viewport, "home-folder-browsed-up-arrow-settled-224dp-2x")
                assertPaintedContent(viewport, painted)
                assertThat(command.performClick()).isTrue()
                assertThat(commands).isEqualTo(1)
            }
        } finally {
            controller.close()
            ShadowChoreographer.setPaused(previousPause)
            ShadowChoreographer.setFrameDelay(previousDelay)
        }
    }
}
