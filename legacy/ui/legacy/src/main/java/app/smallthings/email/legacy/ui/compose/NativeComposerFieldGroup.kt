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
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLabeledTextField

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
    private var contentColumn: LinearLayout? = null
    private var nativeGroup: NativeGroupLayout? = null
    private lateinit var subject: NativeLabeledTextField

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (nativeGroup != null) return
        val originalChildren = (0 until childCount).map(::getChildAt)
        val originalLayout = originalChildren.map { it.layoutParams }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        // This runs before attachment: no editor/input connection or popup is retired here.
        removeAllViews()
        originalChildren.forEachIndexed { index, child ->
            content.addView(child, originalLayout[index])
        }
        val ui = context.reverbUiEnvironment()
        subject = createSubject(ui)
        content.addView(subject, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = resources.getDimensionPixelSize(R.dimen.message_compose_subject_top)
        })
        val group = ui.appearance.groupSurfaces.settingsGroup.create(context).apply {
            addRow(content, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        contentColumn = content
        nativeGroup = group
        bindPalette()
    }

    private fun createSubject(ui: ReverbUiEnvironment): NativeLabeledTextField {
        val label = context.getText(R.string.message_compose_subject_hint)
        val fieldStyle = ui.appearance.joinedFields.fieldStyle
        val editorStyle = fieldStyle.editorStyle
        val defaultText = editorStyle.textStyle
        val userFontSize = LegacyMail.fontSizes.messageComposeInput.toFloat()
        val textStyle = if (userFontSize > 0f) {
            defaultText.copy(
                sizeSp = userFontSize,
                lineHeightSp = defaultText.lineHeightSp?.let { it * userFontSize / defaultText.sizeSp },
            )
        } else {
            defaultText
        }
        val density = ui.textDensity.density
        val field = NativeLabeledTextField(
            context,
            ui.colors.settingsControls,
            label,
            fieldStyle.copy(
                errorColor = ui.colors.error,
                minimumWidthDp = 0f,
                outlineWidthDp = 0f,
                focusedOutlineWidthDp = 0f,
                editorStyle = editorStyle.copy(
                    horizontalPaddingDp = resources.getDimension(R.dimen.message_compose_gutter) / density,
                    verticalPaddingDp = resources.getDimension(R.dimen.message_compose_editor_padding) / density,
                    minHeightDp = 48f,
                    textStyle = textStyle,
                ),
            ),
        )
        field.editor.apply {
            id = R.id.subject
            hint = label
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            nextFocusForwardId = R.id.message_content
        }
        return field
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
        val group = nativeGroup ?: return
        val content = contentColumn ?: return
        val ui = context.reverbUiEnvironment()
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        // Plain retained TextViews change ink immediately, so their underlay must change atomically too.
        group.setPaletteImmediately(recipe.fillColor(ui.colors), recipe.borderColor(ui.colors))
        bindTextAndDividers(content, ui)
    }

    private fun bindTextAndDividers(view: View, ui: ReverbUiEnvironment) {
        val colors = ui.colors
        when {
            view === subject -> subject.applyPalette(colors.settingsControls)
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
