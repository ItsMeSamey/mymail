package app.smallthings.email.legacy.activity.setup.signature

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.EditText
import android.content.res.ColorStateList
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormGroup
import androidx.core.widget.doAfterTextChanged
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.activity.setup.CompositionEditorPolicy
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.core.android.webkit.WebViewConfig
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.nativeui.MailParagraph

/** Retained editors keep the keyboard, selection and preview alive across state updates. */
internal class SignatureContent(
    context: Context,
    private val onEvent: (Event) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var paragraphColors = context.mailParagraphColors()
    private val labels = mutableListOf<Pair<MailParagraph, MailParagraphRole>>()
    private var currentState: AccountSetupCompositionContract.State? = null
    private val handler = Handler(Looper.getMainLooper())
    private var binding = false
    private var closed = false
    private var preview: NativeMessageBodyView? = null
    private var configuredPreview: WebViewConfig? = null
    private var pendingPreview: Runnable? = null
    private var requestedHtml: String? = null

    private val useSignature = toggle(R.string.account_settings_signature_use_label) {
        onEvent(Event.UseSignatureChange(it))
    }
    private val settings = LinearLayout(context).apply { orientation = VERTICAL; clipChildren = false; clipToPadding = false }
    private val settingsVisibility = SignatureVisibility(context).apply { addView(settings, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val html = toggle(R.string.account_settings_signature_is_html_label, R.string.account_settings_signature_is_html_summary) {
        if (settingsVisibility.admitsInput) onEvent(Event.OnFormatSignatureAsHtmlCheck(it))
    }
    private val editor = EditText(context).apply {
        id = View.generateViewId()
        setTextAppearance(R.style.TextAppearance_Email_BodyLarge)
        typeface = android.graphics.Typeface.DEFAULT
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(false)
        gravity = Gravity.TOP or Gravity.START
        doAfterTextChanged {
            if (!binding && !closed && settingsVisibility.admitsInput) onEvent(Event.SignatureChange(it?.toString().orEmpty()))
        }
    }
    private val editorLabel = label(R.string.account_settings_signature_label, MailParagraphRole.BODY_SMALL).apply {
        labelFor = editor.id
    }
    private val fieldGroup = MailFormGroup(context).apply {
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
            addView(editorLabel, fullWidth())
            addView(editor, fullWidth())
        })
    }
    private val clear: MaterialActionButton = MaterialActionButton(
        context, MaterialActionButton.Role.NEUTRAL_TEXT, {
            if (!closed && settingsVisibility.admitsInput && clearVisibility.admitsInput) onEvent(Event.SignatureChange(""))
        },
    )
    private val clearVisibility: SignatureVisibility = SignatureVisibility(context).apply {
        addView(clear, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.END))
    }
    private val previewContainer = LinearLayout(context).apply { orientation = VERTICAL }
    private val previewVisibility = SignatureVisibility(context, slides = true).apply { addView(previewContainer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    private val locations = SettingsSegments(context)
    private val signatureGroup = group(useSignature)
    private val htmlGroup = group(html)

    init {
        orientation = VERTICAL
        addView(signatureGroup, spaced())
        addView(settingsVisibility, fullWidth())
        settings.addView(htmlGroup, spaced())
        settings.addView(fieldGroup, spaced())
        settings.addView(clearVisibility, spaced())
        previewContainer.addView(label(R.string.account_settings_signature_preview).apply { isAccessibilityHeading = true }, fullWidth())
        settings.addView(previewVisibility, spaced())
        settings.addView(label(R.string.account_settings_signature__location_label).apply { isAccessibilityHeading = true }, fullWidth())
        settings.addView(locations, spaced())
        bindAppearance()
    }

    fun bind(state: AccountSetupCompositionContract.State) {
        if (closed) return
        currentState = state
        binding = true
        try {
            bindControls(state)
            settingsVisibility.show(state.useSignature)
            editorLabel.setPlainText(
                context.getString(
                    if (state.saveSignatureAsHtml) R.string.account_settings_signature_html_label
                    else R.string.account_settings_signature_label,
                ),
            )
            if (editor.text.toString() != state.signature) {
                val selection = editor.selectionStart.coerceAtLeast(0)
                val end = editor.selectionEnd.coerceAtLeast(0)
                editor.setText(state.signature)
                editor.setSelection(selection.coerceAtMost(state.signature.length), end.coerceAtMost(state.signature.length))
            }
            clearVisibility.show(state.signature.isNotBlank())
            bindPreview(state)
        } finally {
            binding = false
        }
    }

    private fun bindPreview(state: AccountSetupCompositionContract.State) {
        val config = state.webViewConfig
        val policy = CompositionEditorPolicy
        val visible = policy.preview(false, state.saveSignatureAsHtml, config != null, false)
        previewVisibility.show(visible and policy.VISIBLE != 0)
        // Hiding can synchronously cancel input. Sample the retained request after it.
        val display = policy.preview(state.useSignature, state.saveSignatureAsHtml, config != null, requestedHtml != null)
        if (display and policy.ACTIVE == 0) {
            pendingPreview?.let(handler::removeCallbacks)
            pendingPreview = null
            if (display and policy.RETIRE != 0) preview?.retire()
            requestedHtml = null
            return
        }
        val desiredConfig = checkNotNull(config)
        val webView = preview ?: NativeMessageBodyView(context).also {
            preview = it
            it.minimumHeight = dp(1)
            it.isVerticalScrollBarEnabled = false
            it.isHorizontalScrollBarEnabled = false
            previewContainer.addView(it, fullWidth())
        }
        val html = state.signaturePreviewHtmlText.orEmpty()
        // Rebinding an unrelated control must not restart a pending render's deadline.
        val draw = policy.rebind(requestedHtml == html, configuredPreview == desiredConfig)
        if (draw and policy.SCHEDULE == 0) return
        if (draw and policy.CONFIGURE != 0) {
            webView.configure(desiredConfig)
            configuredPreview = desiredConfig
        }
        requestedHtml = html
        pendingPreview?.let(handler::removeCallbacks)
        pendingPreview = Runnable {
            pendingPreview = null
            webView.displaySignature(html)
        }.also { handler.postDelayed(it, LegacyIdentitySignatureWebViewConfigurator.PREVIEW_DEBOUNCE.inWholeMilliseconds) }
    }

    private fun label(resource: Int, role: MailParagraphRole = MailParagraphRole.BODY_LARGE) =
        MailParagraph(context, role, paragraphColors.onSurface).also {
            it.setPlainText(context.getString(resource))
            labels += it to role
        }

    private fun toggle(title: Int, detail: Int? = null, changed: (Boolean) -> Unit) =
        SettingsToggleRow(context, label(title), detail?.let { label(it, MailParagraphRole.BODY_MEDIUM) },
            SettingsSwitchMark(context, darkTheme = context.nativeThemeIsDark()), onChanged = {
                if (!binding && !closed) changed(it)
            })

    private fun group(row: SettingsToggleRow) = MailFormGroup(context).apply {
        addView(row, LayoutParams(-1, -2))
    }

    fun bindAppearance() {
        if (closed) return
        paragraphColors = context.mailParagraphColors()
        for ((text, role) in labels) {
            text.setTextColor(if (role == MailParagraphRole.BODY_MEDIUM) paragraphColors.onSurfaceVariant else paragraphColors.onSurface)
        }
        val reader = context.nativeReaderPalette()
        val dark = context.nativeThemeIsDark()
        listOf(signatureGroup, htmlGroup, fieldGroup).forEach { it.bindPalette(reader, dark) }
        editorLabel.setTextColor(reader.onSurfaceVariant)
        editor.setTextColor(reader.onSurface)
        editor.backgroundTintList = ColorStateList.valueOf(reader.primary)

        clear.bind(context.getString(R.string.account_settings_signature_clear_label), true, context.nativeThemeIsDark())
        currentState?.let(::bindControls)
    }

    private fun bindControls(state: AccountSetupCompositionContract.State) {
        useSignature.bindToggle(state.useSignature, true, context.nativeThemeIsDark(), resources.displayMetrics.density)
        html.bindToggle(state.saveSignatureAsHtml, state.useSignature, context.nativeThemeIsDark(), resources.displayMetrics.density)
        locations.bind(state.signatureLocations.map { it.first.toString() to it.second },
            state.selectedSignatureLocations.first.toString(), state.useSignature) { id ->
            val option = currentState?.signatureLocations?.firstOrNull { it.first.toString() == id }
            if (option != null && !binding && !closed && settingsVisibility.admitsInput) {
                onEvent(Event.SignatureLocationChange(option))
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        useSignature.close()
        html.close()
        clear.close()
        locations.close()
        settingsVisibility.close()
        clearVisibility.close()
        previewVisibility.close()
        pendingPreview?.let(handler::removeCallbacks)
        pendingPreview = null
        preview?.let {
            previewContainer.removeView(it)
            it.retire()
        }
        preview = null
        requestedHtml = null
    }

    private fun fullWidth() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun spaced() = fullWidth().apply { bottomMargin = dp(8) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
