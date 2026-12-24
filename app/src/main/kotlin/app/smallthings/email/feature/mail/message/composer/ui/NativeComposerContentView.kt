package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.children
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.compose.MailComposerForm
import app.smallthings.email.legacy.ui.compose.MailComposerForm.Slot

/**
 * Retained composer ScrollView: only app-owned underlay and plain-editor paint are rebound.
 * The page below mounts the controls before the Activity binds its draft and recipient presenters.
 */
class NativeComposerContentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle,
) : ScrollView(context, attrs, defStyleAttr) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        val page = getChildAt(0) as LinearLayout
        page.children.filterIsInstance<NativeComposerFieldGroup>().singleOrNull()?.let { mountPage(page, it) }
        bindPalette()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindPalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPalette()
    }

    private fun bindPalette() {
        val dark = context.nativeThemeIsDark()
        val palette = context.nativeSemanticPalette(dark)
        background = context.nativePageBackground(dark)
        // Subject and recipients are already owned by NativeComposerFieldGroup.
        intArrayOf(R.id.message_content, R.id.upper_signature, R.id.quoted_text, R.id.lower_signature)
            .forEach { id -> findViewById<EditText>(id)?.bindNativeComposerPalette(palette) }
    }

    private fun mountPage(page: LinearLayout, headers: NativeComposerFieldGroup) {
        MailComposerForm.mount(MailComposerForm.Section.PAGE, page) { slot ->
            if (slot == Slot.HEADERS) headers else page.findViewById<View>(when (slot) {
                Slot.BODY -> R.id.message_content
                Slot.UPPER_SIGNATURE -> R.id.upper_signature
                Slot.UPPER_PREVIEW -> R.id.upper_signature_html_preview
                Slot.SHOW_QUOTE -> R.id.quoted_text_show
                Slot.QUOTE -> R.id.quoted_text_bar
                Slot.LOWER_SIGNATURE -> R.id.lower_signature
                Slot.LOWER_PREVIEW -> R.id.lower_signature_html_preview
                Slot.ATTACHMENTS -> R.id.attachments
                else -> error("Unexpected compose page control $slot")
            })
        }
    }
}
