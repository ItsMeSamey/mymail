package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.res.Configuration
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeAnchoredDropdown
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownChoicePresentation
import smallthingz.ui.components.NativeDropdownFooter
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w224dp-h700dp-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeDropdownShortWindowTest {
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
            val theme = ControlTheme.resolve(context, false, NativeUiAppearance.Default)
                .withTypography(Density(1f, 2f), createFontFamilyResolver(context))
            NativeAnchoredDropdown.forChoiceAnchor(context, viewport, theme).use { chooser ->
                var commands = 0
                val didOpen = chooser.openChoices(anchor, DropdownContent("Folders", 0, listOf(0, 1)) {
                    if (it == 0) "Personal correspondence" else "Archive"
                }, NativeDropdownChoicePresentation(minimumWidthDp = 280, optionContent = { _, previous ->
                    context.homeOptionContent(previous?.leading ?: context.homeOptionIcon(Icons.Outlined.Inbox),
                        123, 2, previous)
                }, footer = NativeDropdownFooter("Manage folders", { context.homeOptionIcon(Icons.Outlined.Folder) }) {
                    commands++
                }), onTerminal = {}) { error("Opening and tapping the command must not commit a folder") }
                assertThat(didOpen, "Large fonts must still allow the two choice and command surfaces to open").isTrue()
                val overlay = viewport.getChildAt(1) as ViewGroup
                val wheel = overlay.getChildAt(1) as ViewGroup
                val footer = overlay.getChildAt(2)
                val command = overlay.choiceFooterCommand()
                await("The command must become reachable") { command.isFocusable && command.width > 0 }
                assertThat(command.height >= 48).isTrue()
                val row = (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<NativeDropdown<*>>()
                    .single { it.isSelected }
                assertThat(row.width).isEqualTo(224)
                assertThat(row.height >= 48 && footer.height >= 48).isTrue()
                assertThat(row.translationY + row.height <= footer.translationY).isTrue()
                assertThat(footer.translationY + footer.height <= viewport.height).isTrue()
                val badges = (0 until row.childCount).map(row::getChildAt).filterIsInstance<LinearLayout>().single()
                assertThat(badges.childCount).isEqualTo(2)
                assertThat((0 until badges.childCount).map(badges::getChildAt).all { it.height > 0 && it.width > 0 }).isTrue()
                assertThat(ViewCompat.getStateDescription(row)).isEqualTo("123 unread, 2 starred")
                recordHomeDropdownFrame(viewport, "home-folder-default-short-224dp-2x")
                val slotTop = row.translationY
                for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertThat(overlay.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_DOWN))).isTrue()
                }
                val previousLabel = context.getString(smallthingz.ui.R.string.native_dropdown_previous_option)
                await("The previous arrow must be visible above the browsed option") {
                    val children = (0 until wheel.childCount).map(wheel::getChildAt)
                    children.any { it.isShown && it.contentDescription == previousLabel } &&
                        children.filterIsInstance<NativeDropdown<*>>().any {
                            it.translationY == slotTop && it.createAccessibilityNodeInfo()?.contentDescription == "Archive"
                        }
                }
                recordHomeDropdownFrame(viewport, "home-folder-browsed-up-arrow-224dp-2x")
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
