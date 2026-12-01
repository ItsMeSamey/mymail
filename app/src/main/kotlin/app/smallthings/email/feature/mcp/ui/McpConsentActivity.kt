package app.smallthings.email.feature.mcp.ui

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.BidiFormatter
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.ThemeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionAppIdentity
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.createNativeAppAccessPermissionDialog

/** Private target of the provider's immutable one-shot consent PendingIntent. */
internal class McpConsentActivity : BaseActivity(ThemeType.DIALOG) {
    private val controller: McpUiController by inject()
    private lateinit var model: McpBrokerConsentViewModel
    private var dialog: NativePermissionDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val selector = intent.getStringExtra(EXTRA_AVAILABLE_BROKER)
        val nonce = intent.getStringExtra(EXTRA_BROKER_NONCE)
        val handle = selector ?: nonce
        if ((selector != null && nonce != null) || handle.isNullOrBlank() || handle.length > 512) { finish(); return }
        model = ViewModelProvider(this, McpBrokerConsentViewModel.Factory(controller, handle, selector != null))[McpBrokerConsentViewModel::class.java]
        val anchor = FrameLayout(this)
        setContentView(anchor)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { model.dismiss() }
        })
        anchor.post {
            if (isDestroyed || isFinishing) return@post
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    model.state.collect { state ->
                        if (state.finished) {
                            setResult(if (state.granted) Activity.RESULT_OK else Activity.RESULT_CANCELED)
                            finish()
                        } else if (!state.loading) {
                            bindConsent(state)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        // The shared dialog's programmatic dismissal is silent across window recreation.
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }

    private fun bindConsent(state: McpBrokerConsentState) {
        val current = dialog ?: createConsentDialog(state.consent).also {
            dialog = it
            renderConsent(it, state)
            it.showAtEdge(NativeDialogEdge.BOTTOM)
            return
        }
        renderConsent(current, state)
    }

    private fun renderConsent(dialog: NativePermissionDialog, state: McpBrokerConsentState) {
        dialog.setAllowEnabled(state.consent != null && !state.expired && state.notice == null)
        dialog.setBusy(state.busy)
        dialog.setProgress(if (state.busy) getText(R.string.mcp_loading) else null)
        dialog.setError(state.notice?.let(::getText))
    }

    private fun createConsentDialog(consent: McpUiBrokerConsent?): NativePermissionDialog {
        val environment = reverbUiEnvironment()
        val theme = ControlTheme.resolve(this, environment.darkTheme, environment.appearance)
            .withColorScheme(environment.colors)
            .withTypography(environment.textDensity, environment.fontResolver)
        if (consent == null) {
            return NativePermissionDialog(
                this, theme, icon = null, appName = "", summary = getText(R.string.mcp_review_request),
                denyLabel = getText(R.string.mcp_close), allowLabel = getText(R.string.mcp_connect),
                onDeny = model::dismiss, onAllow = {}, onCancel = model::dismiss,
            )
        }
        val broker = consent.broker
        val email = packageManager.getApplicationLabel(applicationInfo).toString()
        val bidi = BidiFormatter.getInstance()
        return createNativeAppAccessPermissionDialog(
            activity = this,
            theme = theme,
            requester = NativePermissionAppIdentity(applicationIcon(broker.packageName), broker.label, broker.packageName),
            recipient = NativePermissionAppIdentity(applicationIcon(packageName), email, packageName),
            summary = getString(R.string.mcp_connect_broker, bidi.unicodeWrap(broker.label), bidi.unicodeWrap(email)),
            denyLabel = getText(R.string.mcp_deny),
            allowLabel = getText(R.string.mcp_connect),
            onDeny = model::deny,
            onAllow = { model.approve(consent) },
            onCancel = model::dismiss,
        )
    }

    private fun applicationIcon(packageName: String): Drawable? =
        try {
            packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }

    companion object {
        const val EXTRA_AVAILABLE_BROKER = "app.smallthings.email.feature.mcp.AVAILABLE_BROKER"
        const val EXTRA_BROKER_NONCE = "app.smallthings.email.feature.mcp.BROKER_NONCE"
    }
}

internal data class McpBrokerConsentState(
    val consent: McpUiBrokerConsent? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val expired: Boolean = false,
    val notice: Int? = null,
    val finished: Boolean = false,
    val granted: Boolean = false,
)

/** Retains only pending local consent state; process recreation resolves the nonce again. */
internal class McpBrokerConsentViewModel(
    private val controller: McpUiController,
    handle: String,
    localReview: Boolean = false,
) : ViewModel() {
    private val mutable = MutableStateFlow(McpBrokerConsentState())
    val state = mutable.asStateFlow()

    private val request = viewModelScope.async(Dispatchers.IO) {
        try {
            Result.success(if (localReview) controller.beginBrokerReview(handle) else controller.brokerConsent(handle)?.takeIf { it.nonce == handle })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure(failure) }
    }

    init {
        viewModelScope.launch {
            val loaded = request.await()
            val valid = loaded.getOrNull()
            if (mutable.value.finished || mutable.value.busy) return@launch
            val expired = valid != null && valid.expiresAtMillis <= System.currentTimeMillis()
            mutable.update { it.copy(consent = valid, loading = false, expired = expired,
                notice = when {
                    loaded.isFailure -> R.string.mcp_unavailable
                    valid == null -> R.string.mcp_stale
                    expired -> R.string.mcp_request_expired
                    else -> null
                }) }
            if (valid != null && !expired) {
                delay((valid.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
                mutable.update { if (it.finished || it.busy) it else it.copy(expired = true, notice = R.string.mcp_request_expired) }
            }
        }
    }

    fun approve(displayed: McpUiBrokerConsent) {
        val current = mutable.value
        if (current.busy || current.finished || current.expired || current.notice != null ||
            current.consent != displayed) return
        if (displayed.expiresAtMillis <= System.currentTimeMillis()) {
            mutable.update { it.copy(expired = true, notice = R.string.mcp_request_expired) }
            return
        }
        decide(allow = true)
    }

    fun deny() {
        if (mutable.value.busy || mutable.value.finished) return
        decide(allow = false)
    }

    fun dismiss() {
        if (mutable.value.busy || mutable.value.finished) return
        decide(allow = false, closing = true)
    }

    private fun decide(allow: Boolean, closing: Boolean = false) {
        mutable.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    val consent = request.await().getOrThrow() ?: return@withContext McpUiOutcome.STALE
                    if (allow) controller.approveBroker(consent.nonce) else controller.denyBroker(consent.nonce)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { McpUiOutcome.UNAVAILABLE }
            mutable.update {
                if (closing || outcome == McpUiOutcome.APPLIED || (!allow && outcome == McpUiOutcome.STALE)) {
                    it.copy(busy = false, finished = true, granted = allow && outcome == McpUiOutcome.APPLIED)
                } else it.copy(busy = false, expired = true, notice = when (outcome) {
                    McpUiOutcome.STALE -> R.string.mcp_stale
                    McpUiOutcome.DENIED -> R.string.mcp_denied
                    else -> R.string.mcp_unavailable
                })
            }
        }
    }

    class Factory(private val controller: McpUiController, private val handle: String, private val localReview: Boolean) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass == McpBrokerConsentViewModel::class.java)
            return McpBrokerConsentViewModel(controller, handle, localReview) as T
        }
    }
}
