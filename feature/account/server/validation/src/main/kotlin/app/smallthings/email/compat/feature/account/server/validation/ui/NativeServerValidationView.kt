package app.smallthings.email.compat.feature.account.server.validation.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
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
import app.smallthings.email.compat.feature.account.server.validation.R
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import org.koin.core.context.GlobalContext.get
import org.koin.core.parameter.parametersOf
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import app.smallthings.email.compat.feature.account.common.R as CommonR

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
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = viewModel.event(Event.OnBackClicked)
    }
    init {
        context.dispatcherOwner()?.onBackPressedDispatcher?.addCallback(owner, backCallback)
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        backCallback.isEnabled = true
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
        backCallback.isEnabled = false
        job?.cancel()
        job = null
        if (certificateStore != null) {
            retireCertificatePrompt()
            displayed = null
        }
        super.onDetachedFromWindow()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun text(value: String, role: NativeTypographyRole = NativeTypographyRole.BODY_MEDIUM,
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
                    R.string.account_server_validation_incoming_loading_error else R.string.account_server_validation_outgoing_loading_error), NativeTypographyRole.TITLE_MEDIUM))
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
                content.addView(ValidationProgress(context), LinearLayout.LayoutParams(dp(40), dp(40)))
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
private fun Context.dispatcherOwner(): OnBackPressedDispatcherOwner? = when (this) {
    is OnBackPressedDispatcherOwner -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.dispatcherOwner()
    else -> null
}
/** Presentation owners keep the validation state/effect lifetime above unchanged. */
private class ValidationPage(context: Context) : LinearLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private val backdrop = ui.appearance.backdrops.attachPage(this, ui.colors)
    init { orientation = VERTICAL }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); bind() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    private fun bind() {
        ui = context.reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
    }
}

private class ValidationToolbar(context: Context, title: String) : FrameLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private val heading = ParagraphView(context, ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole],
        ui.textDensity, ui.fontResolver, ui.appearance.toolbars.contentColor(ui.colors)).apply {
        setText(title)
        isAccessibilityHeading = true
    }
    private val bar = ReverbStartTopBarLayout(context, ui.textDensity.density,
        Space(context), heading, Space(context), ui.appearance.toolbars)
    private val backdrop = NativeToolbarBackground(bar, ui.appearance.toolbars,
        ui.appearance.toolbars.backgroundColor(ui.colors))
    init { addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); bind() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    private fun bind() {
        ui = context.reverbUiEnvironment()
        bar.bindStartStyle(ui.textDensity.density, ui.appearance.toolbars)
        backdrop.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
        heading.setTypography(ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole],
            ui.textDensity, ui.fontResolver)
        heading.animateTextColor(ui.appearance.toolbars.contentColor(ui.colors))
    }
}

private fun validationTextStyle(context: Context, role: NativeTypographyRole): NativeTextStyle {
    val style = context.reverbUiEnvironment().appearance.typography[role]
    return NativeTextStyle(sizeSp = style.fontSize.value, lineHeightSp = style.lineHeight.value,
        weight = style.fontWeight?.weight ?: 400, letterSpacingSp = style.letterSpacing.value.takeIf { it.isFinite() },
        lineHeightStyle = style.lineHeightStyle)
}

private class ValidationLabel(
    context: Context,
    value: String,
    private val role: NativeTypographyRole,
    private val isFailure: Boolean,
) : NativeText(context, context.reverbUiEnvironment().colors.pageControls, validationTextStyle(context, role)) {
    init {
        text = value
        gravity = Gravity.CENTER
        isAccessibilityHeading = role == NativeTypographyRole.TITLE_MEDIUM
        if (isFailure) accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        bind()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); bind() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); bind() }
    private fun bind() {
        val ui = context.reverbUiEnvironment()
        applyStyle(validationTextStyle(context, role))
        applyPalette(if (isFailure) ui.colors.pageControls.copy(content = ui.colors.error) else ui.colors.pageControls)
        val gap = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).toInt()
        setPadding(0, gap, 0, gap)
    }
}

/** Buttons are retired on detach and reconstructed only if this presentation is reattached. */
private class ValidationAction(
    context: Context,
    private val label: String,
    private val emphasized: Boolean,
    private val action: () -> Unit,
) : FrameLayout(context) {
    private var button: NativeMaterialButtonView? = null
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
        val ui = context.reverbUiEnvironment()
        val control = button ?: NativeMaterialButtonView(context,
            if (emphasized) ui.appearance.buttons.filled else ui.appearance.buttons.neutralText,
            ui.textDensity, ui.fontResolver, onClick = action).also {
            button = it
            addView(NativeButtonTouchTarget(it), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.CENTER))
        }
        control.bindTypography(ui.textDensity, ui.fontResolver)
        control.bind(label, true, ui.colors.buttonPalette)
    }
}

private class ValidationProgress(context: Context) : FrameLayout(context) {
    private var scope: CoroutineScope? = null
    private var progress: NativeCircularProgress? = null
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val presentation = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = presentation
        progress = NativeCircularProgress(context, context.reverbUiEnvironment().colors.primary,
            AndroidUiFrameClock(Choreographer.getInstance()), presentation,
            { readCachedAnimatorDurationScale(context) }).also {
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        progress?.setColor(context.reverbUiEnvironment().colors.primary)
    }
    override fun onDetachedFromWindow() {
        progress?.setPresentationActive(false)
        scope?.cancel()
        scope = null
        progress = null
        removeAllViews()
        super.onDetachedFromWindow()
    }
}
