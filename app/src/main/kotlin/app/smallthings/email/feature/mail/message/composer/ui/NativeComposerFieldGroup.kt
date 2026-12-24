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
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.view.RecipientSelectView
import kotlin.math.roundToInt
import app.smallthings.email.legacy.ui.compose.MailComposerForm
import app.smallthings.email.legacy.ui.compose.MailComposerForm.Slot
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.NativeSemanticPalette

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
        val dark = context.nativeThemeIsDark()
        val label = context.getText(R.string.message_compose_subject_hint)
        val content = MailFormGroup(context).apply { showDividers = SHOW_DIVIDER_NONE }
        val errorInk = context.nativeSemanticPalette(dark).error
        recipientRows = (0 until childCount).map(::getChildAt)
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
        val rows = mapOf(
            Slot.REPLY_DIVIDER to R.id.reply_to_divider,
            Slot.REPLY_TO to R.id.reply_to_wrapper,
            Slot.TO to R.id.to_wrapper,
            Slot.CC to R.id.cc_wrapper,
            Slot.AFTER_CC to R.id.cc_divider,
            Slot.BCC to R.id.bcc_wrapper,
            Slot.AFTER_BCC to R.id.bcc_divider,
        ).mapValues { (_, id) -> findViewById<View>(id) }
        val errors = mapOf(
            Slot.REPLY_ERROR to R.id.reply_to, Slot.TO_ERROR to R.id.to,
            Slot.CC_ERROR to R.id.cc, Slot.BCC_ERROR to R.id.bcc,
        ).mapValues { (_, id) -> createValidationLabel(findViewById<RecipientSelectView>(id), errorInk) }
        val sender = recipientRows.filterIsInstance<NativeComposerFromLayout>().single()
        // The two unconditional separators have identical paint and no presenter-owned identity.
        val separators = recipientRows.filter { it.javaClass == View::class.java && it.id == View.NO_ID }.iterator()
        MailComposerForm.mount(MailComposerForm.Section.HEADER, content) { slot ->
            when (slot) {
                Slot.FROM -> sender
                Slot.TO_DIVIDER, Slot.AFTER_TO -> separators.next()
                Slot.SUBJECT -> subjectField
                else -> rows[slot] ?: errors.getValue(slot)
            }
        }
        check(childCount == 0) { "Unbound compose header control" }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
