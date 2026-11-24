package app.smallthings.email.legacy.activity.setup.signature

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.feature.mail.message.composer.signature.configureForSignaturePreview
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/** Retained editors keep the keyboard, selection and preview alive across state updates. */
internal class SignatureContent(
    context: Context,
    private val onEvent: (Event) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val labels = mutableListOf<Pair<ParagraphView, NativeTypographyRole>>()
    private var currentState: AccountSetupCompositionContract.State? = null
    private val handler = Handler(Looper.getMainLooper())
    private var binding = false
    private var closed = false
    private var preview: MessageWebView? = null
    private var configuredPreview: WebViewConfig? = null
    private var pendingPreview: Runnable? = null
    private var previewHtml: String? = null

    private val useSignature = toggle(R.string.account_settings_signature_use_label) {
        onEvent(Event.UseSignatureChange(it))
    }
    private val settings = LinearLayout(context).apply { orientation = VERTICAL; clipChildren = false; clipToPadding = false }
    private val settingsVisibility = SignatureVisibility(context).apply { addView(settings, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val html = toggle(R.string.account_settings_signature_is_html_label, R.string.account_settings_signature_is_html_summary) {
        if (settingsVisibility.admitsInput) onEvent(Event.OnFormatSignatureAsHtmlCheck(it))
    }
    private val editor = appearance.joinedFields.createField(context, ui.colors,
        context.getString(R.string.account_settings_signature_label)).apply {
        this.editor.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false)
            gravity = Gravity.TOP or Gravity.START
            doAfterTextChanged { if (!binding && !closed && settingsVisibility.admitsInput) onEvent(Event.SignatureChange(it?.toString().orEmpty())) }
        }
    }
    private val fieldGroup = appearance.joinedFields.createGroup(context, ui.colors, editor)
    private val clear: NativeMaterialButtonView = NativeMaterialButtonView(
        context, appearance.buttons.neutralText, ui.textDensity, ui.fontResolver, onClick = {
            if (!closed && settingsVisibility.admitsInput && clearVisibility.admitsInput) onEvent(Event.SignatureChange(""))
        },
    )
    private val clearVisibility: SignatureVisibility = SignatureVisibility(context).apply {
        addView(NativeButtonTouchTarget(clear), android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.END))
    }
    private val previewContainer = LinearLayout(context).apply { orientation = VERTICAL }
    private val previewVisibility = SignatureVisibility(context, slides = true).apply { addView(previewContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val locations = appearance.settingsSelectors.createSegmentedControl(context, ui.colors.settingsControls,
        ui.textDensity.density, inputAllowed = { !closed && settingsVisibility.admitsInput })
    private val locationTarget = ReverbSegmentedTouchTarget(context, locations) { !closed && settingsVisibility.admitsInput }
    private val signatureGroup = group(useSignature)
    private val htmlGroup = group(html)

    init {
        orientation = VERTICAL
        addView(signatureGroup, spaced())
        addView(settingsVisibility, fullWidth())
        settings.addView(htmlGroup, spaced())
        settings.addView(fieldGroup.view, spaced())
        settings.addView(clearVisibility, spaced())
        previewContainer.addView(label(R.string.account_settings_signature_preview).apply { isAccessibilityHeading = true }, fullWidth())
        settings.addView(previewVisibility, spaced())
        settings.addView(label(R.string.account_settings_signature__location_label).apply { isAccessibilityHeading = true }, fullWidth())
        settings.addView(locationTarget, spaced())
        locations.onSelectionRequest = { id ->
            val option = currentState?.signatureLocations?.firstOrNull { it.first.toString() == id }
            if (option != null && !binding && !closed && settingsVisibility.admitsInput) {
                onEvent(Event.SignatureLocationChange(option))
                true
            } else false
        }
        bindAppearance()
    }

    fun bind(state: AccountSetupCompositionContract.State) {
        if (closed) return
        currentState = state
        binding = true
        try {
            bindControls(state)
            settingsVisibility.show(state.useSignature)
            editor.setLabel(
                context.getString(
                    if (state.saveSignatureAsHtml) R.string.account_settings_signature_html_label
                    else R.string.account_settings_signature_label,
                ),
            )
            if (editor.editor.text.toString() != state.signature) {
                val selection = editor.editor.selectionStart.coerceAtLeast(0)
                val end = editor.editor.selectionEnd.coerceAtLeast(0)
                editor.editor.setText(state.signature)
                editor.editor.setSelection(selection.coerceAtMost(state.signature.length), end.coerceAtMost(state.signature.length))
            }
            clearVisibility.show(state.signature.isNotBlank())
            bindPreview(state)
        } finally {
            binding = false
        }
    }

    private fun bindPreview(state: AccountSetupCompositionContract.State) {
        val config = state.webViewConfig
        val visible = state.useSignature && state.saveSignatureAsHtml && config != null
        previewVisibility.show(state.saveSignatureAsHtml && config != null)
        if (!visible) {
            pendingPreview?.let(handler::removeCallbacks)
            pendingPreview = null
            return
        }
        val webView = preview ?: MessageWebView(context).also {
            preview = it
            it.minimumHeight = dp(1)
            it.isVerticalScrollBarEnabled = false
            it.isHorizontalScrollBarEnabled = false
            previewContainer.addView(it, fullWidth())
        }
        if (configuredPreview != config) {
            webView.configureForSignaturePreview(requireNotNull(config))
            configuredPreview = config
        }
        val html = state.signaturePreviewHtmlText.orEmpty()
        if (previewHtml == html && pendingPreview == null) return
        pendingPreview?.let(handler::removeCallbacks)
        pendingPreview = Runnable {
            pendingPreview = null
            if (!closed && previewHtml != html) {
                previewHtml = html
                webView.displayHtmlContentWithInlineAttachments(
                    htmlText = html,
                    attachmentResolver = null,
                    onPageFinishedListener = null,
                )
            }
        }.also { handler.postDelayed(it, LegacyIdentitySignatureWebViewConfigurator.PREVIEW_DEBOUNCE.inWholeMilliseconds) }
    }

    private fun label(resource: Int, role: NativeTypographyRole = NativeTypographyRole.BODY_LARGE) =
        ParagraphView(context, appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.settingsControls.content).also {
            it.setText(context.getString(resource))
            labels += it to role
        }

    private fun toggle(title: Int, detail: Int? = null, changed: (Boolean) -> Unit) =
        NativeToggleRow(context, label(title), detail?.let { label(it, NativeTypographyRole.BODY_MEDIUM) },
            NativeMaterialSwitchView(context, ui.colors.switchPalette), onChanged = {
                if (!binding && !closed) changed(it)
            })

    private fun group(row: NativeToggleRow) = appearance.groupSurfaces.settingsGroup.create(context).apply {
        addRow(row, NativeGroupLayout.LayoutParams(-1, -2))
    }

    fun bindAppearance() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        for ((text, role) in labels) {
            text.setTypography(appearance.typography[role], ui.textDensity, ui.fontResolver)
            text.setTextColor(if (role == NativeTypographyRole.BODY_MEDIUM) ui.colors.settingsControls.muted else ui.colors.settingsControls.content)
        }
        appearance.groupSurfaces.settingsGroup.bind(signatureGroup, ui.colors)
        appearance.groupSurfaces.settingsGroup.bind(htmlGroup, ui.colors)
        fieldGroup.bindPalette(ui.colors)
        clear.bindTypography(ui.textDensity, ui.fontResolver)
        clear.bind(context.getString(R.string.account_settings_signature_clear_label), true, ui.colors.buttonPalette)
        currentState?.let(::bindControls)
    }

    private fun bindControls(state: AccountSetupCompositionContract.State) {
        useSignature.bindToggle(state.useSignature, true, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        html.bindToggle(state.saveSignatureAsHtml, state.useSignature, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        locations.bind(state.signatureLocations.map { NativeChoice(it.first.toString(), it.second, enabled = state.useSignature) },
            state.selectedSignatureLocations.first.toString(), ui.colors.settingsControls, ui.textDensity.density)
    }

    override fun close() {
        if (closed) return
        closed = true
        useSignature.close()
        html.close()
        clear.close()
        locationTarget.close()
        settingsVisibility.close()
        clearVisibility.close()
        previewVisibility.close()
        pendingPreview?.let(handler::removeCallbacks)
        pendingPreview = null
        preview?.let {
            previewContainer.removeView(it)
            it.stopLoading()
            it.destroy()
        }
        preview = null
    }

    private fun fullWidth() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun spaced() = fullWidth().apply { bottomMargin = dp(appearance.settingsSelectors.recordingSection.bodyGapDp) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
