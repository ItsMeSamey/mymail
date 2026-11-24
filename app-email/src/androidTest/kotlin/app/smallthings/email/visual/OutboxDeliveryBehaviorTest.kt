package app.smallthings.email.visual

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.SendState
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeActionSheet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class OutboxDeliveryBehaviorTest {
    @Test
    fun acceptedFilingAndCleanupOperateOnlyOnTheirLocalRows() =
        MailBehaviorFixture.run("outbox-accepted-actions") {
            val actions = Actions(this)
            val sentinel = actions.queue("Unselected ready message")
            val accepted = actions.queue("Accepted local filing")
            val cleanup = actions.queue("Accepted local cleanup")
            actions.accept(accepted, discard = false)
            actions.accept(cleanup, discard = true)
            actions.review(accepted) { home ->
                val message = "outbox_delivery_accepted"
                val confirm = "outbox_delivery_retry_filing"
                val before = actions.submission(accepted)
                actions.cancel(home, actions.sheet(home, message, confirm, "outbox-accepted"))
                check(actions.submission(accepted) == before && actions.sentSubjects().isEmpty())
                actions.confirm(home, actions.sheet(home, message, confirm), confirm)
                until("accepted row filed into local Sent exactly once") {
                    actions.absent(accepted) && actions.sentSubjects() == listOf(accepted.subject)
                }
            }
            actions.review(cleanup) { home ->
                val confirm = "outbox_delivery_retry_cleanup"
                val message = "outbox_delivery_cleanup"
                val before = actions.submission(cleanup)
                actions.cancel(home, actions.sheet(home, message, confirm, "outbox-cleanup"))
                check(actions.submission(cleanup) == before)
                actions.confirm(home, actions.sheet(home, message, confirm), confirm)
                until("accepted discard completed locally") { actions.absent(cleanup) }
                check(actions.sentSubjects() == listOf(accepted.subject))
            }
            actions.assertUntouched(sentinel)
        }

    @Test
    fun readyAndUnconfirmedDraftActionsWaitForAcknowledgment() =
        MailBehaviorFixture.run("outbox-draft-actions") {
            val actions = Actions(this)
            val sentinel = actions.queue("Unselected ready message")
            val ready = actions.queue("Ready draft decision")
            val unknown = actions.queue("Unconfirmed draft decision")
            actions.claim(unknown)
            actions.review(ready) { home ->
                val message = "outbox_delivery_ready"
                val confirm = "move_to_drafts_action"
                actions.cancel(home, actions.sheet(home, message, confirm, "outbox-ready"))
                actions.assertUntouched(ready)
                val doomed = actions.sheet(home, message, confirm)
                try {
                    checkNotNull(manager.updateSync(first.accountId) { it.copy(draftsFolderId = null) })
                    actions.confirmAfterProvingRetention(home, doomed, confirm, ready)
                    actions.assertReader(home, ready)
                    actions.assertUntouched(ready)
                } finally {
                    checkNotNull(manager.updateSync(first.accountId) { it.copy(draftsFolderId = actions.draftsId) })
                }
                check(actions.draftSubjects().isEmpty())

                val contended = actions.sheet(home, message, confirm)
                actions.withSyntheticRowOwner(ready) {
                    actions.confirmAfterProvingRetention(home, contended, confirm, ready)
                    actions.assertReader(home, ready)
                    check(actions.status(ready) == OutboxDeliveryStatus.SENDING)
                    val busy = actions.sheet(home, "outbox_delivery_busy", null, "outbox-busy")
                    actions.cancel(home, busy)
                }
                actions.assertUntouched(ready)
                actions.confirmAfterProvingRetention(home, actions.sheet(home, message, confirm), confirm, ready)
                until("ready row moved after durable Drafts acknowledgment") {
                    actions.absent(ready) && actions.draftSubjects() == listOf(ready.subject)
                }
                actions.assertLeftReader(home, ready)
            }
            actions.review(unknown) { home ->
                val message = "outbox_delivery_create_draft_warning"
                val confirm = "outbox_delivery_create_draft"
                val receipt = actions.submission(unknown)
                actions.cancel(home, actions.sheet(home, message, confirm, "outbox-unconfirmed"))
                check(actions.submission(unknown) == receipt && actions.status(unknown) == OutboxDeliveryStatus.UNCONFIRMED)
                actions.confirm(home, actions.sheet(home, message, confirm), confirm)
                until("confirmed draft contains the original unconfirmed message") {
                    actions.absent(unknown) && actions.draftSubjects().toSet() == setOf(ready.subject, unknown.subject) &&
                        actions.draftSubjects().size == 2
                }
                actions.assertLeftReader(home, unknown)
            }
            actions.assertUntouched(sentinel)
            check(actions.sentSubjects().isEmpty())
        }

    private data class Row(val id: Long, val reference: MessageReference, val subject: String)

    private class Actions(private val fixture: MailBehaviorFixture) {
        init {
            fixture.guard()
        }

        private val koin = GlobalContext.get()
        private val account = fixture.first.accountId
        private val controller = koin.get<MessagingController>()
        private val store = koin.get<LocalStoreProvider>().getInstance(account)
        private val outbox = store.getFolder(koin.get<OutboxFolderManager>().getOutboxFolderIdSync(account)).apply { open() }
        private val inbox = store.getFolder("inbox").apply { open() }
        // DemoBackend.sendMessage delivers a new local copy to Inbox. Preserve every existing UID.
        private val originalInboxIds = inbox.getMessages(false).map { it.uid }.toSet()
        private val repository = store.outboxStateRepository
        private val drafts = store.getFolder("drafts").apply { open() }
        val draftsId = drafts.databaseId
        private val sentId = store.createLocalFolder("QA delivery Sent", FolderType.SENT)
        private val sent = store.getFolder(sentId).apply { open() }

        init {
            fixture.guard()
            check(sent.isLocalOnly && drafts.type == FolderType.DRAFTS && drafts.serverId == "drafts" && outbox.type == FolderType.OUTBOX)
            check(sentSubjects().isEmpty() && draftSubjects().isEmpty() && outbox.getMessages(false).isEmpty())
            check(store.pendingCommands.isEmpty())
            checkNotNull(fixture.manager.updateSync(account) {
                it.copy(sentFolderId = sentId, draftsFolderId = draftsId, isUploadSentMessages = true)
            })
        }

        fun queue(subject: String): Row {
            fixture.guard()
            val raw = listOf("From: QA Sender <sender@example.invalid>", "To: QA Recipient <recipient@example.invalid>",
                "Subject: $subject", "Message-ID: <" + subject.replace(' ', '-') + "@example.invalid>",
                "MIME-Version: 1.0", "Content-Type: text/plain; charset=utf-8", "", "Synthetic delivery fixture").joinToString("\r\n")
            val mail = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
            val id = controller.queueMessageForSending(account, mail, null)
            val stored = checkNotNull(outbox.getMessage(id))
            check(stored.subject == subject)
            return Row(id, stored.makeMessageReference(), subject)
        }

        fun claim(row: Row) = checkNotNull(repository.claimSubmission(row.id, outbox.databaseId, row.reference.uid))
        fun accept(row: Row, discard: Boolean) {
            val receipt = claim(row)
            repository.markAccepted(row.id, receipt.attemptId)
            if (discard) repository.markDiscardRequested(row.id, receipt.attemptId)
        }
        fun status(row: Row) = controller.getOutboxDeliveryStatus(row.reference)
        fun submission(row: Row) = repository.getSubmission(row.id)
        fun absent(row: Row) = outbox.getMessages(false).none { it.uid == row.reference.uid } && submission(row) == null
        fun sentSubjects() = sent.getMessages(false).map { it.subject }
        fun draftSubjects() = drafts.getMessages(false).map { it.subject }
        fun assertUntouched(row: Row) {
            check(outbox.getMessage(row.reference.uid)?.databaseId == row.id && submission(row) == null)
            val state = repository.getOutboxState(row.id)
            check(state.sendState == SendState.READY && state.numberOfSendAttempts == 0)
            fixture.until("synthetic account pending commands drained") { store.pendingCommands.isEmpty() }
            check(inbox.getMessages(false).map { it.uid }.toSet() == originalInboxIds)
        }

        fun review(row: Row, test: (MessageHomeActivity) -> Unit) {
            val host = fixture.launch(MessageHomeActivity.actionDisplayMessageIntent(fixture.context, row.reference)) as MessageHomeActivity
            try {
                assertReader(host, row)
                test(host)
            } finally {
                if (fixture.capture.onMain { host.isFinishing }) {
                    fixture.until("finished reader destroyed") { fixture.capture.onMain { host.isDestroyed } }
                } else if (!fixture.capture.onMain { host.isDestroyed }) {
                    fixture.finish(host)
                }
            }
        }

        fun assertReader(host: MessageHomeActivity, row: Row) = fixture.until("same Outbox reader subject") {
            fixture.capture.onMain {
                val reader = host.findViewById<ViewGroup>(fixture.res("message_view_container"))
                reader != null && fixture.label(reader, row.subject) != null && host.window.decorView.hasWindowFocus()
            }
        }

        fun assertLeftReader(host: MessageHomeActivity, row: Row) = fixture.until("reader navigated after acknowledged move") {
            fixture.capture.onMain {
                val reader = host.findViewById<ViewGroup>(fixture.res("message_view_container"))
                host.isFinishing || host.isDestroyed || reader == null || fixture.label(reader, row.subject) == null
            }
        }

        private fun clickFocused(host: MessageHomeActivity, window: View, action: String) {
            // The dismissed modal may detach before the retained Activity receives focus again.
            fixture.until("focused owned delivery window and action: $action") { fixture.capture.onMain {
                window.isAttachedToWindow && window.isShown && window.hasWindowFocus() &&
                    window.windowVisibility == View.VISIBLE && fixture.label(window, action) != null
            } }
            fixture.tap(host, window) {
                if (window.isAttachedToWindow && window.isShown && window.hasWindowFocus() &&
                    window.windowVisibility == View.VISIBLE) fixture.label(window, action) else null
            }
        }

        fun sheet(host: MessageHomeActivity, message: String, confirm: String?, caption: String? = null): View {
            val decor = host.window.decorView
            clickFocused(host, decor, host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))
            val overflow = fixture.popup(host)
            val title = fixture.string("outbox_delivery_title")
            fixture.capture.onMain {
                if (fixture.label(overflow, title) == null && overflow is ViewGroup) {
                    val list = overflow.descendants.filterIsInstance<ListView>().singleOrNull()
                    if (list != null) {
                        val index = (0 until list.count).firstOrNull { list.getItemAtPosition(it).toString() == title }
                        if (index != null) list.setSelection(index)
                    }
                }
            }
            clickFocused(host, overflow, title)
            var modal: View? = null
            fixture.until("delivery dialog visible") {
                val focused = fixture.popup(host)
                val matches = fixture.capture.onMain { focused !== overflow && fixture.label(focused, fixture.string(message)) != null }
                if (matches) modal = focused
                matches
            }
            val window = checkNotNull(modal)
            fixture.capture.onMain {
                val messageView = checkNotNull(fixture.label(window, fixture.string(message)))
                val rect = Rect()
                check(messageView.getGlobalVisibleRect(rect) && rect.width() > 0 && rect.height() > 0)
                val bounds = Rect().also { check(window.getGlobalVisibleRect(it)) }
                check(rect.left > bounds.left && rect.right < bounds.right)
                check(fixture.label(window, title) != null)
                if (confirm != null) {
                    check(fixture.label(window, fixture.string(confirm)) != null)
                } else {
                    check(fixture.label(window, fixture.string("move_to_drafts_action")) == null)
                    check(fixture.label(window, fixture.string("outbox_delivery_create_draft")) == null)
                }
                check(fixture.label(window, host.getString(android.R.string.cancel)) != null)
            }
            if (caption != null) {
                val dialog = fixture.capture.onMain {
                    IsolatedVisualDisplay.checkActivity(host)
                    val sheet = window.findViewTreeOnBackPressedDispatcherOwner() as? NativeActionSheet
                        ?: error("Expected the native delivery sheet on the focused window")
                    check(sheet.isShowing && sheet.window?.decorView === window && window.hasWindowFocus())
                    // Production creates this sheet with requireActivity().window.decorView as its anchor.
                    val field = NativeActionSheet::class.java.getDeclaredField("anchor").apply { isAccessible = true }
                    check(field.get(sheet) === host.window.decorView)
                    check(window.display?.displayId == host.display?.displayId && window.context.packageName == host.packageName)
                    sheet
                }
                fixture.capture.captureDialog(host, dialog, caption)
            }
            return window
        }

        fun confirm(host: MessageHomeActivity, window: View, action: String) {
            clickFocused(host, window, fixture.string(action))
            awaitDecision(window)
        }
        fun cancel(host: MessageHomeActivity, window: View) {
            clickFocused(host, window, host.getString(android.R.string.cancel))
            awaitDecision(window)
        }

        fun confirmAfterProvingRetention(host: MessageHomeActivity, window: View, action: String, row: Row) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            controller.putBackground("QA hold owned Drafts acknowledgment", null) {
                entered.countDown()
                check(release.await(25, TimeUnit.SECONDS))
            }
            try {
                check(entered.await(10, TimeUnit.SECONDS))
                clickFocused(host, window, fixture.string(action))
                fixture.until("decision dismissed with command queued") { fixture.capture.onMain { !window.isAttachedToWindow } }
                fixture.until("actual moveToDrafts command is queued before acknowledgment") {
                    val field = controller.javaClass.getDeclaredField("queuedCommands").apply { isAccessible = true }
                    val queued = field.get(controller) as java.util.concurrent.BlockingQueue<*>
                    queued.toTypedArray().filterNotNull().any { command ->
                        val description = command.javaClass.getDeclaredField("description").apply { isAccessible = true }
                        description.get(command) == "moveToDrafts"
                    }
                }
                assertReader(host, row)
                check(outbox.getMessage(row.reference.uid)?.databaseId == row.id && submission(row) == null)
            } finally {
                release.countDown()
            }
            awaitDecision(window)
        }

        private fun awaitDecision(window: View) {
            fixture.until("delivery dialog dismissal") { fixture.capture.onMain { !window.isAttachedToWindow } }
            fixture.instrumentation.waitForIdleSync()
            val fence = CountDownLatch(1)
            controller.putBackground("QA delivery action queue fence", null) { fence.countDown() }
            check(fence.await(10, TimeUnit.SECONDS))
            fixture.instrumentation.waitForIdleSync()
        }

        fun withSyntheticRowOwner(row: Row, action: () -> Unit) {
            fixture.guard()
            val owners = listOf(account to row.id)
            // Exercise the real in-process owner guard without calling a transport or performing any send.
            val reserve = controller.javaClass.getDeclaredMethod("reserveOutboxRows", List::class.java).apply { isAccessible = true }
            val release = controller.javaClass.getDeclaredMethod("releaseOutboxRows", List::class.java).apply { isAccessible = true }
            check(reserve.invoke(controller, owners) == true)
            try {
                check(status(row) == OutboxDeliveryStatus.SENDING)
                action()
            } finally {
                release.invoke(controller, owners)
            }
        }
    }
}
