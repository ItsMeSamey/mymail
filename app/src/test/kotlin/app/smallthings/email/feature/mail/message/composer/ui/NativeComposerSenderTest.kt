package app.smallthings.email.legacy.ui.compose

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.ui.identity.IdentityFormatter
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.time.Duration
import kotlin.math.abs
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeDropdown

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeComposerSenderTest {
    @Test
    fun senderOptionsShowOnlyAddressesAndRetainTheChosenIdentityOnReopen() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        val host = FrameLayout(activity)
        activity.setContentView(host)
        val from = TextView(activity).apply { text = "From" }
        val value = TextView(activity)
        host.addView(from)
        host.addView(value)
        val email = "member@example.invalid"
        val first = Identity(name = email, description = email, email = email, signature = "First signature")
        val alternate = Identity(name = "Other sender", email = email, signature = "Second signature", replyTo = email)
        val different = Identity(email = "another@example.invalid")
        val account = UiFakeLegacyAccount.create(email = email, identities = listOf(first, first.copy(), different))
        val second = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), identities = listOf(alternate, Identity()))
        var selected = first
        lateinit var control: NativeComposerIdentityDropdown
        control = NativeComposerIdentityDropdown(host, from, value, FakeLegacyAccountManager(listOf(account, second)),
            IdentityFormatter(), { true }) { owner, identity ->
            assertThat(owner.id).isEqualTo(second.id)
            selected = identity
            control.bind(owner, identity)
        }
        val oldPause = ShadowChoreographer.isPaused()
        val oldDelay = ShadowChoreographer.getFrameDelay()
        val frame = Duration.ofMillis(16)
        fun awaitFrame(ready: () -> Boolean) {
            repeat(50) { if (ready()) return else shadowOf(Looper.getMainLooper()).idleFor(frame) }
            check(ready())
        }
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(frame)
            control.bind(account, first)
            val anchor = host.descendants.filterIsInstance<NativeDropdown<*>>().single()
            awaitFrame { anchor.isShown && anchor.width > 0 && !anchor.isLayoutRequested }
            assertThat(value.text.toString()).isEqualTo(email)
            val window = activity.findViewById<FrameLayout>(android.R.id.content)
            fun open(): Pair<ViewGroup, List<NativeDropdown<*>>> {
                assertThat(anchor.performClick()).isTrue()
                val pane = window.getChildAt(window.childCount - 1) as ViewGroup
                val rows = pane.descendants.filterIsInstance<NativeDropdown<*>>().toList()
                return pane to rows
            }
            val (pane, rows) = open()
            assertThat(rows.map { it.createAccessibilityNodeInfo().contentDescription.toString() }.sorted())
                .isEqualTo(listOf(email, email, different.email!!).sorted())
            val active = rows.single { it.isSelected }
            val alias = rows.single { !it.isSelected && it.createAccessibilityNodeInfo().contentDescription == email }
            val steps = rows.indexOf(alias) - rows.indexOf(active)
            val direction = if (steps < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
            repeat(abs(steps)) {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertThat(pane.dispatchKeyEvent(KeyEvent(action, direction))).isTrue()
                }
            }
            val origin = IntArray(2).also(anchor::getLocationOnScreen)
            awaitFrame {
                alias.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                    IntArray(2).also(alias::getLocationOnScreen).contentEquals(origin)
            }
            assertThat(alias.performClick()).isTrue()
            assertThat(selected).isEqualTo(alternate)
            awaitFrame { pane.parent == null }
            val reopened = open().second
            assertThat(reopened.single { it.isSelected }.createAccessibilityNodeInfo().contentDescription.toString()).isEqualTo(email)
            // The wheel can omit offscreen rows when the selected sender is at its end.
            val bound = ReflectionHelpers.getField<DropdownContent<*>>(anchor, "content")
            assertThat(bound.options.size).isEqualTo(3)
            assertThat(bound.options.indexOf(bound.selected)).isEqualTo(2)
        } finally {
            control.close()
            ShadowChoreographer.setFrameDelay(oldDelay)
            ShadowChoreographer.setPaused(oldPause)
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }
}
