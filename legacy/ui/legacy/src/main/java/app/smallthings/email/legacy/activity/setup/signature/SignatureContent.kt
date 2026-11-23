package app.smallthings.email.legacy.activity.setup.signature

import android.content.Context
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.core.widget.doAfterTextChanged
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.feature.mail.message.composer.signature.configureForSignaturePreview
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeLabeledTextFieldStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import app.smallthings.email.core.ui.theme.api.nativeColorScheme

/** Retained editors keep the keyboard, selection and preview alive across state updates. */
internal class SignatureContent(
    context: Context,
    private val onEvent: (Event) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val colors = context.nativeColorScheme()
    private val handler = Handler(Looper.getMainLooper())
    private var binding = false
    private var closed = false
    private var preview: MessageWebView? = null
    private var configuredPreview: WebViewConfig? = null
    private var pendingPreview: Runnable? = null
    private var previewHtml: String? = null
    private var lastLocations: List<Pair<Int, String>> = emptyList()

    private val useSignature = checkBox(R.string.account_settings_signature_use_label) {
        onEvent(Event.UseSignatureChange(it))
    }
    private val settings = LinearLayout(context).apply { orientation = VERTICAL; clipChildren = false; clipToPadding = false }
    private val settingsVisibility = SignatureVisibility(context).apply { addView(settings, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val html = checkBox(R.string.account_settings_signature_is_html_label) {
        if (settingsVisibility.admitsInput) onEvent(Event.OnFormatSignatureAsHtmlCheck(it))
    }
    private val editor = NativeLabeledTextField(
        context,
        colors.pageControls,
        context.getString(R.string.account_settings_signature_label),
        NativeLabeledTextFieldStyle(
            errorColor = colors.error,
            editorStyle = NativeTextFieldStyle(
                radiusDp = 4f,
                minHeightDp = 56f,
                verticalPaddingDp = 16f,
                textStyle = NativeTextStyle(16f, 24f, letterSpacingSp = .5f),
            ),
            containerColor = colors.surface,
        ),
    ).apply {
        this.editor.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false)
            gravity = Gravity.TOP or Gravity.START
            doAfterTextChanged { if (!binding && !closed && settingsVisibility.admitsInput) onEvent(Event.SignatureChange(it?.toString().orEmpty())) }
        }
    }
    private val clear: NativeText = NativeText(
        context, colors.pageControls, NativeTextStyle(14f, 20f, 500), NativeTextRole.ACCENT,
    ).apply {
        text = context.getString(R.string.account_settings_signature_clear_label)
        minHeight = dp(48)
        gravity = Gravity.CENTER
        isFocusable = true
        setOnClickListener {
            if (!closed && settingsVisibility.admitsInput && clearVisibility.admitsInput) onEvent(Event.SignatureChange(""))
        }
    }
    private val clearVisibility: SignatureVisibility = SignatureVisibility(context).apply { addView(clear, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val previewContainer = LinearLayout(context).apply { orientation = VERTICAL }
    private val previewVisibility = SignatureVisibility(context, slides = true).apply { addView(previewContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val locations = RadioGroup(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        addView(useSignature, fullWidth())
        addView(settingsVisibility, fullWidth())
        settings.addView(html, fullWidth())
        settings.addView(label(R.string.account_settings_signature_is_html_summary, 12f), inset())
        settings.addView(editor, inset())
        settings.addView(clearVisibility, inset())
        previewContainer.addView(label(R.string.account_settings_signature_preview), fullWidth())
        settings.addView(previewVisibility, inset())
        settings.addView(label(R.string.account_settings_signature__location_label), inset())
        settings.addView(locations, inset())
        locations.setOnCheckedChangeListener { group, checkedId ->
            if (!binding && !closed && settingsVisibility.admitsInput) {
                val option = group.findViewById<RadioButton>(checkedId)?.tag as? Pair<*, *>
                val id = option?.first as? Int
                val title = option?.second as? String
                if (id != null && title != null) onEvent(Event.SignatureLocationChange(id to title))
            }
        }
    }

    fun bind(state: AccountSetupCompositionContract.State) {
        if (closed) return
        binding = true
        try {
            useSignature.isChecked = state.useSignature
            settingsVisibility.show(state.useSignature)
            html.isChecked = state.saveSignatureAsHtml
            editor.setLabel(
                context.getString(
                    if (state.saveSignatureAsHtml) R.string.account_settings_signature_html_label
                    else R.string.account_settings_signature_label,
                ),
            )
            if (editor.editor.text.toString() != state.signature) {
                val selection = editor.editor.selectionStart.coerceAtLeast(0)
                editor.editor.setText(state.signature)
                editor.editor.setSelection(selection.coerceAtMost(state.signature.length))
            }
            clearVisibility.show(state.signature.isNotBlank())
            if (lastLocations != state.signatureLocations) {
                lastLocations = state.signatureLocations
                locations.removeAllViews()
                lastLocations.forEach { option ->
                    locations.addView(RadioButton(context).apply {
                        id = View.generateViewId()
                        tag = option
                        text = option.second
                        textSize = 16f
                        setTextColor(colors.ink)
                        buttonTintList = checkColors()
                        minHeight = dp(48)
                    })
                }
            }
            for (index in 0 until locations.childCount) {
                val button = locations.getChildAt(index) as RadioButton
                button.isChecked = button.tag == state.selectedSignatureLocations
            }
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

    private fun label(resource: Int, size: Float = 16f) =
        NativeText(context, colors.pageControls, NativeTextStyle(size, if (size == 12f) 16f else 24f)).apply {
            text = context.getString(resource)
        }

    private fun checkBox(resource: Int, changed: (Boolean) -> Unit) = CheckBox(context).apply {
        text = context.getString(resource)
        textSize = 16f
        setTextColor(colors.ink)
        buttonTintList = checkColors()
        minHeight = dp(48)
        setPadding(dp(16), dp(4), dp(16), dp(4))
        setOnCheckedChangeListener { _, checked -> if (!binding && !closed) changed(checked) }
    }

    private fun checkColors() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(colors.primary, colors.onSurfaceVariant),
    )

    override fun close() {
        if (closed) return
        closed = true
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
    private fun inset() = fullWidth().apply { setMargins(dp(16), dp(8), dp(16), dp(8)) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
