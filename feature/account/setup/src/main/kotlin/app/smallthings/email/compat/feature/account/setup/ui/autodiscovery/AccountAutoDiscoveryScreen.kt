package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.content.Context
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.feature.account.oauth.R as OAuthR
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthView
import app.smallthings.email.compat.feature.account.setup.R
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.AutoDiscoveryUiResult
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow

internal fun AccountAutoDiscoveryScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: (AutoDiscoveryUiResult) -> Unit,
    onBack: () -> Unit,
    onScanQrCodeClick: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) },
        onNext = { viewModel.event(Event.OnNextClicked) }, scrollHeader = true)
    val status = screen.status()
    val retry = screen.button(context.getString(R.string.account_setup_native_retry)) {
        viewModel.event(Event.OnRetryClicked)
    }.also { screen.add(it) }
    lateinit var qrReveal: NativeDiscoveryReveal
    val importQr = screen.button(context.getString(R.string.account_setup_native_import_qr)) {
        if (qrReveal.acceptsNativeInput) onScanQrCodeClick()
    }
    val initialState = viewModel.state.value
    qrReveal = NativeDiscoveryReveal(context, lifecycleOwner,
        !initialState.isLoading && initialState.error == null && initialState.emailAddress.value.isBlank(),
        importQr, screen.dp(screen.appearance.settingsSelectors.recordingSection.bodyGapDp))
        .also { screen.add(it, gap = 0) }
    val configurationTitle = screen.label("", 16f)
    val configurationSubtitle = screen.label("", 14f)
    val configurationDetails = screen.label("", 14f)
    lateinit var detailsReveal: NativeDiscoveryReveal
    val editConfiguration = screen.button(
        context.getString(R.string.account_setup_auto_discovery_result_edit_configuration_button_label),
    ) {
        if (detailsReveal.acceptsNativeInput) viewModel.event(Event.OnEditConfigurationClicked)
    }
    val groupRecipe = screen.appearance.groupSurfaces.settingsGroup
    val detailsContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(configurationDetails)
        addView(editConfiguration)
    }
    detailsReveal = NativeDiscoveryReveal(context, lifecycleOwner,
        initialState.autoDiscoverySettings?.isTrusted == false, detailsContent)
    val summaryContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val inset = screen.dp(screen.appearance.detailCards.paddingDp)
        setPadding(inset, inset, inset, inset)
        addView(configurationTitle)
        addView(configurationSubtitle)
        addView(detailsReveal)
    }
    val summary = groupRecipe.create(context).apply {
        addRow(summaryContent, NativeGroupLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        isClickable = true
        isFocusable = true
    }.also { screen.add(it) }
    var expanded = false
    var hadSettings = false
    summary.setOnClickListener {
        if (viewModel.state.value.autoDiscoverySettings == null) {
            viewModel.event(Event.OnEditConfigurationClicked)
        } else {
            expanded = !expanded
            detailsReveal.visible(expanded)
        }
    }
    val approval = NativeToggleRow(
        context,
        screen.label(context.getString(R.string.account_setup_auto_discovery_result_approval_checkbox_label)),
        null,
        NativeMaterialSwitchView(context, screen.environment.colors.switchPalette),
        onChanged = { viewModel.event(Event.ResultApprovalChanged(it)) },
    )
    val approvalGroup = groupRecipe.create(context).apply {
        addRow(approval, NativeGroupLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
    }.also { screen.add(it) }
    val approvalError = screen.label("", 12f).also { screen.add(it) }
    val email = screen.field(context.getString(R.string.account_setup_native_email_address),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) {
        viewModel.event(Event.EmailAddressChanged(it))
    }
    email.view.editor.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS)
    val googleSignIn = screen.button(context.getString(OAuthR.string.account_oauth_sign_in_with_google_button)) {
        viewModel.event(Event.OnGoogleSignInClicked)
    }.also {
        it.tag = "GoogleSignInEntry"
        screen.add(it)
    }
    val password = screen.field(context.getString(R.string.account_setup_native_password),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) {
        viewModel.event(Event.PasswordChanged(it))
    }
    password.view.editor.isSaveEnabled = false
    password.view.editor.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
    var passwordVisible = false
    lateinit var passwordToggle: NativeMaterialButtonView
    passwordToggle = screen.button(context.getString(R.string.account_setup_native_show_password)) {
        passwordVisible = !passwordVisible
        val selection = password.view.editor.selectionStart.coerceAtLeast(0)
        password.view.editor.transformationMethod =
            if (passwordVisible) null else PasswordTransformationMethod.getInstance()
        password.view.editor.setSelection(selection.coerceAtMost(password.view.editor.length()))
        passwordToggle.bind(context.getString(if (passwordVisible) R.string.account_setup_native_hide_password
            else R.string.account_setup_native_show_password), true, screen.environment.colors.buttonPalette)
    }
    password.view.setTrailingContent(passwordToggle)
    screen.onEnvironmentChanged { environment ->
        groupRecipe.bind(summary, environment.colors)
        groupRecipe.bind(approvalGroup, environment.colors)
        approval.bindToggle(viewModel.state.value.configurationApproved.value == true, true,
            environment.textDensity.density, environment.colors.ink, environment.colors.switchPalette)
        approvalError.setTextColor(environment.colors.error)
        passwordToggle.bind(context.getString(if (passwordVisible) R.string.account_setup_native_hide_password
            else R.string.account_setup_native_show_password), true, environment.colors.buttonPalette)
    }
    var oauth: View? = null
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            is Effect.NavigateBack -> onBack()
            is Effect.NavigateNext -> onNext(it.result)
        }
    }, render = { state ->
        val ready = !state.isLoading && state.error == null
        status.bind(state.isLoading, when {
            state.isLoading -> context.getString(R.string.account_setup_auto_discovery_loading_message)
            state.error != null -> context.getString(R.string.account_setup_auto_discovery_loading_error) +
                "\n" + state.error.toAutoDiscoveryErrorString(context.resources)
            else -> null
        }, state.error != null)
        retry.visibility = if (state.error != null) View.VISIBLE else View.GONE
        qrReveal.visible(ready && state.emailAddress.value.isBlank())
        email.view.visibility = if (ready) View.VISIBLE else View.GONE
        googleSignIn.visibility = if (ready && state.configStep == ConfigStep.EMAIL_ADDRESS) View.VISIBLE else View.GONE
        email.bind(state.emailAddress.value, state.emailAddress.error?.toAutoDiscoveryValidationErrorString(context.resources))
        password.view.visibility = if (ready && state.configStep == ConfigStep.PASSWORD) View.VISIBLE else View.GONE
        password.bind(state.password.value, state.password.error?.toAutoDiscoveryValidationErrorString(context.resources))
        val settings = state.autoDiscoverySettings
        summary.visibility = if (ready && state.configStep != ConfigStep.EMAIL_ADDRESS) View.VISIBLE else View.GONE
        configurationTitle.setText(if (settings == null)
            R.string.account_setup_auto_discovery_result_header_title_configuration_not_found
            else R.string.account_setup_auto_discovery_status_header_title_configuration_found)
        configurationSubtitle.setText(when {
            settings == null -> R.string.account_setup_auto_discovery_result_header_subtitle_configuration_not_found
            settings.isTrusted -> R.string.account_setup_auto_discovery_result_header_subtitle_configuration_trusted
            else -> R.string.account_setup_auto_discovery_result_header_subtitle_configuration_untrusted
        })
        if (settings != null && !hadSettings) expanded = !settings.isTrusted
        hadSettings = settings != null
        configurationDetails.text = buildString {
            if (settings != null && !settings.isTrusted) {
                append(context.getString(R.string.account_setup_auto_discovery_result_disclaimer_untrusted_configuration))
                append("\n\n")
            }
            (settings?.incomingServerSettings as? ImapServerSettings)?.let {
                append("IMAP: "); append(it.hostname.value); append(':'); append(it.port.value)
                append("\n"); append(it.connectionSecurity.toAutoDiscoveryConnectionSecurityString(context.resources))
                append("\n"); append(it.username); append("\n\n")
            }
            (settings?.outgoingServerSettings as? SmtpServerSettings)?.let {
                append("SMTP: "); append(it.hostname.value); append(':'); append(it.port.value)
                append("\n"); append(it.connectionSecurity.toAutoDiscoveryConnectionSecurityString(context.resources))
                append("\n"); append(it.username)
            }
        }
        detailsReveal.visible(expanded && settings != null)
        val needsApproval = ready && settings != null && !settings.isTrusted
        approvalGroup.visibility = if (needsApproval) View.VISIBLE else View.GONE
        val environment = screen.environment
        approval.bindToggle(state.configurationApproved.value == true, true,
            environment.textDensity.density, environment.colors.ink, environment.colors.switchPalette)
        val error = state.configurationApproved.error?.toAutoDiscoveryValidationErrorString(context.resources)
        approvalError.text = error
        approvalError.visibility = if (needsApproval && error != null) View.VISIBLE else View.GONE
        val showOAuth = ready && state.configStep == ConfigStep.OAUTH
        if (!showOAuth) {
            oauth?.let(screen.content::removeView)
            oauth = null
        }
        if (showOAuth && oauth == null) {
            oauth = AccountOAuthView(context, lifecycleOwner, onOAuthResult = {
                if (viewModel.state.value.configStep == ConfigStep.OAUTH) viewModel.event(Event.OnOAuthResult(it))
            }, viewModel = viewModel.oAuthViewModel,
                isEnabled = settings?.isTrusted == true || state.configurationApproved.value == true)
                .also { screen.add(it) }
        }
        oauth?.isEnabled = settings?.isTrusted == true || state.configurationApproved.value == true
        screen.nextButton.visibility = if (state.isNextButtonVisible) View.VISIBLE else View.GONE
        screen.setNextEnabled(!state.isLoading)
    })
    return screen
}
