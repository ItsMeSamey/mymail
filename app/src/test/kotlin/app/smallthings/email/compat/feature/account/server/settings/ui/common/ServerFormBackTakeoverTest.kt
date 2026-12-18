package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.BackEventCompat
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.time.Duration
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.NativeChoiceField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ServerFormBackTakeoverTest {
    @Test
    fun openAndRetiredPickerBothFenceTheOlderFormGesture() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().windowFocusChanged(true).use { controller ->
            val activity = controller.get()
            var formBacks = 0
            val selections = mutableListOf<String>()
            val options = listOf("mobile", "desktop", "custom")
            val form = NativeServerForm(activity, "Client identity", activity, { formBacks++ }, {})
            val field = form.selector(R.string.account_server_settings_client_profile, { options }, { it },
                { selections.lastOrNull() ?: options.first() }) { selections.add(it) }
            form.collect {}
            activity.setContentView(form)
            val anchor = field.descendants.filterIsInstance<NativeChoiceField>().single().inputTarget
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val dispatcher = activity.onBackPressedDispatcher
            val frame = Duration.ofMillis(16)
            fun await(label: String, ready: () -> Boolean) {
                repeat(100) {
                    if (ready()) return
                    shadowOf(Looper.getMainLooper()).idleFor(frame)
                }
                check(ready()) { label }
            }
            fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)
            fun startFormThenOpen(): ViewGroup {
                await("server profile anchor") { anchor.isShown && anchor.width > 0 && !anchor.isLayoutRequested }
                dispatcher.dispatchOnBackStarted(event(0f))
                dispatcher.dispatchOnBackProgressed(event(.5f))
                assertThat(form.translationX > 0f).isTrue()
                assertThat(anchor.performClick()).isTrue()
                val pane = content.getChildAt(content.childCount - 1) as ViewGroup
                assertThat(pane.accessibilityPaneTitle.toString()).isEqualTo(activity.getString(R.string.account_server_settings_client_profile))
                return pane
            }

            val first = startFormThenOpen()
            val wheel = first.descendants.filterIsInstance<ViewGroup>().single {
                it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker"
            }
            val direction = if (wheel.createAccessibilityNodeInfo().actionList.contains(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            assertThat(wheel.performAccessibilityAction(direction, null)).isTrue()
            var staged = ""
            await("a different typed choice is actionable at the restored anchor") {
                val where = IntArray(2).also(anchor::getLocationOnScreen)
                val option = first.descendants.filter { it.contentDescription?.toString() in options }.singleOrNull {
                    it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                        IntArray(2).also(it::getLocationOnScreen).contentEquals(where)
                }
                staged = option?.createAccessibilityNodeInfo()?.contentDescription?.toString().orEmpty()
                staged in options && staged != options.first()
            }
            dispatcher.onBackPressed()
            assertThat(formBacks).isEqualTo(0)
            assertThat(selections.isEmpty()).isTrue()
            assertThat(first.isAttachedToWindow).isTrue()
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(.75f))
            dispatcher.onBackPressed()
            await("fresh Back finished the staged picker") { !first.isAttachedToWindow }
            assertThat(selections).isEqualTo(listOf(staged))

            val second = startFormThenOpen()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertThat(second.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ESCAPE))).isTrue()
            }
            await("Escape retired the picker") { !second.isAttachedToWindow }
            dispatcher.onBackPressed()
            assertThat(formBacks).isEqualTo(0)
            assertThat(selections).isEqualTo(listOf(staged))
            assertThat(form.translationX > 0f).isFalse()
            dispatcher.onBackPressed()
            assertThat(formBacks).isEqualTo(1)
        }
    }
}
