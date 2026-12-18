package app.smallthings.email.feature.mcp.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class McpUiViewModelTest {
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun resumeAndRetryShareTheInFlightRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        controller.snapshots.value = McpUiSnapshot(available = false)
        val gate = CompletableDeferred<Unit>()
        controller.refreshGate = gate
        val vm = McpUiViewModel(controller, dispatcher)
        vm.refresh()
        runCurrent()
        assertEquals(1, controller.refreshes)
        assertTrue(vm.state.value.loading)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(false, vm.state.value.loading)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, controller.refreshes)
    }

    @Test fun unavailableSnapshotKeepsTheDraftAndExpiredRequestReloadReturnsHome() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        val request = McpUiConnectionRequest("request", 7, "Agent", McpUiBroker("Broker", "example.broker"), Long.MAX_VALUE)
        vm.openConnectionRequest(request)
        vm.editName("Unsaved name")
        vm.editPermission(McpUiCapability.SEND, McpUiDecision.DENY)
        val draft = vm.state.value.form
        controller.snapshots.value = McpUiSnapshot(available = false)
        vm.reloadForm()
        assertEquals(draft, vm.state.value.form)
        controller.snapshots.value = McpUiSnapshot(connectionRequests = listOf(request.copy(expiresAtMillis = 0)))
        vm.reloadForm()
        assertNull(vm.state.value.form)
        assertTrue(controller.saves.isEmpty())
    }

    @Test fun approvalCompletionDoesNotDismissAnotherReview() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        vm.review(controller.first.request)
        runCurrent()
        vm.approveReview("first", 1, "snapshot:first")
        runCurrent()
        vm.review(controller.second.request)
        runCurrent()
        assertEquals("second", vm.state.value.review?.request?.id)
        controller.approval.complete(McpUiOutcome.APPLIED)
        advanceUntilIdle()
        assertEquals("second", vm.state.value.review?.request?.id)
        assertTrue(vm.state.value.busy.isEmpty())
    }

    @Test fun bodyFromRetiredSnapshotCannotReplaceNewReview() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        vm.review(controller.first.request)
        runCurrent()
        vm.pageBody("next")
        runCurrent()
        assertTrue(vm.state.value.bodyLoading)
        vm.review(controller.second.request)
        runCurrent()
        assertEquals(false, vm.state.value.bodyLoading)
        controller.body.complete(McpUiBodyPage("Old message", null, null))
        advanceUntilIdle()
        assertEquals("second", vm.state.value.review?.request?.id)
        assertEquals("second body", vm.state.value.review?.body?.text)
    }

    @Test fun oneApprovalUsesOnlyDisplayedFingerprintAndBlocksBodyRequestsWhileBusy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        vm.review(controller.first.request)
        runCurrent()
        vm.approveReview("first", 1, "another snapshot")
        runCurrent()
        assertEquals(0, controller.approvals.size)
        vm.approveReview("first", 1, "snapshot:first")
        vm.approveReview("first", 1, "snapshot:first")
        vm.pageBody("next")
        runCurrent()
        assertEquals(listOf(Triple("first", 1L, "snapshot:first")), controller.approvals)
        assertEquals(0, controller.bodyRequests)
        controller.approval.complete(McpUiOutcome.APPLIED)
        advanceUntilIdle()
        assertNull(vm.state.value.review)
    }

    @Test fun lateBodyCompletionCannotResurrectAnApprovedOperation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        vm.review(controller.first.request)
        runCurrent()
        vm.pageBody("next")
        runCurrent()
        vm.approveReview("first", 1, "snapshot:first")
        runCurrent()
        controller.approval.complete(McpUiOutcome.APPLIED)
        runCurrent()
        controller.body.complete(McpUiBodyPage("Old content", null, null))
        advanceUntilIdle()
        assertNull(vm.state.value.review)
        assertEquals(false, vm.state.value.bodyLoading)
    }

    @Test fun toggleUsesTheRevisionActuallyRenderedByItsCaller() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        runCurrent()
        controller.snapshots.value = controller.snapshots.value.copy(revision = 9)
        vm.setEnabled(false, 4)
        advanceUntilIdle()
        assertEquals(false to 4L, controller.enabledRequest)
    }


    @Test fun accountScopeIsExplicitAndPendingSaveCannotBeEditedOrSubmittedAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        val broker = McpUiBroker("Broker", "example.broker")
        vm.openConnectionRequest(McpUiConnectionRequest("connection", 7, "Agent", broker, Long.MAX_VALUE))
        assertTrue(vm.state.value.form!!.policy.accountIds.isEmpty())
        vm.editAccount("chosen", true)
        vm.editPermission(McpUiCapability.SEND, McpUiDecision.DENY)
        val submitted = vm.state.value.form!!
        controller.snapshots.value = controller.snapshots.value.copy(accounts = listOf(
            McpUiAccount("chosen", "Chosen", null), McpUiAccount("new", "New account", null),
        ))
        vm.saveForm("connection", 7, true)
        runCurrent()
        vm.editAccount("new", true)
        vm.editPermission(McpUiCapability.SEND, McpUiDecision.ALLOW)
        vm.editName("Another name")
        vm.saveForm("connection", 7, true)
        runCurrent()
        assertEquals(1, controller.saves.size)
        assertEquals(setOf("chosen"), controller.saves.single().accountIds)
        assertEquals(submitted.policy, controller.saves.single())
        assertEquals(submitted, vm.state.value.form)
        controller.save.complete(McpUiOutcome.APPLIED)
        advanceUntilIdle()
        assertNull(vm.state.value.form)
    }

    @Test fun staleFormRevisionOrRequestKindCannotSubmitAnotherForm() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        vm.openConnectionRequest(McpUiConnectionRequest("connection", 7, "Agent",
            McpUiBroker("Broker", "example.broker"), Long.MAX_VALUE))
        vm.editAccount("chosen", true)
        vm.saveForm("connection", 6, true)
        vm.saveForm("connection", 7, false)
        vm.saveForm("other", 7, true)
        advanceUntilIdle()
        assertTrue(controller.saves.isEmpty())
    }


    @Test fun uncertainRecoveryAcknowledgesOnlyTheDisplayedRecordAndNeverSendsIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        val record = McpUiRecoveryRequest("unknown", 17, "immutable", "Revoked agent",
            McpUiCapability.SEND, 17, "client-operation")
        controller.snapshots.value = controller.snapshots.value.copy(enabled = false, recoveryRequests = listOf(record))
        vm.openRecovery(record)
        vm.allowNewAttempt("other", 17, "immutable")
        vm.allowNewAttempt("unknown", 18, "immutable")
        vm.allowNewAttempt("unknown", 17, "changed")
        runCurrent()
        assertTrue(controller.recoveries.isEmpty())
        vm.allowNewAttempt("unknown", 17, "immutable")
        vm.allowNewAttempt("unknown", 17, "immutable")
        runCurrent()
        vm.openRecovery(record.copy(id = "different"))
        assertEquals(record, vm.state.value.recovery)
        assertEquals(listOf(Triple("unknown", 17L, "immutable")), controller.recoveries)
        assertTrue(controller.approvals.isEmpty())
        assertTrue(controller.saves.isEmpty())
        assertEquals(0, controller.bodyRequests)
        controller.recoveryResult.complete(McpUiOutcome.APPLIED)
        advanceUntilIdle()
        assertNull(vm.state.value.recovery)
    }

    @Test fun forgettingRequiresAnAlreadyRevokedFormAndTheDisplayedRevision() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val controller = FakeController()
        val vm = McpUiViewModel(controller, dispatcher)
        val active = McpUiConnection("connection", 1, "Agent", McpUiBroker("Broker", "example.broker"),
            McpUiPolicy(setOf("chosen"), mapOf(McpUiCapability.READ to McpUiDecision.ALLOW)), enabled = false)
        vm.openConnection(active)
        vm.forgetForm("connection", 1)
        runCurrent()
        assertTrue(controller.forgets.isEmpty()) // Disabled is not the same as revoked.
        vm.openConnection(active.copy(revision = 2, revoked = true))
        val readOnly = vm.state.value.form
        vm.editName("Changed")
        vm.editAccount("new", true)
        vm.editPermission(McpUiCapability.SEND, McpUiDecision.ALLOW)
        vm.saveForm("connection", 2, false)
        vm.revokeForm("connection", 2, false)
        vm.forgetForm("connection", 1)
        vm.forgetForm("other", 2)
        runCurrent()
        assertEquals(readOnly, vm.state.value.form)
        assertTrue(controller.saves.isEmpty())
        assertTrue(controller.forgets.isEmpty())
        vm.forgetForm("connection", 2)
        vm.forgetForm("connection", 2)
        runCurrent()
        assertEquals(listOf("connection" to 2L), controller.forgets)
        controller.forgetResult.complete(McpUiOutcome.APPLIED)
        advanceUntilIdle()
        assertNull(vm.state.value.form)
    }

    private class FakeController : McpUiController {
        val first = review("first")
        val second = review("second")
        override val snapshots = MutableStateFlow(McpUiSnapshot(
            enabled = true,
            operationRequests = listOf(first.request, second.request),
        ))
        val recoveryResult = CompletableDeferred<McpUiOutcome>()
        val forgetResult = CompletableDeferred<McpUiOutcome>()
        val recoveries = mutableListOf<Triple<String, Long, String>>()
        val forgets = mutableListOf<Pair<String, Long>>()
        val save = CompletableDeferred<McpUiOutcome>()
        val saves = mutableListOf<McpUiPolicy>()
        val approval = CompletableDeferred<McpUiOutcome>()
        val body = CompletableDeferred<McpUiBodyPage?>()
        val approvals = mutableListOf<Triple<String, Long, String>>()
        var bodyRequests = 0
        var enabledRequest: Pair<Boolean, Long>? = null

        var refreshGate: CompletableDeferred<Unit>? = null
        var refreshes = 0

        override suspend fun refresh() {
            refreshes++
            refreshGate?.await()
        }
        override suspend fun setEnabled(enabled: Boolean, expectedRevision: Long): McpUiOutcome {
            enabledRequest = enabled to expectedRevision
            return McpUiOutcome.STALE
        }
        override suspend fun operationReview(id: String, expectedRevision: Long) =
            listOf(first, second).find { it.request.id == id && it.request.revision == expectedRevision }
        override suspend fun operationBodyPage(id: String, expectedRevision: Long, fingerprint: String, cursor: String): McpUiBodyPage? {
            bodyRequests++
            return body.await()
        }
        override suspend fun approveOperation(id: String, expectedRevision: Long, fingerprint: String): McpUiOutcome {
            approvals += Triple(id, expectedRevision, fingerprint)
            return approval.await()
        }
        override suspend fun denyOperation(id: String, expectedRevision: Long) = McpUiOutcome.DENIED
        override suspend fun allowNewAttempt(id: String, expectedRevision: Long, expectedFingerprint: String): McpUiOutcome {
            recoveries += Triple(id, expectedRevision, expectedFingerprint)
            return recoveryResult.await()
        }
        override suspend fun forgetConnection(id: String, expectedRevision: Long): McpUiOutcome {
            forgets += id to expectedRevision
            return forgetResult.await()
        }
        override suspend fun revokeBroker(id: String, expectedRevision: Long) = McpUiOutcome.DENIED
        override suspend fun saveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy): McpUiOutcome {
            saves += policy
            return save.await()
        }
        override suspend fun revokeConnection(id: String, expectedRevision: Long) = McpUiOutcome.DENIED
        override suspend fun approveConnection(id: String, expectedRevision: Long, name: String, policy: McpUiPolicy): McpUiOutcome {
            saves += policy
            return save.await()
        }
        override suspend fun denyConnection(id: String, expectedRevision: Long) = McpUiOutcome.DENIED
        override suspend fun brokerConsent(nonce: String): McpUiBrokerConsent? = null
        override suspend fun approveBroker(nonce: String) = McpUiOutcome.DENIED
        override suspend fun denyBroker(nonce: String) = McpUiOutcome.DENIED

        companion object {
            fun review(id: String) = McpUiOperationReview(
                request = McpUiOperationRequest(id, 1, "Agent", "Account", McpUiOperationKind.SEND, id, Long.MAX_VALUE),
                fingerprint = "snapshot:" + id,
                body = McpUiBodyPage(id + " body", null, "next"),
            )
        }
    }
}
