package app.smallthings.email.feature.mcp.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.smallthings.email.feature.mcp.impl.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class McpUiForm(
    val id: String,
    val revision: Long,
    val request: Boolean,
    val broker: McpUiBroker,
    val name: String,
    val policy: McpUiPolicy,
    val revoked: Boolean = false,
)

internal data class McpUiViewState(
    val form: McpUiForm? = null,
    val review: McpUiOperationReview? = null,
    val recovery: McpUiRecoveryRequest? = null,
    val reviewLoadingId: String? = null,
    val bodyLoading: Boolean = false,
    val loading: Boolean = true,
    val busy: Set<String> = emptySet(),
    val notice: Int? = null,
)

internal class McpUiViewModel(
    val controller: McpUiController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutable = MutableStateFlow(McpUiViewState())
    val state = mutable.asStateFlow()
    val snapshots = controller.snapshots
    private var reviewGeneration = 0L
    private var refreshJob: Job? = null

    init { refresh() }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        if (!snapshots.value.available) mutable.update { it.copy(loading = true, notice = null) }
        refreshJob = viewModelScope.launch {
            try {
                withContext(ioDispatcher) { controller.refresh() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.update { it.copy(notice = R.string.mcp_unavailable) }
            } finally {
                mutable.update { it.copy(loading = false) }
            }
        }
    }

    fun openConnection(value: McpUiConnection) {
        closeReview()
        closeRecovery()
        mutable.update {
            it.copy(form = McpUiForm(value.id, value.revision, false, value.broker, value.name, value.policy, value.revoked), notice = null)
        }
    }

    fun openConnectionRequest(value: McpUiConnectionRequest) {
        closeReview()
        closeRecovery()
        val defaults = McpUiCapability.entries.associateWith {
            when (it) {
                McpUiCapability.READ, McpUiCapability.DRAFT_WRITE, McpUiCapability.MESSAGE_MODIFY -> McpUiDecision.ALLOW
                McpUiCapability.TRASH, McpUiCapability.SEND -> McpUiDecision.ASK
                McpUiCapability.PERMANENT_DELETE -> McpUiDecision.DENY
            }
        }
        mutable.update {
            it.copy(form = McpUiForm(value.id, value.revision, true, value.broker, value.suggestedName,
                McpUiPolicy(emptySet(), defaults)), notice = null)
        }
    }

    fun editName(value: String) = editForm { it.copy(name = value) }
    fun editAccount(id: String, selected: Boolean) = editForm {
        it.copy(policy = it.policy.copy(accountIds = if (selected) it.policy.accountIds + id else it.policy.accountIds - id))
    }
    fun editPermission(capability: McpUiCapability, decision: McpUiDecision) = editForm {
        it.copy(policy = it.policy.copy(permissions = it.policy.permissions + (capability to decision)))
    }
    private fun editForm(edit: (McpUiForm) -> McpUiForm) {
        mutable.update { value ->
            val form = value.form ?: return@update value
            if (form.id in value.busy || form.revoked) value else value.copy(form = edit(form), notice = null)
        }
    }

    fun home() {
        if (mutable.value.form?.id in mutable.value.busy) return
        closeReview()
        mutable.update { it.copy(form = null, notice = null) }
    }

    fun reloadForm() {
        val form = mutable.value.form ?: return
        val snapshot = snapshots.value
        if (!snapshot.available || form.id in mutable.value.busy) return
        if (form.request) {
            snapshot.connectionRequests.find { it.id == form.id && it.expiresAtMillis > System.currentTimeMillis() }
                ?.let(::openConnectionRequest) ?: home()
        } else {
            snapshot.connections.find { it.id == form.id }?.let(::openConnection) ?: home()
        }
    }

    fun saveForm(id: String, revision: Long, request: Boolean) {
        val form = mutable.value.form?.takeIf { it.id == id && it.revision == revision && it.request == request } ?: return
        if (form.revoked) return
        if (form.name.isBlank()) { mutable.update { it.copy(notice = R.string.mcp_enter_name) }; return }
        if (form.policy.accountIds.isEmpty()) { mutable.update { it.copy(notice = R.string.mcp_select_account) }; return }
        perform(form.id, closeForm = true) {
            if (form.request) controller.approveConnection(form.id, form.revision, form.name.trim(), form.policy)
            else controller.saveConnection(form.id, form.revision, form.name.trim(), form.policy)
        }
    }

    fun revokeForm(id: String, revision: Long, request: Boolean) {
        val form = mutable.value.form?.takeIf { it.id == id && it.revision == revision && it.request == request } ?: return
        if (form.revoked) return
        perform(form.id, closeForm = true) {
            if (form.request) controller.denyConnection(form.id, form.revision)
            else controller.revokeConnection(form.id, form.revision)
        }
    }

    fun forgetForm(id: String, revision: Long) {
        val form = mutable.value.form?.takeIf {
            it.id == id && it.revision == revision && !it.request && it.revoked
        } ?: return
        perform(form.id, closeForm = true) { controller.forgetConnection(form.id, form.revision) }
    }

    fun openRecovery(request: McpUiRecoveryRequest) {
        val current = mutable.value
        if (current.review?.request?.id in current.busy || current.recovery?.id in current.busy) return
        ++reviewGeneration
        mutable.update { it.copy(recovery = request, review = null, reviewLoadingId = null,
            bodyLoading = false, notice = null) }
    }

    fun allowNewAttempt(id: String, revision: Long, fingerprint: String) {
        val request = mutable.value.recovery?.takeIf {
            it.id == id && it.revision == revision && it.fingerprint == fingerprint
        } ?: return
        perform(request.id, closeRecovery = true) {
            controller.allowNewAttempt(request.id, request.revision, request.fingerprint)
        }
    }

    fun closeRecovery() {
        if (mutable.value.recovery?.id in mutable.value.busy) return
        mutable.update { it.copy(recovery = null) }
    }

    fun setEnabled(enabled: Boolean, revision: Long) {
        perform(GLOBAL) { controller.setEnabled(enabled, revision) }
    }
    fun revokeBroker(broker: McpUiBrokerGrant) {
        perform(broker.id) { controller.revokeBroker(broker.id, broker.revision) }
    }

    fun review(request: McpUiOperationRequest) {
        if (mutable.value.recovery?.id in mutable.value.busy) return
        closeRecovery()
        val generation = ++reviewGeneration
        mutable.update { it.copy(review = null, reviewLoadingId = request.id, bodyLoading = false, notice = null) }
        viewModelScope.launch {
            val result = try {
                withContext(ioDispatcher) { controller.operationReview(request.id, request.revision) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (reviewGeneration != generation) return@launch
            mutable.update { it.copy(review = result, reviewLoadingId = null, notice = if (result == null) R.string.mcp_stale else null) }
        }
    }

    fun pageBody(cursor: String) {
        val review = mutable.value.review ?: return
        if (mutable.value.bodyLoading || review.request.id in mutable.value.busy) return
        val generation = reviewGeneration
        mutable.update { it.copy(bodyLoading = true) }
        viewModelScope.launch {
            val page = try {
                withContext(ioDispatcher) {
                    controller.operationBodyPage(review.request.id, review.request.revision, review.fingerprint, cursor)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (generation != reviewGeneration) return@launch
            mutable.update {
                if (page == null) it.copy(review = null, bodyLoading = false, notice = R.string.mcp_stale)
                else it.copy(review = review.copy(body = page), bodyLoading = false)
            }
        }
    }

    fun approveReview(id: String, revision: Long, fingerprint: String) {
        val review = mutable.value.review?.takeIf {
            it.request.id == id && it.request.revision == revision && it.fingerprint == fingerprint
        } ?: return
        perform(review.request.id, closeReview = true) {
            controller.approveOperation(review.request.id, review.request.revision, review.fingerprint)
        }
    }
    fun denyReview(id: String, revision: Long) {
        val request = mutable.value.review?.request?.takeIf { it.id == id && it.revision == revision } ?: return
        perform(request.id, closeReview = true) { controller.denyOperation(request.id, request.revision) }
    }
    fun closeReview() {
        if (mutable.value.review?.request?.id in mutable.value.busy) return
        ++reviewGeneration
        mutable.update { it.copy(review = null, reviewLoadingId = null, bodyLoading = false) }
    }

    private fun perform(
        key: String,
        closeForm: Boolean = false,
        closeReview: Boolean = false,
        closeRecovery: Boolean = false,
        action: suspend () -> McpUiOutcome,
    ) {
        if (key in mutable.value.busy) return
        val closingRecovery = if (closeRecovery) mutable.value.recovery else null
        val closingReview = if (closeReview) mutable.value.review else null
        val closingForm = if (closeForm) mutable.value.form else null
        if (closeReview) ++reviewGeneration
        mutable.update { it.copy(busy = it.busy + key, notice = null, bodyLoading = if (closeReview) false else it.bodyLoading) }
        viewModelScope.launch {
            val result = try {
                withContext(ioDispatcher) { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { McpUiOutcome.UNAVAILABLE }
            mutable.update {
                it.copy(
                    busy = it.busy - key,
                    form = if (closeForm && result == McpUiOutcome.APPLIED && it.form?.id == closingForm?.id &&
                        it.form?.revision == closingForm?.revision) null else it.form,
                    recovery = if (closeRecovery && it.recovery == closingRecovery) null else it.recovery,
                    review = if (closeReview && it.review?.request == closingReview?.request &&
                        it.review?.fingerprint == closingReview?.fingerprint) null else it.review,
                    notice = when (result) {
                        McpUiOutcome.APPLIED -> null
                        McpUiOutcome.STALE -> R.string.mcp_stale
                        McpUiOutcome.DENIED -> R.string.mcp_denied
                        McpUiOutcome.UNAVAILABLE -> R.string.mcp_unavailable
                    },
                )
            }
            refresh()
        }
    }

    class Factory(private val controller: McpUiController) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass == McpUiViewModel::class.java)
            return McpUiViewModel(controller) as T
        }
    }

    companion object { const val GLOBAL = "global" }
}
