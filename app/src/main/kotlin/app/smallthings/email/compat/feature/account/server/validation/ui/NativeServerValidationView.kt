package app.smallthings.email.compat.feature.account.server.validation.ui

import android.content.Context
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthView
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorScreen
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorViewModel
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext.get
import org.koin.core.parameter.parametersOf
import org.smallthingz.ui.MaterialActionButton
import app.smallthings.email.android.R as CommonR

internal class NativeServerValidationView(
    context: Context,
    private val owner: LifecycleOwner,
    private val viewModel: ServerValidationContract.ViewModel,
    private val title: String,
    private val onNext: () -> Unit,
    private val onBack: () -> Unit,
) : FrameLayout(context) {
    private var job: Job? = null
    private var loaded = false
    private var displayed: Any? = null
    private var itemHost: ValidationItemTransition? = null
    private var certificateStore: ViewModelStore? = null
    init {
        setupBack(owner) { viewModel.event(Event.OnBackClicked) }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        job = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects { effect ->
                        when (effect) { is Effect.NavigateNext -> onNext(); Effect.NavigateBack -> onBack() }
                    }
                }
                if (!isAttachedToWindow) return@repeatOnLifecycle
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.state.collect(::render)
                }
                if (!loaded) { loaded = true; viewModel.event(Event.LoadAccountStateAndValidate) }
            }
        }
        job?.start()
    }

    override fun onDetachedFromWindow() {
        job?.cancel()
        job = null
        if (certificateStore != null) {
            retireCertificatePrompt()
            displayed = null
        }
        super.onDetachedFromWindow()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun text(value: String, role: Int = R.style.TextAppearance_Email_BodyMedium,
        error: Boolean = false) = ValidationLabel(context, value, role, error)
    private fun button(label: String, emphasized: Boolean = false, action: () -> Unit) =
        ValidationAction(context, label, emphasized, action)
    private fun retireCertificatePrompt() {
        val store = certificateStore ?: return
        certificateStore = null
        removeAllViews()
        store.clear()
    }

    private fun render(state: ServerValidationContract.State) {
        val error = state.error
        val screenKey: Any = when {
            error is ServerValidationContract.Error.CertificateError -> error to state.serverSettings
            error != null -> error
            state.isSuccess -> "success"
            state.needsAuthorization -> "oauth"
            else -> "loading"
        }
        if (displayed == screenKey) return
        displayed = screenKey
        retireCertificatePrompt()
        if (error is ServerValidationContract.Error.CertificateError) {
            itemHost?.close()
            itemHost = null
            removeAllViews()
            val settings = checkNotNull(state.serverSettings)
            val snapshot = ServerCertificateError(settings.host, settings.port, error.certificateChain.toList())
            val store = ViewModelStore()
            certificateStore = store
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    get().get<ServerCertificateErrorViewModel> { parametersOf(snapshot) } as T
            }
            val promptOwner = object : ViewModelStoreOwner {
                override val viewModelStore = store
            }
            val certificateViewModel = ViewModelProvider(promptOwner, factory)[ServerCertificateErrorViewModel::class.java]
            addView(ServerCertificateErrorScreen(context, owner,
                onServerCertificateAcceptClick = {
                    if (certificateStore === store) viewModel.event(Event.OnCertificateAccepted)
                },
                onBack = { if (certificateStore === store) viewModel.event(Event.OnBackClicked) },
                viewModel = certificateViewModel), LayoutParams(-1, -1))
            return
        }
        if (itemHost == null) {
            removeAllViews()
            val layout = ValidationPage(context)
            layout.addView(ValidationToolbar(context, title), LinearLayout.LayoutParams(-1, -2))
            val host = ValidationItemTransition(context, owner)
            itemHost = host
            layout.addView(ScrollView(context).apply {
                isFillViewport = true
                addView(host, LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            layout.addView(LinearLayout(context).apply {
                setPadding(dp(16), dp(8), dp(16), dp(12))
                addView(button(context.getString(CommonR.string.account_common_button_back)) {
                    viewModel.event(Event.OnBackClicked)
                })
            }, LinearLayout.LayoutParams(-1, -2))
            addView(layout, LayoutParams(-1, -1))
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        when {
            state.error != null -> {
                content.addView(text(context.getString(if (viewModel.isIncomingValidation)
                    R.string.account_server_validation_incoming_loading_error else R.string.account_server_validation_outgoing_loading_error), R.style.TextAppearance_Email_TitleMedium))
                content.addView(text(state.error.toResourceString(resources), error = true))
                content.addView(button(context.getString(R.string.account_server_validation_retry), emphasized = true) {
                    viewModel.event(Event.OnRetryClicked)
                })
            }
            state.needsAuthorization && !state.isSuccess -> {
                content.addView(text(context.getString(R.string.account_server_validation_sign_in)))
                content.addView(AccountOAuthView(
                    context = context, lifecycleOwner = owner,
                    onOAuthResult = { viewModel.event(Event.OnOAuthResult(it)) },
                    viewModel = viewModel.oAuthViewModel,
                ), LinearLayout.LayoutParams(-1, -2))
            }
            else -> {
                val label = if (state.isSuccess) {
                    if (viewModel.isIncomingValidation) R.string.account_server_validation_incoming_success
                    else R.string.account_server_validation_outgoing_success
                } else {
                    if (viewModel.isIncomingValidation) R.string.account_server_validation_incoming_loading_message
                    else R.string.account_server_validation_outgoing_loading_message
                }
                content.addView(NativeIndeterminateProgressView(context).apply { bindOwner(owner) }, LinearLayout.LayoutParams(dp(40), dp(40)))
                content.addView(text(context.getString(label)))
            }
        }
        val itemKey = when {
            state.error != null -> ValidationItemKey.ERROR
            state.isSuccess -> ValidationItemKey.SUCCESS
            state.needsAuthorization -> ValidationItemKey.OAUTH
            else -> ValidationItemKey.LOADING
        }
        checkNotNull(itemHost).replace(itemKey, content)
    }

}
private val Context.validationDark get() = NativeSurfaceMaterial.isDark(this, AppCompatR.attr.isLightTheme)

private class ValidationPage(context: Context) : LinearLayout(context) {
    private val backdrop = NativeWindowBackdrop(NativeReaderPalette.resolve(context, context.validationDark).background, context.validationDark)
    init {
        orientation = VERTICAL
        background = backdrop
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val dark = context.validationDark
        backdrop.bind(NativeReaderPalette.resolve(context, dark).background, dark)
    }
}

private class ValidationToolbar(context: Context, title: String) : FrameLayout(context) {
    private val heading = NativeRichTextView(context).apply {
        text = title
        setTextAppearance(R.style.TextAppearance_Email_TitleLarge)
        isAccessibilityHeading = true
    }
    private val backdrop = NativeWindowBackdrop.foreground(0, context.validationDark)
    init {
        val dp = resources.displayMetrics.density
        minimumHeight = (64 * dp).toInt()
        val inset = (16 * dp).toInt()
        setPaddingRelative(inset, 0, inset, 0)
        addView(heading, LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        background = backdrop
        bind()
    }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    private fun bind() {
        val dark = context.validationDark
        val palette = NativeReaderPalette.resolve(context, dark)
        backdrop.bind(palette.background, dark)
        heading.setTextColor(palette.pageInk().toInt())
    }
}

private class ValidationLabel(context: Context, value: String, style: Int, private val isFailure: Boolean) :
    NativeRichTextView(context) {
    init {
        text = value
        setTextAppearance(style)
        gravity = Gravity.CENTER
        isAccessibilityHeading = style == R.style.TextAppearance_Email_TitleMedium
        if (isFailure) accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        val gap = (8 * resources.displayMetrics.density).toInt()
        setPadding(0, gap, 0, gap)
        bind()
    }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    private fun bind() {
        val palette = NativeSemanticPalette.resolve(context, context.validationDark)
        setTextColor(if (isFailure) palette.error else palette.onSurface)
    }
}

/** Buttons are retired on detach and reconstructed only if this presentation is reattached. */
private class ValidationAction(
    context: Context,
    private val label: String,
    private val emphasized: Boolean,
    private val action: () -> Unit,
) : FrameLayout(context) {
    private var button: MaterialActionButton? = null
    init { bind() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); bind() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    override fun onDetachedFromWindow() {
        button?.close()
        button = null
        removeAllViews()
        super.onDetachedFromWindow()
    }
    private fun bind() {
        val control = button ?: MaterialActionButton(context,
            if (emphasized) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.NEUTRAL_TEXT, action).also {
            button = it
            addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.CENTER))
        }

        control.bind(label, true, context.validationDark)
    }
}
