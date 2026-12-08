package app.smallthings.email.core.ui.setting.dialog

import android.app.Application
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.Parcelable
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SettingsProviderTest {
    @get:Rule val windows = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun focus(view: View) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(64) { if (!view.isAttachedToWindow) main.idleFor(java.time.Duration.ofMillis(16)) }
        assertTrue("Window is attached", view.isAttachedToWindow)
        val impl = View::class.java.getMethod("getViewRootImpl").invoke(view)
        val shadow = Shadow.extract<ShadowViewRootImpl>(impl)
        shadow.callDispatchResized()
        view.measure(View.MeasureSpec.makeMeasureSpec(560, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        shadow.callWindowFocusChanged(true)
        advancePausedFrames(240)
    }

    @Test fun invalidDraftStaysInEditorAndOnlyAcceptedCurrentTextReachesOwner() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val model = SettingValue.Text("identity", title = { "Identity" }, description = { "Use two letters" },
                value = "OK", transform = { it.uppercase() }, validate = { if (it.length < 2) "Too short" else null })
            val values = mutableListOf<String>()
            val provider = DialogSettingViewProvider()
            val settings = persistentListOf<Setting>(model)
            fun mount(): View = provider.createView(activity, "Settings", settings,
                { values.add((it as SettingValue.Text).value) }, {})
            val root = mount().also(activity::setContentView)
            focus(activity.window.decorView)
            val row = descendants(root).filterIsInstance<SettingsActionRow>().single()
            assertTrue(row.performClick())
            fun open(): Dialog = requireNotNull(ShadowDialog.getLatestDialog()).also { focus(requireNotNull(it.window).decorView) }
            val dialog = open()
            val views = descendants(requireNotNull(dialog.window).decorView).toList()
            val field = views.filterIsInstance<EditText>().single()
            val accept = views.filterIsInstance<Button>().single { it.text == activity.getString(R.string.core_ui_setting_dialog_button_accept) }
            field.setText("a")
            assertEquals("A", field.text.toString())
            accept.performClick()
            assertTrue(dialog.isShowing)
            assertTrue(values.isEmpty())
            advancePausedFrames(380)
            assertFalse(accept.isEnabled)
            assertFalse(accept.createAccessibilityNodeInfo().isEnabled)
            assertEquals("Too short", field.createAccessibilityNodeInfo().error.toString())
            val saved = SparseArray<Parcelable>()
            root.saveHierarchyState(saved)
            dialog.onBackPressed()
            advancePausedFrames(320)
            assertFalse(dialog.isShowing)
            val replacement = mount().also(activity::setContentView)
            replacement.restoreHierarchyState(saved)
            advancePausedFrames(80)
            val restored = open()
            val controls = descendants(requireNotNull(restored.window).decorView).toList()
            val restoredField = controls.filterIsInstance<EditText>().single()
            assertEquals("A", restoredField.text.toString())
            restoredField.setText("xy")
            advancePausedFrames(380)
            val positive = controls.filterIsInstance<Button>().single { it.text == accept.text }
            assertTrue(positive.isEnabled)
            assertTrue(positive.performClick())
            advancePausedFrames(350)
            assertEquals(listOf("XY"), values)
            assertFalse(restored.isShowing)
        }
    }

    @Test fun colorDraftIsDiscardedOnBackAndOnlyFreshAcceptedColorIsSaved() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Dark) }
            val old = 0xff005555.toInt()
            val next = 0xff884411.toInt()
            val changes = mutableListOf<Int>()
            val setting = SettingValue.Color("color", title = { "Color" }, value = old, colors = persistentListOf(old, next))
            val root = DialogSettingViewProvider().createView(activity, "Settings", persistentListOf(setting),
                { changes += (it as SettingValue.Color).value }, {})
            activity.setContentView(root)
            focus(activity.window.decorView)
            fun choose(): Dialog {
                descendants(root).filterIsInstance<SettingsActionRow>().single().performClick()
                val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                val decor = requireNotNull(dialog.window).decorView
                focus(decor)
                val choice = descendants(decor).filterIsInstance<SettingsActionRow>()
                    .single { it.contentDescription == "#FF884411" }
                assertTrue(choice.performClick())
                advancePausedFrames(220)
                assertTrue(changes.isEmpty())
                return dialog
            }
            choose().onBackPressed()
            advancePausedFrames(350)
            assertTrue(changes.isEmpty())
            val second = choose()
            val accept = descendants(requireNotNull(second.window).decorView).filterIsInstance<Button>()
                .single { it.text == activity.getString(R.string.core_ui_setting_dialog_button_accept) }
            accept.performClick()
            advancePausedFrames(350)
            assertEquals(listOf(next), changes)
        }
    }

    @Test
    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun settingsTitlesUseTheSharedFontWeightOnFirstBind() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val context = ContextThemeWrapper(host.get(), R.style.Theme_Email_Light).apply {
                applyOverrideConfiguration(Configuration().apply { fontWeightAdjustment = 300 })
            }
            val icon = SettingValue.IconList.IconOption("sample") { ColorDrawable() }
            val settings = persistentListOf<Setting>(
                SettingDecoration.SectionHeader("section", { "Options" }),
                SettingValue.Switch("toggle", { "Show preview" }, value = true),
                SettingValue.IconList("icons", { "Icon" }, color = 0, value = icon, icons = persistentListOf(icon)),
            )
            val root = DialogSettingViewProvider().createView(context, "Settings", settings, {}, {})
            val expected = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_TITLE,
                androidx.appcompat.R.attr.isLightTheme)
            assertTrue(expected.typeface.weight > 500)
            val labels = descendants(root).filterIsInstance<NativeSettingsLabel>().associateBy { it.text.toString() }
            for (title in listOf("Options", "Show preview", "Icon")) {
                assertEquals(title, expected.typeface.weight, labels.getValue(title).typeface.weight)
            }
        }
    }

    @Test fun retainedSwitchAndSegmentDispatchOnlyToTheLatestSettingOwner() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val first = SettingValue.SegmentedButton.SegmentedButtonOption("first", { "First" }, 1)
            val second = SettingValue.SegmentedButton.SegmentedButtonOption("second", { "Second" }, 2)
            val segment = SettingValue.SegmentedButton("layout", { "Layout" }, value = first,
                options = persistentListOf(first, second))
            val toggle = SettingValue.Switch("preview", { "Preview" }, value = false)
            val settings = persistentListOf<Setting>(toggle, segment)
            val provider = DialogSettingViewProvider()
            val old = mutableListOf<SettingValue<*>>()
            val changes = mutableListOf<SettingValue<*>>()
            val root = provider.createView(activity, "Settings", settings, { old += it }, {})
            activity.setContentView(root)
            focus(activity.window.decorView)
            val replacement = provider.bindView(root, activity, "Settings", settings, { changes += it }, {})
            assertSame(root, replacement)
            val controls = descendants(root).toList()
            val switch = controls.filterIsInstance<org.smallthingz.ui.SettingsToggleRow>().single()
            assertTrue(switch.performClick())
            val buttons = controls.filterIsInstance<org.smallthingz.ui.MaterialActionButton>()
            assertTrue(buttons.single { it.label == "First" }.createAccessibilityNodeInfo().isChecked)
            assertTrue(buttons.single { it.label == "Second" }.performClick())
            advancePausedFrames(240)
            assertEquals(listOf(toggle.copy(value = true), segment.copy(value = second)), changes)
            assertTrue(old.isEmpty())
        }
    }
}
