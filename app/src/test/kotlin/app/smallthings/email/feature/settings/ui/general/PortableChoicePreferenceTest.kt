package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.descendants
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import org.junit.After
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.NativeChoiceField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w360dp-h640dp")
@LooperMode(LooperMode.Mode.PAUSED)
class PortableChoicePreferenceTest {
    @get:Rule val window = RobolectricVisibleWindowRule()
    private lateinit var controller: ActivityController<AppCompatActivity>
    private val page = Page()
    private val preference get() = page.choice
    private val field get() = page.listView.descendants.filterIsInstance<NativeChoiceField>().single()

    class Page : PreferenceFragmentCompat() {
        lateinit var choice: PortableChoicePreference
        lateinit var availability: SwitchPreferenceCompat
        val requests = mutableListOf<String>()
        val writes = mutableListOf<String?>()
        var saved: String? = "keep"

        override fun onCreatePreferences(state: Bundle?, rootKey: String?) {
            val context = requireContext()
            choice = PortableChoicePreference(context).apply {
                key = "profile"
                title = "Profile"
                entries = arrayOf("Keep", "Personal", "Work")
                entryValues = arrayOf("keep", "personal", "work")
                preferenceDataStore = object : PreferenceDataStore() {
                    override fun getString(key: String, defValue: String?) = saved
                    override fun putString(key: String, value: String?) {
                        writes += value
                        saved = value
                    }
                }
                setOnPreferenceChangeListener { _, id -> requests += id as String; true }
            }
            availability = SwitchPreferenceCompat(context).apply {
                key = "show_profiles"
                title = "Show profiles"
                isPersistent = false
                isChecked = true
                setOnPreferenceChangeListener { _, shown -> choice.isVisible = shown == true; true }
            }
            preferenceScreen = preferenceManager.createPreferenceScreen(context).apply {
                addPreference(availability)
                addPreference(choice)
            }
        }
    }

