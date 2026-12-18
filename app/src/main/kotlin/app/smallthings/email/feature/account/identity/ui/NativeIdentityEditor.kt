package app.smallthings.email.legacy.activity

import android.content.Context
import android.content.res.Configuration
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileField
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileFields
import org.smallthingz.ui.MailFormGroup
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.NativeMessageBodyView
import kotlin.math.roundToInt

/** Native retained controls for the existing identity editor; persistence stays in EditIdentity. */
class NativeIdentityEditor @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs), AutoCloseable {
    private var closed = false
    private val descriptionField = field(R.id.description, R.string.edit_identity_description_label,
        R.string.edit_identity_description_hint)
    private val nameField = field(R.id.name, R.string.edit_identity_name_label, R.string.edit_identity_name_hint)
    private val emailField = field(R.id.email, R.string.edit_identity_email_label, R.string.edit_identity_email_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val replyToField = field(R.id.reply_to, R.string.edit_identity_reply_to_label,
        R.string.edit_identity_reply_to_hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val profileFields = AccountProfileFields(
        context, descriptionField, nameField, emailField, replyToField,
    )
    private val signatureField = field(R.id.signature, R.string.account_settings_signature_label,
        R.string.edit_identity_signature_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        singleLine = false)
    private val signatureFields = AccountProfileFields(context, signatureField)

    val signatureUse = NativeIdentityToggle(context, R.string.account_settings_signature_use_label).apply {
        id = R.id.signature_use
    }
    val signatureIsHtml = NativeIdentityToggle(context, R.string.account_settings_signature_is_html_label,
        R.string.account_settings_signature_is_html_summary, R.id.signature_is_html_summary).apply {
        id = R.id.signature_is_html
    }
    private val useGroup = MailFormGroup(context)
    private val htmlGroup = MailFormGroup(context)
    private val signatureLayout = LinearLayout(context).apply {
        id = R.id.signature_layout
        orientation = VERTICAL
    }
    private val previewTitle = MailParagraph(
        context, MailParagraphRole.BODY_LARGE, context.mailParagraphColors().onSurface,
    ).apply {
        setText(context.getString(R.string.account_settings_signature_preview))
    }
    val preview = NativeMessageBodyView(context).apply {
        id = R.id.signature_html_preview
    }

    init {
        orientation = VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        useGroup.addView(signatureUse, LayoutParams(-1, -2))
        htmlGroup.addView(signatureIsHtml, LayoutParams(-1, -2))
        addView(profileFields.view, spaced())
        addView(useGroup, spaced())
        signatureLayout.addView(htmlGroup, spaced())
        signatureLayout.addView(signatureFields.view, spaced())
        signatureLayout.addView(previewTitle, spaced())
        signatureLayout.addView(preview, LayoutParams(-1, -2))
        addView(signatureLayout, LayoutParams(-1, -2))
        rebindEnvironment()
    }

    private fun field(
        id: Int, label: Int, placeholder: Int,
        input: Int = InputType.TYPE_CLASS_TEXT, singleLine: Boolean = true,
    ): AccountProfileField =
        AccountProfileField(context, context.getString(label), id).apply {
            editor.hint = context.getString(placeholder)
            editor.inputType = input
            editor.setSingleLine(singleLine)
            if (!singleLine) editor.gravity = Gravity.TOP or Gravity.START
            editor.isSaveEnabled = true
        }

    fun bindAddressErrors(emailError: String?, replyToError: String?) {
        emailField.view.setError(emailError)
        replyToField.view.setError(replyToError)
    }

    fun bindSignatureVisibility(plan: Int): Boolean {
        val showPreview = plan and IdentityEditorPolicy.SHOW_PREVIEW != 0
        signatureLayout.isVisible = plan and IdentityEditorPolicy.SHOW_SIGNATURE != 0
        previewTitle.isVisible = showPreview
        preview.isVisible = showPreview
        return showPreview
    }

    fun rebindEnvironment() {
        if (closed) return
        val side = dp(16)
        val gap = dp(8)
        setPaddingRelative(side, gap, side, gap)
        background = context.nativePageBackground()
        profileFields.bindAppearance()
        signatureFields.bindAppearance()
        val dark = context.nativeThemeIsDark()
        val reader = context.nativeReaderPalette()
        useGroup.bindPalette(reader, dark)
        htmlGroup.bindPalette(reader, dark)
        val colors = context.mailParagraphColors()
        signatureUse.rebind(dark, colors)
        signatureIsHtml.rebind(dark, colors)
        previewTitle.setTextColor(colors.onSurface)
        listOf(profileFields.view, useGroup, htmlGroup, signatureFields.view, previewTitle).forEach { view ->
            (view.layoutParams as? LayoutParams)?.let { params ->
                if (params.bottomMargin != gap) {
                    params.bottomMargin = gap
                    view.layoutParams = params
                }
            }
        }
    }

    private fun spaced() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(8)
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindEnvironment()
    }

    override fun close() {
        if (closed) return
        closed = true
        signatureUse.close()
        signatureIsHtml.close()
        preview.retire()
        (preview.parent as? ViewGroup)?.removeView(preview)
    }
}
