package app.smallthings.email.legacy.activity

import android.content.Context
import android.content.res.Configuration
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** Native retained controls for the existing identity editor; persistence stays in EditIdentity. */
class NativeIdentityEditor @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private var closed = false
    private val descriptionField = field(R.id.description, R.string.edit_identity_description_label,
        R.string.edit_identity_description_hint)
    private val nameField = field(R.id.name, R.string.edit_identity_name_label, R.string.edit_identity_name_hint)
    private val emailField = field(R.id.email, R.string.edit_identity_email_label, R.string.edit_identity_email_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val replyToField = field(R.id.reply_to, R.string.edit_identity_reply_to_label,
        R.string.edit_identity_reply_to_hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val profileFields = ui.appearance.joinedFields.createGroup(
        context, ui.colors, descriptionField, nameField, emailField, replyToField,
    )
    private val signatureField = field(R.id.signature, R.string.account_settings_signature_label,
        R.string.edit_identity_signature_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        singleLine = false)
    private val signatureFields = ui.appearance.joinedFields.createGroup(context, ui.colors, signatureField)

    val signatureUse = NativeIdentityToggle(context, R.string.account_settings_signature_use_label).apply {
        id = R.id.signature_use
    }
    val signatureIsHtml = NativeIdentityToggle(context, R.string.account_settings_signature_is_html_label,
        R.string.account_settings_signature_is_html_summary, R.id.signature_is_html_summary).apply {
        id = R.id.signature_is_html
    }
    private val useGroup = ui.appearance.groupSurfaces.settingsGroup.create(context)
    private val htmlGroup = ui.appearance.groupSurfaces.settingsGroup.create(context)
    private val signatureLayout = LinearLayout(context).apply {
        id = R.id.signature_layout
        orientation = VERTICAL
    }
    private val previewTitle = ParagraphView(
        context, ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
        ui.textDensity, ui.fontResolver, ui.colors.ink,
    ).apply { setText(context.getString(R.string.account_settings_signature_preview)) }
    val preview = MessageWebView(context).apply {
        id = R.id.signature_html_preview
    }

    init {
        orientation = VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        useGroup.addRow(signatureUse, NativeGroupLayout.LayoutParams(-1, -2))
        htmlGroup.addRow(signatureIsHtml, NativeGroupLayout.LayoutParams(-1, -2))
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
    ): NativeLabeledTextField =
        ui.appearance.joinedFields.createField(context, ui.colors, context.getString(label)).apply {
            setPlaceholder(context.getString(placeholder))
            editor.id = id
            editor.inputType = input
            editor.setSingleLine(singleLine)
            if (!singleLine) editor.gravity = Gravity.TOP or Gravity.START
            editor.isSaveEnabled = true
        }

    fun bindAddressErrors(emailError: String?, replyToError: String?) {
        emailField.setError(emailError)
        replyToField.setError(replyToError)
    }

    fun bindSignatureVisibility(): Boolean {
        val showPreview = signatureUse.isChecked && signatureIsHtml.isChecked
        signatureLayout.isVisible = signatureUse.isChecked
        previewTitle.isVisible = showPreview
        preview.isVisible = showPreview
        return showPreview
    }

    fun rebindEnvironment() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        val spacing = ui.appearance.settingsSelectors.retentionSection
        val side = (spacing.sideInsetDp * ui.textDensity.density).roundToInt()
        val gap = (spacing.stackedGapDp * ui.textDensity.density).roundToInt()
        setPaddingRelative(side, gap, side, gap)
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        profileFields.bindPalette(ui.colors)
        signatureFields.bindPalette(ui.colors)
        ui.appearance.groupSurfaces.settingsGroup.bind(useGroup, ui.colors)
        ui.appearance.groupSurfaces.settingsGroup.bind(htmlGroup, ui.colors)
        signatureUse.rebind(ui)
        signatureIsHtml.rebind(ui)
        previewTitle.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
            ui.textDensity, ui.fontResolver)
        previewTitle.setTextColor(ui.colors.ink)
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
        bottomMargin = (ui.appearance.settingsSelectors.retentionSection.stackedGapDp *
            ui.textDensity.density).roundToInt()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindEnvironment()
    }

    override fun close() {
        if (closed) return
        closed = true
        signatureUse.close()
        signatureIsHtml.close()
        preview.stopLoading()
        (preview.parent as? ViewGroup)?.removeView(preview)
        preview.destroy()
    }
}

/** Keeps the checkbox state contract while the library owns switch rendering and interaction. */
class NativeIdentityToggle(
    context: Context,
    title: Int,
    detail: Int? = null,
    detailId: Int = View.NO_ID,
) : FrameLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private var closed = false
    private var listener: ((NativeIdentityToggle, Boolean) -> Unit)? = null
    private val titleView = ParagraphView(context,
        ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
        ui.textDensity, ui.fontResolver, ui.colors.ink).apply { setText(context.getString(title)) }
    private val detailView = detail?.let { stringId ->
        ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
            ui.textDensity, ui.fontResolver, ui.colors.muted).apply {
            id = detailId
            setText(context.getString(stringId))
        }
    }
    private val nativeSwitch = NativeMaterialSwitchView(context, ui.colors.switchPalette)
    private var row: NativeToggleRow? = null

    var isChecked: Boolean = false
        set(value) {
            field = value
            bindToggle()
        }

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        row = NativeToggleRow(context, titleView, detailView, nativeSwitch,
            onChanged = { checked ->
                if (!closed && isEnabled && isShown && isAttachedToWindow && checked != isChecked) {
                    isChecked = checked
                    listener?.invoke(this, checked)
                }
            }).also { addView(it, LayoutParams(-1, -2)) }
        bindToggle()
    }

    fun setOnCheckedChangeListener(listener: ((NativeIdentityToggle, Boolean) -> Unit)?) {
        this.listener = listener
    }

    private fun bindToggle() {
        row?.bindToggle(isChecked, isEnabled, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
    }

    fun rebind(environment: ReverbUiEnvironment) {
        if (closed) return
        ui = environment
        titleView.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
            ui.textDensity, ui.fontResolver)
        titleView.setTextColor(ui.colors.ink)
        detailView?.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
            ui.textDensity, ui.fontResolver)
        detailView?.setTextColor(ui.colors.muted)
        bindToggle()
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        row?.close()
    }
}