    @Before fun mountPreferences() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Legacy_Test)
        controller.setup().visible()
        await { controller.get().window.decorView.isAttachedToWindow }
        controller.windowFocusChanged(true)
        controller.get().supportFragmentManager.beginTransaction().replace(android.R.id.content, page).commitNow()
        await { page.listView.descendants.filterIsInstance<NativeChoiceField>().any { it.isShown && it.width > 0 } }
        assertThat(preference.value).isEqualTo("keep")
        page.writes.clear()
    }

    @After fun closeWindow() = controller.close()

    private fun await(ready: () -> Boolean) {
        repeat(90) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertThat(ready()).isTrue()
    }

    private fun openPicker(): ViewGroup {
        await {
            val anchor = page.listView.descendants.filterIsInstance<NativeChoiceField>().singleOrNull()?.getChildAt(0)
            if (!preference.isExpanded && anchor?.isShown == true && anchor.width > 0) anchor.performClick()
            preference.isExpanded
        }
        val root = controller.get().window.decorView as ViewGroup
        val pane = root.descendants.filterIsInstance<ViewGroup>().single { it.accessibilityPaneTitle == preference.title }
        return pane.descendants.filterIsInstance<ViewGroup>().single {
            it.importantForAccessibility == android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker"
        }
    }

    private fun stagePersonal(): ViewGroup {
        val picker = openPicker()
        assertThat(picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)).isTrue()
        assertThat(preference.value).isEqualTo("keep")
        return picker
    }

    @Test fun hidingAChoiceBeforeTheAdapterDetachesDiscardsTheStagedValue() {
        val picker = stagePersonal()
        val anchor = field
        page.availability.performClick()
        assertThat(preference.isShown).isFalse()
        assertThat(anchor.isAttachedToWindow && anchor.isShown).isTrue()
        picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(page.requests.isEmpty()).isTrue()
        assertThat(page.writes.isEmpty()).isTrue()
        anchor.open()
        assertThat(preference.isExpanded).isFalse()
    }

    @Test fun aReorderedOrRemovedEntryNeverCommitsThroughItsFormerPosition() {
        for (ids in listOf(arrayOf("work", "keep", "personal"), arrayOf("keep", "work"))) {
            val picker = stagePersonal()
            preference.entryValues = ids
            picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
            assertThat(page.requests.isEmpty()).isTrue()
            assertThat(page.writes.isEmpty()).isTrue()
            preference.entryValues = arrayOf("keep", "personal", "work")
            await { !preference.isExpanded }
        }
    }

    @Test fun disablingAChoiceBeforeRebindDiscardsItsStagedRequest() {
        val picker = stagePersonal()
        preference.isEnabled = false
        assertThat(field.isAttachedToWindow).isTrue()
        picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(page.requests.isEmpty()).isTrue()
        assertThat(page.writes.isEmpty()).isTrue()
    }

    @Test fun aNewAccountRevisionCannotReceiveTheOldOpening() {
        val first = Any()
        val second = Any()
        val proposals = mutableListOf<Pair<Any, String>>()
        preference.onBoundChoice = { version, id -> proposals += version to id }
        preference.boundChoiceVersion = first
        await { !page.listView.hasPendingAdapterUpdates() && !page.listView.isLayoutRequested }
        val stale = stagePersonal()
        preference.boundChoiceVersion = second
        stale.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(proposals.isEmpty()).isTrue()
        assertThat(page.requests.isEmpty()).isTrue()
        await { !preference.isExpanded && !page.listView.hasPendingAdapterUpdates() && !page.listView.isLayoutRequested }
        val fresh = stagePersonal()
        controller.get().onBackPressedDispatcher.onBackPressed()
        fresh.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(proposals).isEqualTo(listOf(second to "personal"))
        assertThat(page.writes.isEmpty()).isTrue()
    }

    @Test fun rebindingAnOpenPreferenceRetiresTheOldWindowDuringLayout() {
        val original = Any()
        val replacement = Any()
        val proposals = mutableListOf<Pair<Any, String>>()
        preference.onBoundChoice = { stamp, value -> proposals += stamp to value }
        preference.boundChoiceVersion = original
        await { !page.listView.hasPendingAdapterUpdates() && !page.listView.isLayoutRequested }
        val stale = stagePersonal()
        preference.boundChoiceVersion = replacement
        await { !stale.isAttachedToWindow && !page.listView.hasPendingAdapterUpdates() }
        stale.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(proposals.isEmpty()).isTrue()
        assertThat(page.requests.isEmpty()).isTrue()
        assertThat(page.writes.isEmpty()).isTrue()
        val current = stagePersonal()
        controller.get().onBackPressedDispatcher.onBackPressed()
        current.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(proposals).isEqualTo(listOf(replacement to "personal"))
        assertThat(page.requests).isEqualTo(listOf("personal"))
        assertThat(page.writes.isEmpty()).isTrue()
    }

    @Test fun escapeAndPauseDiscardTheStagedRequest() {
        val picker = stagePersonal()
        val pane = picker.parent as ViewGroup
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertThat(pane.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ESCAPE))).isTrue()
        }
        await { !preference.isExpanded }
        val stale = stagePersonal()
        controller.pause()
        stale.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(preference.isExpanded).isFalse()
        assertThat(page.requests.isEmpty()).isTrue()
        assertThat(page.writes.isEmpty()).isTrue()
    }

    @Test fun aLiveChoiceSavesItsStableValueOnlyOnceOnCompletedBack() {
        val picker = stagePersonal()
        controller.get().onBackPressedDispatcher.onBackPressed()
        picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(page.requests).isEqualTo(listOf("personal"))
        assertThat(page.writes).isEqualTo(listOf("personal"))
        assertThat(page.saved).isEqualTo("personal")
    }

    @Test fun aCompletedOutsideTapOnlySavesAChangedStableValue() {
        fun tapOutside(picker: ViewGroup) {
            val pane = picker.parent as ViewGroup
            await { pane.height > 0 && picker.height > 0 }
            val y = (pane.height - 1).toFloat()
            assertThat(y > picker.bottom).isTrue()
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, down, action, 1f, y, 0)
                try {
                    assertThat(pane.dispatchTouchEvent(event)).isTrue()
                } finally {
                    event.recycle()
                }
            }
        }
        tapOutside(openPicker())
        await { !preference.isExpanded }
        assertThat(page.requests.isEmpty()).isTrue()
        assertThat(page.writes.isEmpty()).isTrue()
        val picker = stagePersonal()
        tapOutside(picker)
        picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(page.requests).isEqualTo(listOf("personal"))
        assertThat(page.writes).isEqualTo(listOf("personal"))
    }

    @Test fun hidingTheChoiceDuringTheListenerPreventsThePreferenceWrite() {
        preference.setOnPreferenceChangeListener { _, id ->
            page.requests += id as String
            page.availability.performClick()
            true
        }
        val picker = stagePersonal()
        picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null)
        assertThat(page.requests).isEqualTo(listOf("personal"))
        assertThat(page.writes.isEmpty()).isTrue()
        assertThat(page.saved).isEqualTo("keep")
    }
}
