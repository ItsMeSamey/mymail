package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.res.Configuration
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.settings.import.ui.PasswordPromptDialogFragment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeMaterialButtonView
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.RaisedIconAction

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class PasswordGlyphConsumersTest {
    @Config(qualifiers = "notnight")
    @Test fun lightRevealActions() = checkConsumers(R.style.Theme_Email_Light)
    @Config(qualifiers = "night")
    @Test fun darkRevealActionsAtLargeText() = checkConsumers(R.style.Theme_Email_Dark)

    private fun checkConsumers(theme: Int) {
        val originalScale = RuntimeEnvironment.getApplication().resources.configuration.fontScale
        try {
            RuntimeEnvironment.setFontScale(1.8f)
            checkConfiguredConsumers(theme)
        } finally {
            RuntimeEnvironment.setFontScale(originalScale)
        }
    }

    private fun checkConfiguredConsumers(theme: Int) {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        val activity = controller.get()
        activity.setTheme(theme)
        controller.setup().visible()
        try {
            val config = activity.resources.configuration
            val dark = theme == R.style.Theme_Email_Dark
            assertThat(config.fontScale).isEqualTo(1.8f)
            assertThat(config.uiMode and Configuration.UI_MODE_NIGHT_MASK).isEqualTo(
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO,
            )
            val appearance = activity.reverbUiEnvironment()
            assertThat(appearance.darkTheme).isEqualTo(dark)
            val colors = appearance.colors
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.password(InteractionMode.Create) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("sample") }
            val server = form.button(R.string.account_server_settings_password_show_action)
            checkGlyph(server, false, R.string.account_server_settings_password_show_action, NativeReaderPalette.resolve(activity, dark).onSurfaceVariant)
            form.bind { field.bind("sample", "invalid") }
            checkGlyph(server, false, R.string.account_server_settings_password_show_action, NativeSemanticPalette.resolve(activity, dark).error)
            server.performClick()
            checkGlyph(server, true, R.string.account_server_settings_password_hide_action, NativeSemanticPalette.resolve(activity, dark).error)
            assertThat(field.editor.transformationMethod == null).isEqualTo(true)
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0).isEqualTo(true)
            activity.setContentView(FrameLayout(activity))
            assertThat(field.editor.transformationMethod is PasswordTransformationMethod).isEqualTo(true)
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE).isEqualTo(0)

            val target = Fragment()
            val manager = activity.supportFragmentManager
            manager.beginTransaction().add(target, "target").commitNow()
            val prompt = PasswordPromptDialogFragment.create("synthetic", "Import", true, null, false, null, target, 1)
            prompt.showNow(manager, "prompt")
            shadowOf(Looper.getMainLooper()).idle()
            val root = requireNotNull(prompt.requireDialog().window).decorView
            val editor = root.findViewById<EditText>(R.id.settings_import_incoming_server_password)
            val button = root.button(R.string.settings_import_show_password)
            checkGlyph(button, false, R.string.settings_import_show_password, colors.ink)
            button.performClick()
            checkGlyph(button, true, R.string.settings_import_hide_password, colors.ink)
            assertThat(editor.transformationMethod is PasswordTransformationMethod).isEqualTo(false)
            button.performClick()
            checkGlyph(button, false, R.string.settings_import_show_password, colors.ink)
            assertThat(editor.transformationMethod is PasswordTransformationMethod).isEqualTo(true)
            prompt.dismissNow()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun checkGlyph(button: View, visible: Boolean, label: Int, tint: Int) {
        val image = button as? ImageView ?: button.descendants().filterIsInstance<ImageView>().single()
        val drawable = image.drawable
        assertThat(drawable is android.graphics.drawable.ShapeDrawable).isEqualTo(visible)
        assertThat(drawable.intrinsicWidth).isEqualTo((24f * image.resources.displayMetrics.density).roundToInt())
        assertThat(image.imageTintList?.defaultColor).isEqualTo(tint)
        assertThat(button.isSelected).isEqualTo(visible)
        assertThat(button.contentDescription.toString()).isEqualTo(button.context.getString(label))
    }

    private fun View.button(label: Int) = descendants().filter { it is NativeMaterialButtonView || it is RaisedIconAction }.single {
        it.isShown && it.contentDescription == context.getString(label)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}
