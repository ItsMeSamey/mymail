package app.smallthings.email.compat.feature.account.server.validation.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion.Scalar
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract.UseCase
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.legacy.mail.ServerSettings
import java.io.IOException
import java.security.cert.X509Certificate

internal fun AccountState.toServerValidationState(isIncomingValidation: Boolean): ServerValidationContract.State {
    return ServerValidationContract.State(
        emailAddress = emailAddress,
        serverSettings = if (isIncomingValidation) incomingServerSettings else outgoingServerSettings,
        isLoading = false,
        isSuccess = false,
        error = null,
    )
}

class IncomingServerValidationViewModel(
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
    validateServerSettings: UseCase.ValidateServerSettings,
    authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
    certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    oAuthViewModel: AccountOAuthContract.ViewModel,
    initialState: ServerValidationContract.State? = null,
    checkedIncomingEdit: AccountState? = null,
) : BaseServerValidationViewModel(
    accountStateRepository = accountStateRepository,
    accountStateLoader = accountStateLoader,
    validateServerSettings = validateServerSettings,
    authorizationStateRepository = authorizationStateRepository,
    certificateErrorRepository = certificateErrorRepository,
    oAuthViewModel = oAuthViewModel,
    initialState = initialState,
    isIncomingValidation = true,
    checkedIncomingEdit = checkedIncomingEdit,
),
    ServerValidationContract.IncomingViewModel

class OutgoingServerValidationViewModel(
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
    validateServerSettings: UseCase.ValidateServerSettings,
    authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
    certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    oAuthViewModel: AccountOAuthContract.ViewModel,
    initialState: ServerValidationContract.State? = null,
) : BaseServerValidationViewModel(
    accountStateRepository = accountStateRepository,
    accountStateLoader = accountStateLoader,
    validateServerSettings = validateServerSettings,
    authorizationStateRepository = authorizationStateRepository,
    certificateErrorRepository = certificateErrorRepository,
    oAuthViewModel = oAuthViewModel,
    initialState = initialState,
    isIncomingValidation = false,
),
    ServerValidationContract.OutgoingViewModel

interface ServerValidationContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect> {
        val isIncomingValidation: Boolean
        val oAuthViewModel: AccountOAuthContract.ViewModel
    }

    interface OutgoingViewModel : ViewModel
    interface IncomingViewModel : ViewModel

    data class State(
        val emailAddress: String? = null,
        val serverSettings: ServerSettings? = null,
        val needsAuthorization: Boolean = false,
        val isSuccess: Boolean = false,
        val error: Error? = null,
        val isLoading: Boolean = false,
    )

    sealed interface Event {
        object LoadAccountStateAndValidate : Event

        data class OnOAuthResult(val result: OAuthResult) : Event

        object ValidateServerSettings : Event
        object OnNextClicked : Event
        object OnBackClicked : Event
        object OnRetryClicked : Event
        object OnCertificateAccepted : Event
    }

    sealed interface Effect {
        class NavigateNext internal constructor() : Effect
        object NavigateBack : Effect
    }

    sealed interface Error {
        data class NetworkError(val exception: IOException) : Error
        data class CertificateError(val certificateChain: List<X509Certificate>) : Error
        data object ClientCertificateRetrievalFailure : Error
        data object ClientCertificateExpired : Error
        data object Pop3OutgoingOAuthUnsupported : Error
        data class AuthenticationError(val serverMessage: String?) : Error
        data class ServerError(val serverMessage: String?) : Error
        data class MissingServerCapabilityError(val capabilityName: String) : Error
        data class UnknownError(val message: String) : Error
    }
}

/** The upstream LazyColumn has one of these stable keys, never a reordered account list. */
internal enum class ValidationItemKey { ERROR, SUCCESS, OAUTH, LOADING }

/**
 * Restores ListItem.animateItem's default appearance/disappearance springs.
 * A removed item is only a transient drawing: its View detaches before its replacement mounts.
 * This is essential for OAuth registry/effect ownership; snapshots never leave memory.
 */
