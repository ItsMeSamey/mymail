package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.PorterDuff
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.server.certificate.R
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Effect
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.ViewModel
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonInputPolicy
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.input.phase.NativeClickPhaseNode
import smallthingz.ui.scroll.NativeVerticalViewport
import smallthingz.ui.text.view.NativeSourceAccessibilityNode
import smallthingz.ui.text.view.NativeTextSemanticsClip
import smallthingz.ui.geometry.Rect
import smallthingz.ui.geometry.Size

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
        private var ui = context.reverbUiEnvironment()
        private val densityDpi = resources.configuration.densityDpi
        private val fontScale = resources.configuration.fontScale
        private var closed = false
        private val leases = mutableListOf<AutoCloseable>()
        private val dismiss = { if (!closed) viewModel.event(Event.OnBackClicked) }
        private val icon = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val dialog = NativeActionSheet(this@CertificateScreen,
            ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
            context.getString(R.string.account_server_certificate_warning_title), dismiss,
            NativeActionSheetIcon(icon, { _, _ -> AutoCloseable {} },
                { color -> icon.setColorFilter(color, PorterDuff.Mode.SRC_IN) }))
        private val window = dialog.contentContext
        private val inheritedClip = window.accessibility.extraClip
        private val body = CertificateContent(context, window)
        private val returnButton = button(ui.appearance.buttons.filled) {
            if (!closed) viewModel.event(Event.OnBackClicked)
        }
        private val advancedButton = button(ui.appearance.buttons.neutralText) {
            if (!closed && !viewModel.state.value.isShowServerCertificate && viewModel.state.value.certificateError != null) {
                viewModel.event(Event.OnShowAdvancedClicked)
            }
        }
        private val acceptButton = button(ui.appearance.buttons.destructive) {
            // Guard admission against a queued click if authoritative state has changed.
            if (!closed && viewModel.state.value.isShowServerCertificate && viewModel.state.value.certificateError != null) {
                viewModel.event(Event.OnCertificateAcceptedClicked)
            }
        }
        private val returnTarget = NativeButtonTouchTarget(returnButton)
        private val advancedTarget = NativeButtonTouchTarget(advancedButton)
        private val acceptTarget = NativeButtonTouchTarget(acceptButton)
        private val actions = CertificateActionsMotion(context, window.runtime.scope, returnTarget, advancedTarget, acceptTarget)

        init {
            window.accessibility.extraClip = { view ->
                if (view is CertificateMotionLayout) NativeTextSemanticsClip.Rectangle(
                    Rect(0f, 0f, view.width.toFloat(), view.height.toFloat())) else inheritedClip(view)
            }
            advancedButton.tag = ServerCertificateTestTags.TEST_TAG_BTN_ADVANCED
            acceptButton.tag = ServerCertificateTestTags.TEST_TAG_BTN_ACCEPT_RISK_AND_CONTINUE
            val buttons = listOf(returnButton, advancedButton, acceptButton)
            val buttonHits = buttons.map { button ->
                button to window.hit(button, listOf(NativeClickPhaseNode(button, button.nativeClickEndpoint, window.interestedParent)),
                    clip = { actionIsCurrent(button) })
            }
            val hits = listOf(window.hit(actions, emptyList(), children = { buttonHits.filter { actionIsCurrent(it.first) }.map { it.second } },
                minimumTouchTarget = Size.Zero,
                clip = { it.x >= 0f && it.x < actions.width && it.y >= 0f && it.y < actions.height }))
            buttons.forEach { button ->
                leases += button.mergedRowAccessibility.bindSourceGeometry(window.accessibility.geometry,
                    { view -> if (actionIsCurrent(button)) window.accessibility.sourceNode(view,
                        if (view === button) button.minimumTouchTargetDp * ui.textDensity.density else 0f)
                        else NativeSourceAccessibilityNode.absent() }) {
                    actionIsCurrent(button) && window.accessibility.sourceNode(button).present
                }
                button.mergedRowAccessibility.sourceOrderedChildren().filterIsInstance<smallthingz.ui.text.view.ParagraphView>().forEach { label ->
                    leases += label.bindPlainTextAccessibility(window.accessibility.cursor, window.accessibility.geometry,
                        sourceNode = { if (actionIsCurrent(button)) window.accessibility.sourceNode(label)
                            else NativeSourceAccessibilityNode.absent() }) {
                        actionIsCurrent(button) && window.accessibility.sourceNode(label).present
                    }
                }
            }
            dialog.setContent(body, actions, hits, scrollable = true)
            // Restore the source integer before first measurement; native layout clamps the new range.
            viewport()?.state?.scrollBy(restoredScrollPosition.coerceAtLeast(0).toFloat())
        }

        private fun actionIsCurrent(button: NativeMaterialButtonView): Boolean =
            button === returnButton || if (actions.accepting) button === acceptButton else button === advancedButton

        private fun viewport(): NativeVerticalViewport? {
            var ancestor: View? = body
            while (ancestor != null) {
                if (ancestor is NativeVerticalViewport) return ancestor
                ancestor = ancestor.parent as? View
            }
            return null
        }

        fun scrollPosition(): Int = viewport()?.saveScrollPosition() ?: 0

        fun configurationChanged() = densityDpi != resources.configuration.densityDpi ||
            fontScale != resources.configuration.fontScale

        fun bind(state: State) {
            if (closed) return
            ui = context.reverbUiEnvironment()
            this@CertificateScreen.setBackgroundColor(ui.colors.background)
            dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
            dialog.bind(context.getString(R.string.account_server_certificate_warning_title), dismiss)
            body.bind(state)
            for (button in listOf(returnButton, advancedButton, acceptButton)) {
                button.bindTypography(ui.textDensity, ui.fontResolver)
            }
            returnButton.bind(context.getString(R.string.account_server_certificate_button_back), true, ui.colors.buttonPalette)
            advancedButton.bind(context.getString(R.string.account_server_certificate_button_advanced),
                state.certificateError != null, ui.colors.buttonPalette)
            acceptButton.bind(context.getString(R.string.account_server_certificate_button_continue),
                state.certificateError != null, ui.colors.buttonPalette)
            if (actions.bind(state.isShowServerCertificate)) {
                advancedButton.cancelInput()
                acceptButton.cancelInput()
            }
        }

        private fun button(recipe: NativeButtonRecipe, action: () -> Unit) = NativeMaterialButtonView(
            context, recipe, ui.textDensity, ui.fontResolver,
            NativeButtonInputPolicy(inputRoot = { window.inputRoot }, delayPressForParent = true),
            onClick = action)

        override fun close() {
            if (closed) return
            closed = true
            actions.close()
            dialog.dismiss()
            body.close()
            window.accessibility.extraClip = inheritedClip
            leases.forEach { it.close() }
            leases.clear()
            returnButton.close()
            advancedButton.close()
            acceptButton.close()
        }
    }
}
