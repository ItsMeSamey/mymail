package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.setup.domain.toServerSettings
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.validation.input.BooleanInputField
import app.smallthings.email.core.validation.input.StringInputField
import kotlin.math.roundToInt
import org.smallthingz.ui.MaterialActionButton

internal fun AccountAutoDiscoveryContract.State.toAccountState(): AccountState {
    return AccountState(
        emailAddress = emailAddress.value,
        incomingServerSettings = autoDiscoverySettings?.incomingServerSettings?.toServerSettings(password.value),
        outgoingServerSettings = autoDiscoverySettings?.outgoingServerSettings?.toServerSettings(password.value),
        authorizationState = authorizationState,
        displayOptions = null,
        syncOptions = null,
    )
}

interface AccountAutoDiscoveryContract {

    enum class ConfigStep {
        EMAIL_ADDRESS,
        OAUTH,
        PASSWORD,
        MANUAL_SETUP,
    }

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect> {
        val oAuthViewModel: AccountOAuthContract.ViewModel

        fun initState(state: State)
    }

    data class State(
        val configStep: ConfigStep = ConfigStep.EMAIL_ADDRESS,
        val emailAddress: StringInputField = StringInputField(),
        val password: StringInputField = StringInputField(),
        val autoDiscoverySettings: AutoDiscoveryResult.Settings? = null,
        val configurationApproved: BooleanInputField = BooleanInputField(),
        val authorizationState: AuthorizationState? = null,

        val isSuccess: Boolean = false,
        val error: Error? = null,
        val isLoading: Boolean = false,

        val isNextButtonVisible: Boolean = true,
    )

    sealed interface Event {
        data class EmailAddressChanged(val emailAddress: String) : Event
        data class PasswordChanged(val password: String) : Event
        data class ResultApprovalChanged(val confirmed: Boolean) : Event
        data class OnOAuthResult(val result: OAuthResult) : Event

        data object OnNextClicked : Event
        data object OnBackClicked : Event
        data object OnRetryClicked : Event
        data object OnEditConfigurationClicked : Event
    }

    sealed class Effect {
        abstract val configurationGeneration: Long
        data class NavigateNext(
            val result: AutoDiscoveryUiResult,
            override val configurationGeneration: Long = 0,
        ) : Effect()

        data class NavigateBack(override val configurationGeneration: Long = 0) : Effect()
    }

    sealed interface Error {
        data object NetworkError : Error
        data object UnknownError : Error
    }

    data class AutoDiscoveryUiResult(
        val isAutomaticConfig: Boolean,
        val incomingProtocolType: IncomingProtocolType?,
    )
}

/** Clips the retained detail row while its disclosure animates. */
internal class NativeDiscoveryReveal(
    context: Context,
    private val owner: LifecycleOwner,
    initiallyVisible: Boolean,
    private val retainedView: View,
    bottomInsetPx: Int = 0,
) : FrameLayout(context), AutoCloseable {
    private var requestedVisible = initiallyVisible
    private var attached = false
    private var closed = false
    private var admitted = false
    private var progress = if (initiallyVisible) 1f else 0f
    private var animator: android.animation.ValueAnimator? = null
    private val retained = FrameLayout(context).apply {
        setPadding(0, 0, 0, bottomInsetPx)
        addView(retainedView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        alpha = progress
    }

    private fun settle() {
        animator?.cancel()
        animator = null
        present(if (requestedVisible) 1f else 0f)
    }

    private fun present(fraction: Float) {
        progress = fraction
        retained.alpha = fraction
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, (measuredHeight * progress).roundToInt())
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) close() else bindAdmission()
    }

    val acceptsNativeInput: Boolean
        get() = !closed && requestedVisible && attached && isShown &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    init {
        clipChildren = true
        clipToPadding = true
        addView(retained, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindAdmission()
        owner.lifecycle.addObserver(lifecycleObserver)
    }

    fun visible(value: Boolean) {
        if (closed || requestedVisible == value) return
        requestedVisible = value
        // Revoke authority before the outgoing pixels begin their exit.
        bindAdmission()
        animator?.cancel()
        if (attached && isLaidOut && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            android.animation.ValueAnimator.areAnimatorsEnabled()
        ) {
            val target = if (value) 1f else 0f
            animator = android.animation.ValueAnimator.ofFloat(progress, target).apply {
                duration = (220 * kotlin.math.abs(target - progress)).roundToInt().toLong()
                addUpdateListener { present(it.animatedValue as Float) }
                start()
            }
        } else settle()
    }

    private fun bindAdmission() {
        val next = acceptsNativeInput
        if (admitted && !next) {
            retained.cancelPendingInputEvents()
            cancelNativeInput(retainedView)
            retained.clearFocus()
        }
        admitted = next
        importantForAccessibility = if (next) IMPORTANT_FOR_ACCESSIBILITY_NO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        retained.importantForAccessibility = importantForAccessibility
        retained.descendantFocusability = if (next) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        if (closed || !attached || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) settle()
    }

    private fun cancelNativeInput(view: View) {
        (view as? MaterialActionButton)?.cancelInput()
        if (view is ViewGroup) for (index in 0 until view.childCount) cancelNativeInput(view.getChildAt(index))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsNativeInput && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        acceptsNativeInput && super.dispatchKeyEvent(event)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        bindAdmission()
    }

    override fun onDetachedFromWindow() {
        attached = false
        bindAdmission()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        bindAdmission()
        owner.lifecycle.removeObserver(lifecycleObserver)
        closeControls(retainedView)
    }

    private fun closeControls(view: View) {
        if (view is ViewGroup) for (index in 0 until view.childCount) closeControls(view.getChildAt(index))
        (view as? AutoCloseable)?.close()
    }
}
