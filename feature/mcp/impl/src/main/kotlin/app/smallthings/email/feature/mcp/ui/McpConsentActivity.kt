package app.smallthings.email.feature.mcp.ui

import android.app.Activity
import android.os.Bundle
import android.text.BidiFormatter
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import app.smallthings.email.feature.mcp.impl.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.ThemeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

/** Private target of the provider's immutable one-shot consent PendingIntent. */
internal class McpConsentActivity : BaseActivity(ThemeType.DIALOG) {
    private val controller: McpUiController by inject()
    private lateinit var model: McpBrokerConsentViewModel
    private var sheet: McpBrokerConsentSheet? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        // This opaque nonce selects a server-owned pending request; Intent metadata grants nothing.
        val nonce = intent.getStringExtra(EXTRA_BROKER_NONCE)?.takeIf { it.isNotBlank() && it.length <= 512 }
        if (nonce == null) { finish(); return }
        model = ViewModelProvider(this, McpBrokerConsentViewModel.Factory(controller, nonce))[McpBrokerConsentViewModel::class.java]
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
                        } else {
                            val current = sheet ?: McpBrokerConsentSheet(anchor, model).also { sheet = it }
                            current.bind(state)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        // Window retirement on configuration change must not deny the retained request.
        sheet?.close()
        sheet = null
        super.onDestroy()
    }

    companion object {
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
    private val nonce: String,
) : ViewModel() {
    private val mutable = MutableStateFlow(McpBrokerConsentState())
    val state = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            val consent = try {
                withContext(Dispatchers.IO) { controller.brokerConsent(nonce) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (mutable.value.finished || mutable.value.busy) return@launch
            val valid = consent?.takeIf { it.nonce == nonce }
            val expired = valid != null && valid.expiresAtMillis <= System.currentTimeMillis()
            mutable.update { it.copy(consent = valid, loading = false, expired = expired,
                notice = if (valid == null) R.string.mcp_stale else if (expired) R.string.mcp_request_expired else null) }
            if (valid != null && !expired) {
                delay((valid.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
                mutable.update { if (it.finished || it.busy) it else it.copy(expired = true, notice = R.string.mcp_request_expired) }
            }
        }
    }

    fun approve(displayed: McpUiBrokerConsent) {
        val current = mutable.value
        if (current.busy || current.finished || current.expired || current.notice != null ||
            current.consent != displayed || displayed.nonce != nonce) return
        if (displayed.expiresAtMillis <= System.currentTimeMillis()) {
            mutable.update { it.copy(expired = true, notice = R.string.mcp_request_expired) }
            return
        }
        decide(allow = true)
    }

    fun dismiss() {
        if (mutable.value.busy || mutable.value.finished) return
        decide(allow = false)
    }

    private fun decide(allow: Boolean) {
        mutable.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    if (allow) controller.approveBroker(nonce) else controller.denyBroker(nonce)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { McpUiOutcome.UNAVAILABLE }
            mutable.update {
                if (!allow || outcome == McpUiOutcome.APPLIED) {
                    it.copy(busy = false, finished = true, granted = allow && outcome == McpUiOutcome.APPLIED)
                } else it.copy(busy = false, expired = true, notice = when (outcome) {
                    McpUiOutcome.STALE -> R.string.mcp_stale
                    McpUiOutcome.DENIED -> R.string.mcp_denied
                    else -> R.string.mcp_unavailable
                })
            }
        }
    }

    class Factory(private val controller: McpUiController, private val nonce: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass == McpBrokerConsentViewModel::class.java)
            return McpBrokerConsentViewModel(controller, nonce) as T
        }
    }
}

private class McpBrokerConsentSheet(anchor: View, private val model: McpBrokerConsentViewModel) : AutoCloseable {
    private var closed = false
    private var displayed: McpUiBrokerConsent? = null
    private val sheet = McpNativeSheet(anchor, anchor.context.getString(R.string.mcp_review_request)) {
        if (!closed) model.dismiss()
    }
    private val context = sheet.context
    private val packageName = sheet.paragraph(sheet.body)
    private val scope = sheet.paragraph(sheet.body)
    private val status = sheet.paragraph(sheet.body)
    private val cancel = sheet.button(sheet.actions, context.getString(R.string.mcp_cancel)) { model.dismiss() }
    private val connect = sheet.button(sheet.actions, context.getString(R.string.mcp_connect), filled = true) {
        displayed?.let(model::approve)
    }
    init {
        sheet.dialog.setDismissalAdmission { !model.state.value.busy }
        bind(model.state.value)
        sheet.show()
    }
    fun bind(state: McpBrokerConsentState) {
        if (closed) return
        displayed = state.consent
        sheet.rebindAppearance()
        val consent = state.consent
        sheet.dialog.bind(if (consent == null) context.getString(R.string.mcp_review_request)
            else context.getString(R.string.mcp_connect_broker, BidiFormatter.getInstance().unicodeWrap(consent.broker.label))) {
            if (!closed) model.dismiss()
        }
        packageName.visibility = if (consent == null) View.GONE else View.VISIBLE
        scope.visibility = packageName.visibility
        packageName.setText(consent?.broker?.packageName.orEmpty())
        scope.setText(context.getString(R.string.mcp_broker_scope))
        status.visibility = if (state.loading || state.busy || state.notice != null) View.VISIBLE else View.GONE
        status.setText(context.getString(state.notice ?: R.string.mcp_loading))
        cancel.bind(enabled = !state.busy)
        connect.bind(enabled = consent != null && !state.loading && !state.busy && !state.expired && state.notice == null)
        sheet.dialog.refreshDismissalAdmission()
    }
    override fun close() {
        if (closed) return
        closed = true
        sheet.close()
    }
}
