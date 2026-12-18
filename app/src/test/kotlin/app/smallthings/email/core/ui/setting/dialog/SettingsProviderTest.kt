package app.smallthings.email.core.ui.setting.dialog

import android.app.Application
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingId
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract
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
            val settings = persistentListOf<Setting>(
                SettingDecoration.SectionHeader("section", { "Options" }),
                SettingValue.ActionText("name", { "Name" }, value = "Work", onClick = {}),
                SettingValue.Color("color", { "Color" }, value = 0, colors = persistentListOf(0)),
            )
            val root = DialogSettingViewProvider().createView(context, "Settings", settings, {}, {})
            val expected = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_TITLE,
                androidx.appcompat.R.attr.isLightTheme)
            assertTrue(expected.typeface.weight > 500)
            val labels = descendants(root).filterIsInstance<NativeSettingsLabel>().associateBy { it.text.toString() }
            for (title in listOf("Options", "Name", "Color")) {
                assertEquals(title, expected.typeface.weight, labels.getValue(title).typeface.weight)
            }
        }
    }

    @Test fun retainedAvatarModesDispatchOnlyToTheLatestEditorOwner() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val resources = object : StringsResourceManager {
                override fun stringResource(resourceId: Int): String = activity.getString(resourceId)
                override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String =
                    activity.getString(resourceId, *formatArgs)
            }
            val icon: AvatarIcon<Drawable> = object : AvatarIcon<Drawable> {
                override val id = "default"
                override val icon: Drawable = ColorDrawable(0)
            }
            val catalog = object : AvatarIconCatalog<AvatarIcon<Drawable>> {
                override val defaultIcon = icon
                override fun get(id: String) = icon
                override fun all() = listOf(icon)
                override fun contains(id: String) = id == icon.id
            }
            val accountId = AccountIdFactory.create()
            val builder = GeneralSettingsBuilder(resources, persistentListOf(0), catalog)
            fun settings(receive: (AvatarEditorTarget) -> Unit) = persistentListOf(
                builder.build(accountId, GeneralSettingsContract.State(), { error("Unexpected settings write: $it") }, receive)
                    .single { it.id == GeneralSettingId.AVATAR_OPTIONS },
            )
            val provider = DialogSettingViewProvider()
            val old = mutableListOf<AvatarEditorTarget>()
            val current = mutableListOf<AvatarEditorTarget>()
            val noWrite: (SettingValue<*>) -> Unit = { error("Unexpected settings write: $it") }
            val root = provider.createView(activity, "Settings", settings { old += it }, noWrite, {})
            activity.setContentView(root)
            focus(activity.window.decorView)
            val replacement = provider.bindView(root, activity, "Settings", settings { current += it }, noWrite, {})
            assertSame(root, replacement)
            val buttons = descendants(root).filterIsInstance<org.smallthingz.ui.MaterialActionButton>().toList()
            val expected = listOf(
                R.string.account_settings_general_avatar_option_monogram to AvatarEditorTarget.MONOGRAM,
                R.string.account_settings_general_avatar_option_icon to AvatarEditorTarget.ICON,
                R.string.account_settings_general_avatar_option_image to AvatarEditorTarget.IMAGE,
            )
            assertEquals(expected.map { activity.getString(it.first) }, buttons.map { it.label.toString() })
            assertTrue(buttons.first().createAccessibilityNodeInfo().isChecked)
            for (button in buttons) {
                assertTrue(button.performClick())
                advancePausedFrames(240)
            }
            assertEquals(expected.map { it.second }, current)
            assertTrue(old.isEmpty())
        }
    }
}
