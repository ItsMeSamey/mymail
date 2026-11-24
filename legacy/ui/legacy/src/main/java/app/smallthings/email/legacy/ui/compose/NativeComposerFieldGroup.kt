package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.text.InputType
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.email.EmailComposerFields

/**
 * Reverb chrome around existing composer controls.
 *
 * The recipient rows and Subject share one surface. Inflate it before presenters take ownership
 * of the editors, then bind palette changes to the same views.
 */
class NativeComposerFieldGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private var recipientRows = emptyList<View>()
    private var fields: EmailComposerFields? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (fields != null) return
        val originalChildren = (0 until childCount).map(::getChildAt)
        val originalLayout = originalChildren.map { it.layoutParams }
        // This runs before attachment: no editor/input connection or popup is retired here.
        removeAllViews()
        val ui = context.reverbUiEnvironment()
        val label = context.getText(R.string.message_compose_subject_hint)
        val content = EmailComposerFields(
            context, ControlTheme.resolve(context, ui.darkTheme), label, LegacyMail.fontSizes.messageComposeInput.toFloat(),
        )
        originalChildren.forEachIndexed { index, child -> content.addRecipientRow(child, originalLayout[index]) }
        content.subjectEditor.apply {
            id = R.id.subject
            hint = label
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            nextFocusForwardId = R.id.message_content
        }
        addView(content.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        recipientRows = originalChildren
        fields = content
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
        val content = fields ?: return
        val ui = context.reverbUiEnvironment()
        // Plain retained TextViews change ink immediately, so their underlay must change atomically too.
        content.bindTheme(ControlTheme.resolve(context, ui.darkTheme))
        recipientRows.forEach { bindTextAndDividers(it, ui) }
    }

    private fun bindTextAndDividers(view: View, ui: ReverbUiEnvironment) {
        val colors = ui.colors
        when {
            view is EditText -> view.bindNativeComposerPalette(ui)
            view is TextView -> {
                val content = view.id == R.id.identity
                view.setTextColor(if (content) colors.onSurface else colors.onSurfaceVariant)
                if (view is NativeXmlTextView) {
                    view.setExplicitHintTextColor(colors.onSurfaceVariant)
                } else {
                    view.setHintTextColor(colors.onSurfaceVariant)
                }
                // Do not replace text, token spans, cursor selection, focus or app listeners.
            }
            view.javaClass == View::class.java -> view.setBackgroundColor(colors.border)
            view is ViewGroup -> {
                for (index in 0 until view.childCount) bindTextAndDividers(view.getChildAt(index), ui)
            }
        }
    }
}