internal class ValidationItemTransition(
    context: Context,
    private val owner: LifecycleOwner,
) : FrameLayout(context), AutoCloseable {
    private var playTime = 0L
    private var lastFrame: Long? = null
    private var scheduled = false
    private val durationScale get() = Settings.Global.getFloat(context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceAtLeast(0f)
    private var current: View? = null
    private var currentKey: ValidationItemKey? = null
    private var incoming = Scalar(1f)
    private val outgoing = linkedMapOf<ValidationItemKey, Ghost>()
    private var closed = false
    private val tick = Choreographer.FrameCallback { stamp ->
        scheduled = false
        val scale = durationScale
        lastFrame?.let { if (scale > 0f) playTime += ((stamp - it).coerceAtLeast(0L) / scale).toLong() }
        lastFrame = stamp
        frame(playTime, scale)
        requestFrame()
    }
    private fun requestFrame() {
        if (scheduled || closed || !isAttachedToWindow ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!incoming.running && outgoing.values.none { it.fade.running }) {
            lastFrame = null
            return
        }
        scheduled = true
        Choreographer.getInstance().postFrameCallback(tick)
    }
    private val lifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = requestFrame()
        override fun onStop(owner: LifecycleOwner) {
            settle()
        }
        override fun onDestroy(owner: LifecycleOwner) = close()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        owner.lifecycle.addObserver(lifecycle)
    }

    fun replace(key: ValidationItemKey, view: View) {
        check(!closed)
        val old = current
        val oldKey = currentKey
        val changedKey = oldKey != null && oldKey != key
        val animate = changedKey && isAttachedToWindow &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            durationScale > 0f
        // Capture before detach, but never retain an outgoing live control or callback tree.
        val capture = if (animate && old != null) capture(old) else null
        old?.cancelPendingInputEvents()
        old?.clearFocus()
        if (old != null) removeView(old)
        current = null

        if (animate && capture != null && oldKey != null) {
            outgoing.remove(oldKey)?.dispose()
            incoming.target(0f, playTime)
            outgoing[oldKey] = Ghost(capture.first, capture.second, incoming).also { ghost ->
                addView(ghost.view, LayoutParams(capture.second.width(), capture.second.height(),
                    Gravity.TOP or Gravity.LEFT).apply {
                    leftMargin = capture.second.left
                    topMargin = capture.second.top
                })
            }
            val returning = outgoing.remove(key)
            incoming = returning?.fade ?: Scalar(0f)
            returning?.dispose()
            incoming.target(1f, playTime)
        } else if (changedKey || old == null) {
            clearGhosts()
            incoming = Scalar(1f)
        }

        currentKey = key
        current = view
        addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.alpha = incoming.value.coerceIn(0f, 1f)
        requestFrame()
    }

    private fun capture(view: View): Pair<Bitmap, Rect>? {
        if (!view.isLaidOut || view.width <= 0 || view.height <= 0) return null
        val visible = Rect()
        if (!view.getLocalVisibleRect(visible)) return null
        val bounds = Rect()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == VISIBLE) bounds.union(child.left, child.top, child.right, child.bottom)
            }
        } else bounds.set(0, 0, view.width, view.height)
        if (!bounds.intersect(0, 0, view.width, view.height) ||
            !bounds.intersect(visible) || bounds.isEmpty) return null
        val bitmap = try {
            Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            // A cosmetic transition must not prevent a validation result from being shown.
            return null
        }
        return try {
            view.draw(Canvas(bitmap).apply { translate(-bounds.left.toFloat(), -bounds.top.toFloat()) })
            bitmap to bounds
        } catch (_: OutOfMemoryError) {
            bitmap.recycle()
            null
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            null
        }
    }

    private fun frame(time: Long, scale: Float) {
        if (closed) return
        incoming.frame(time, scale == 0f)
        current?.alpha = incoming.value.coerceIn(0f, 1f)
        outgoing.entries.toList().forEach { (key, ghost) ->
            ghost.fade.frame(time, scale == 0f)
            ghost.view.alpha = ghost.fade.value.coerceIn(0f, 1f)
            if (!ghost.fade.running) {
                outgoing.remove(key)
                ghost.dispose()
            }
        }
    }

    private inner class Ghost(bitmap: Bitmap, val bounds: Rect,
        val fade: Scalar) {
        private var image: Bitmap? = bitmap
        val view = ImageView(context).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            alpha = fade.value.coerceIn(0f, 1f)
            isEnabled = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        fun dispose() {
            removeView(view)
            view.setImageDrawable(null)
            image?.recycle()
            image = null
        }
    }

    private fun clearGhosts() {
        outgoing.values.forEach { it.dispose() }
        outgoing.clear()
    }

    private fun settle() {
        if (scheduled) Choreographer.getInstance().removeFrameCallback(tick)
        scheduled = false
        lastFrame = null
        clearGhosts()
        incoming.snap(1f)
        current?.alpha = 1f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestFrame()
    }

    override fun onDetachedFromWindow() {
        settle()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        settle()
        super.onConfigurationChanged(newConfig)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 && oldh != 0 && (w != oldw || h != oldh)) settle()
    }

    override fun close() {
        if (closed) return
        closed = true
        owner.lifecycle.removeObserver(lifecycle)
        settle()
        removeAllViews()
        current = null
    }
}
