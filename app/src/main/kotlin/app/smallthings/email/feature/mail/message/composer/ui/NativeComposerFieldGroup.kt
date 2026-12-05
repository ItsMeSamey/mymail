package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.text.InputType
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.RecipientSelectView
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import kotlin.math.roundToInt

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
    private var fields: MailFormGroup? = null
    private lateinit var subjectField: MailFormEditor
    private val validationLabels = mutableListOf<MailParagraph>()

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (fields != null) return
        val originalChildren = (0 until childCount).map(::getChildAt)
        val originalLayout = originalChildren.map { it.layoutParams }
        // This runs before attachment: no editor/input connection or popup is retired here.
        removeAllViews()
        val dark = context.nativeThemeIsDark()
        val label = context.getText(R.string.message_compose_subject_hint)
        val content = MailFormGroup(context).apply { showDividers = SHOW_DIVIDER_NONE }
        val errorInk = context.nativeSemanticPalette(dark).error
        originalChildren.forEachIndexed { index, child ->
            val params = originalLayout[index]
            content.addView(child, params)
            val editor = (child as? ViewGroup)?.children?.filterIsInstance<RecipientSelectView>()?.singleOrNull()
            if (editor != null) {
                val label = createValidationLabel(editor, errorInk)
                content.addView(
                    label,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = (params as? MarginLayoutParams)?.marginStart ?: 0
                        marginEnd = (params as? MarginLayoutParams)?.marginEnd ?: 0
                    },
                )
            }
        }
        val subject = EditText(context).apply {
            id = R.id.subject
            hint = label
            minHeight = (48f * resources.displayMetrics.density).roundToInt()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            nextFocusForwardId = R.id.message_content
        }
        subjectField = MailFormEditor(context, label.toString(), subject,
            R.style.TextAppearance_Email_BodySmall, R.style.TextAppearance_Email_BodyMedium)
        val inputSize = LegacyMail.fontSizes.messageComposeInput.toFloat()
        if (inputSize > 0) subject.textSize = inputSize
        content.addView(subjectField, LayoutParams(-1, -2).apply {
            topMargin = (6f * resources.displayMetrics.density).roundToInt()
        })
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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

    private fun createValidationLabel(editor: RecipientSelectView, errorInk: Int): MailParagraph {
        val label = MailParagraph(context, MailParagraphRole.BODY_SMALL, errorInk).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isVisible = false
        }
        editor.setRecipientErrorListener { message, reveal ->
            label.setPlainText(message?.toString().orEmpty())
            label.isVisible = message != null && editor.isShown
            if (message != null && reveal) {
                val focusPending = !editor.hasFocus()
                // Visibility changes can leave both rows unmeasured until the next traversal.
                doOnPreDraw {
                    if (editor.isShown && label.isShown && editor.error == message) {
                        if (focusPending && !editor.hasFocus()) editor.requestFocus()
                        if (editor.hasFocus()) revealValidation(editor, label)
                    }
                }
                postInvalidateOnAnimation()
            }
        }
        validationLabels += label
        return label
    }

    private fun revealValidation(editor: View, label: View) {
        val editorBounds = Rect().also(editor::getDrawingRect)
        val labelBounds = Rect().also(label::getDrawingRect)
        offsetDescendantRectToMyCoords(editor, editorBounds)
        offsetDescendantRectToMyCoords(label, labelBounds)
        editorBounds.union(labelBounds)
        requestRectangleOnScreen(editorBounds, true)
    }

    private fun bindPalette() {
        val content = fields ?: return
        val dark = context.nativeThemeIsDark()
        // Plain retained TextViews change ink immediately, so their underlay must change atomically too.
        val reader = context.nativeReaderPalette()
        val colors = context.nativeSemanticPalette(dark)
        content.bindPalette(reader, dark)
        subjectField.bindPalette(reader, colors.error)
        recipientRows.forEach { bindTextAndDividers(it, colors, colors.outlineVariant) }
        val supportingPadding = (4f * resources.displayMetrics.density).roundToInt()
        validationLabels.forEach { label ->
            label.setPaddingRelative(0, 0, 0, supportingPadding)
            label.animateTextColor(colors.error)
        }
    }

    private fun bindTextAndDividers(view: View, colors: NativeSemanticPalette, divider: Int) {
        when {
            view is EditText -> view.bindNativeComposerPalette(colors)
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
            view.javaClass == View::class.java -> view.setBackgroundColor(divider)
            view is ViewGroup -> {
                for (index in 0 until view.childCount) bindTextAndDividers(view.getChildAt(index), colors, divider)
            }
        }
    }
}
