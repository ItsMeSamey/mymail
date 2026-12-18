package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Effect
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.ViewModel
import android.widget.ScrollView
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.compat.feature.account.common.ui.AndroidAccountFrameClock
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** Certificate trust changes only after Advanced and explicit acceptance. */
fun ServerCertificateErrorScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onServerCertificateAcceptClick: () -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
): View = CertificateScreen(context, lifecycleOwner, viewModel, onServerCertificateAcceptClick, onBack)

private class CertificateScreen(
    context: Context,
    private val owner: LifecycleOwner,
    private val viewModel: ViewModel,
    private val accepted: () -> Unit,
    private val back: () -> Unit,
) : FrameLayout(context) {
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val backdrop = NativeWindowBackdrop(NativeReaderPalette.resolve(context, dark).background, dark)
    init { background = backdrop }
    private var job: Job? = null
    private var session: SheetSession? = null
    private var savedScrollPosition = 0

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        session = SheetSession(savedScrollPosition).also {
            it.bind(viewModel.state.value)
            it.dialog.show()
        }
        job = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects {
                        when (it) {
                            Effect.NavigateCertificateAccepted -> { retireSheet(); accepted() }
                            Effect.NavigateBack -> { retireSheet(); back() }
                        }
                    }
                }
                if (!isAttachedToWindow) return@repeatOnLifecycle
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.state.collect { session?.bind(it) }
                }
            }
        }
        job?.start()
    }

    override fun onDetachedFromWindow() {
        job?.cancel()
        job = null
        retireSheet()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val previous = session ?: return
        if (previous.configurationChanged()) {
            // The native window's density is immutable; authoritative consent state lives in the ViewModel.
            retireSheet()
            session = SheetSession(savedScrollPosition).also { it.bind(viewModel.state.value); it.dialog.show() }
        } else {
            previous.bind(viewModel.state.value)
        }
    }

    private fun retireSheet() {
        savedScrollPosition = session?.scrollPosition() ?: savedScrollPosition
        session?.close()
        session = null
    }

    private inner class SheetSession(restoredScrollPosition: Int) : AutoCloseable {
        private val configuration = Configuration(resources.configuration)
        private var closed = false
        private var displayed: State? = null
        private val clock = AndroidAccountFrameClock(context)
        private val body = CertificateContent(context, clock)
        private val scroll = ScrollView(context).apply { addView(body) }
        private val returnButton = MaterialActionButton(context, MaterialActionButton.Role.FILLED) {
            if (canActivate()) window.requestDismissal()
        }
        private val advancedButton = MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT) {
            val current = viewModel.state.value
            if (canActivate() && displayed?.certificateError == current.certificateError &&
                current.certificateError != null && !current.isShowServerCertificate) viewModel.event(Event.OnShowAdvancedClicked)
        }
        private val acceptButton = MaterialActionButton(context, MaterialActionButton.Role.STATUS_TEXT) {
            val current = viewModel.state.value
            if (canActivate() && current.canAcceptDisplayedCertificate(displayed)) {
                viewModel.event(Event.OnCertificateAcceptedClicked)
            }
        }
        private val actions = CertificateActionsMotion(context, clock, returnButton, advancedButton, acceptButton)
        private val activity = requireNotNull(context.findActivity())
        private val window: PortableDialogWindow = PortableDialogWindow(context, activity.window,
            context.getString(R.string.account_server_certificate_warning_title), "", "", null,
            AppCompatR.attr.isLightTheme, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots.withScrollingBody(scroll, scroll, actions),
        ) { if (!closed) viewModel.event(Event.OnBackClicked) }
        val dialog get() = window.dialog
        private val observer = LifecycleEventObserver { _, _ ->
            window.setOwnerResumed(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }

        init {
            advancedButton.tag = ServerCertificateTestTags.TEST_TAG_BTN_ADVANCED
            acceptButton.tag = ServerCertificateTestTags.TEST_TAG_BTN_ACCEPT_RISK_AND_CONTINUE
            owner.lifecycle.addObserver(observer)
            window.setOwnerResumed(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            if (restoredScrollPosition > 0) scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    scroll.removeOnLayoutChangeListener(this)
                    scroll.scrollTo(0, restoredScrollPosition)
                }
            })
        }

        private fun canActivate() = !closed && window.acceptsContentAction()
        fun scrollPosition() = scroll.scrollY
        fun configurationChanged() = configuration.densityDpi != resources.configuration.densityDpi ||
            configuration.fontScale != resources.configuration.fontScale

        fun bind(state: State) {
            if (closed) return
            if (displayed?.certificateError != state.certificateError || displayed?.isShowServerCertificate != state.isShowServerCertificate) {
                advancedButton.cancelPendingInputEvents()
                acceptButton.cancelPendingInputEvents()
            }
            displayed = state
            backdrop.bind(NativeReaderPalette.resolve(context, dark).background, dark)
            window.rebindEnvironment()
            body.bind(state)
            returnButton.bind(context.getString(R.string.account_server_certificate_button_back), true, dark)
            advancedButton.bind(context.getString(R.string.account_server_certificate_button_advanced),
                !state.isShowServerCertificate && state.certificateError != null, dark)
            acceptButton.bindStatus(context.getString(R.string.account_server_certificate_button_continue), dark,
                NativeSemanticPalette.resolve(context, dark).error)
            acceptButton.isEnabled = state.isShowServerCertificate && state.certificateError != null && !state.isSavingCertificate
            actions.bind(state.isShowServerCertificate)
        }

        override fun close() {
            closed = true
            owner.lifecycle.removeObserver(observer)
            dialog.dismiss()
            window.close()
            actions.close()
            body.close()
            returnButton.close()
            advancedButton.close()
            acceptButton.close()
        }
    }
}


internal fun State.canAcceptDisplayedCertificate(displayed: State?): Boolean =
    certificateError != null && certificateError == displayed?.certificateError &&
        displayed.isShowServerCertificate && isShowServerCertificate && !isSavingCertificate
