package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.descendants
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.R as BaseR
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeMaterialButtonView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AccountNameDialogFragmentTest {
    private lateinit var controller: ActivityController<ThemedActivity>
    private lateinit var previousFrameDelay: Duration
    private var previouslyPaused = false
    private val activity get() = controller.get()
    private val fragments get() = activity.supportFragmentManager
    private val target get() = fragments.findFragmentByTag(TARGET) as Target

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(ThemedActivity::class.java)
        controller.setup().visible().windowFocusChanged(true)
        // Recreation drains callbacks due now. Schedule animation frames at later timestamps.
        previouslyPaused = ShadowChoreographer.isPaused()
        previousFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME_INTERVAL)
        fragments.beginTransaction().add(Target(), TARGET).commitNow()
    }

    @After
    fun tearDown() {
        try {
            if (::controller.isInitialized) controller.pause().stop().destroy()
        } finally {
            if (::previousFrameDelay.isInitialized) {
                ShadowChoreographer.setFrameDelay(previousFrameDelay)
                ShadowChoreographer.setPaused(previouslyPaused)
            }
        }
    }

    @Test
    fun validatesBlankAndLengthThenPersistsOnlyAnAcceptedName() {
        var writes = 0
        target.name.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
            writes++
            true
        }
        var dialog = openDialog()
        var input = requireNotNull(dialog.findViewById<EditText>(android.R.id.edit))
        val initial = target.name.text
        input.setText("   ")
        assertFalse(button(dialog, android.R.string.ok, BaseR.string.okay_action).isEnabled)
        assertEquals(initial, target.name.text)
        input.setText("A".repeat(255))
        assertEquals(254, input.text.length)
        assertTrue(button(dialog, android.R.string.ok, BaseR.string.okay_action).isEnabled)
        assertTrue(button(dialog, android.R.string.cancel, BaseR.string.cancel_action).performClick())
        awaitDialogResult()
        assertEquals(initial, target.name.text)
        assertEquals(0, writes)
        dialog = openDialog()
        input = requireNotNull(dialog.findViewById<EditText>(android.R.id.edit))
        assertEquals(initial, input.text.toString())
        input.setText("Renamed account")
        assertTrue(button(dialog, android.R.string.ok, BaseR.string.okay_action).performClick())
        awaitDialogResult()
        assertEquals("Renamed account", target.name.text)
        assertEquals(1, writes)
    }

    @Test
    fun restoresUncommittedTextAndSelectionAcrossOwnerRecreation() {
        val dialog = openDialog()
        val input = requireNotNull(dialog.findViewById<EditText>(android.R.id.edit))
        val initial = target.name.text
        input.setText("Unconfirmed name")
        input.setSelection(2, 8)
        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()
        // ActivityController.recreate() dispatches focus synchronously, while
        // a window under the paused frame clock needs another traversal first.
        controller = Robolectric.buildActivity(ThemedActivity::class.java)
        controller.create(savedState).start().restoreInstanceState(savedState)
            .postCreate(savedState).resume().postResume().visible()
        awaitWindowState("Recreated activity must attach before receiving focus") {
            activity.window.decorView.isAttachedToWindow
        }
        controller.windowFocusChanged(true)
        awaitWindowState("Restored dialog must attach to the recreated activity") {
            val fragment = fragments.findFragmentByTag(DIALOG) as? AccountNameDialogFragment
            fragment?.dialog?.window?.decorView?.isAttachedToWindow == true
        }
        val restored = fragments.findFragmentByTag(DIALOG) as AccountNameDialogFragment
        val restoredInput = requireNotNull(restored.requireDialog().findViewById<EditText>(android.R.id.edit))
        assertNotSame(input, restoredInput)
        assertEquals("Unconfirmed name", restoredInput.text.toString())
        assertEquals(2, restoredInput.selectionStart)
        assertEquals(8, restoredInput.selectionEnd)
        assertEquals(initial, target.name.text)
    }

    private fun openDialog(): NativeActionSheet {
        @Suppress("DEPRECATION")
        val fragment = AccountNameDialogFragment().apply {
            arguments = Bundle().apply { putString("key", NAME) }
            setTargetFragment(target, 0)
        }
        fragment.showNow(fragments, DIALOG)
        val dialog = fragment.requireDialog() as NativeActionSheet
        val decor = requireNotNull(dialog.window).decorView
        awaitWindowState("Native dialog must attach through window traversal") { decor.isAttachedToWindow }
        val root = requireNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        decor.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowRoot.callWindowFocusChanged(true)
        awaitWindowState("Native dialog must receive window focus") { dialog.hasCurrentWindowFocus }
        return dialog
    }

    private fun button(dialog: NativeActionSheet, stock: Int, shared: Int): NativeMaterialButtonView {
        val labels = setOf(activity.getString(stock), activity.getString(shared))
        return (requireNotNull(dialog.window).decorView as ViewGroup).descendants
            .filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() in labels }
    }

    private fun awaitDialogResult() {
        // Dialog posts onDismiss before FragmentManager removes the fragment.
        awaitWindowState("Dialog must deliver its dismissal before checking persistence") {
            fragments.findFragmentByTag(DIALOG) == null
        }
    }

    private fun awaitWindowState(description: String, ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(32) {
            if (ready()) return
            main.idleFor(FRAME_INTERVAL)
        }
        assertTrue(description, ready())
    }

    class ThemedActivity : AppCompatActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Legacy_Test)
            super.onCreate(savedInstanceState)
        }
    }

    class Target : PreferenceFragmentCompat() {
        lateinit var name: AccountNamePreference
            private set

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val context = requireContext()
            name = AccountNamePreference(context).apply {
                key = NAME
                title = "Account name"
                isPersistent = false
                text = "Initial account"
            }
            preferenceScreen = preferenceManager.createPreferenceScreen(context).apply { addPreference(name) }
        }
    }

    companion object {
        private val FRAME_INTERVAL = Duration.ofMillis(16)
        private const val NAME = "account_description"
        private const val TARGET = "test-account-preferences"
        private const val DIALOG = "account_preference_dialog"
    }
}
