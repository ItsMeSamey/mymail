package app.smallthings.email.visual

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.AsyncTask
import android.os.Process
import android.view.View
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SendState
import app.smallthings.email.legacy.view.RecipientSelectView
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ComposerLocalHandoffBehaviorTest {
    @Test
    fun saveReopenAndCancelKeepTheLocalDraft() = exercise("compose-local-draft") {
        val initial = launchComposer()
        author(initial, withRecipient = true)
        overflow(initial, "save_draft_action")
        f.until("local draft write and composer finish") {
            drafts.messages.singleOrNull()?.subject == SUBJECT && f.capture.onMain { initial.isDestroyed }
        }
        awaitWrites()
        val stored = drafts.messages.single()
        val uid = stored.uid
        check(stored.getRecipients(RecipientType.TO).single().address == RECIPIENT)
        val reopened = launchComposer(MessageCompose.ACTION_EDIT_DRAFT, stored.makeMessageReference())
        f.until("stored draft restores exact authored fields") { f.capture.onMain {
            subject(reopened).text.toString() == SUBJECT && body(reopened).text.toString() == BODY &&
                recipient(reopened).objects.singleOrNull()?.address?.address == RECIPIENT
        } }
        overflow(reopened, "discard_action")
        val confirm = f.popup(reopened)
        f.click(reopened, confirm, f.string("dialog_confirm_delete_cancel_button"))
        f.until("cancel retains reopened composer") { f.capture.onMain { reopened.window.decorView.hasWindowFocus() && body(reopened).text.toString() == BODY } }
        check(drafts.messages.single().uid == uid && outbox.messages.isEmpty())
        assertInboxes()
    }

    @Test
    fun sendRejectsMissingRecipientsAndUnfinishedReply() = exercise("compose-send-admission") {
        val empty = launchComposer()
        author(empty, withRecipient = false)
        send(empty)
        f.until("actual missing-recipient error") { f.capture.onMain {
            recipient(empty).error?.toString() == f.string("message_compose_error_no_recipients")
        } }
        check(drafts.messages.isEmpty() && outbox.messages.isEmpty())
        overflow(empty, "discard_action")
        f.click(empty, f.popup(empty), f.string("dialog_confirm_delete_confirm_button"))
        f.until("discard completes without saving a draft") { f.capture.onMain { empty.isDestroyed } }
        awaitWrites()
        check(drafts.messages.isEmpty() && outbox.messages.isEmpty())
        val missing = "qa-compose-source-not-stored"
        check(inbox.getMessage(missing) == null)
        val reply = launchComposer(MessageCompose.ACTION_REPLY, MessageReference(f.first.accountId, inbox.databaseId, missing))
        val failed = MessageCompose::class.java.getDeclaredField("sourceFailed").apply { isAccessible = true }
        f.until("owned absent reply source failed") { f.capture.onMain { failed.getBoolean(reply) } }
        author(reply, withRecipient = true)
        send(reply)
        val sheet = f.popup(reply)
        f.until("actual unavailable-source dialog and recovery actions") { f.capture.onMain {
            f.label(sheet, f.string("compose_source_unavailable")) != null &&
                f.label(sheet, f.string("compose_continue_as_new")) != null
        } }
        f.capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(reply, sheet)
            val event = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)
            check(sheet.dispatchKeyEvent(event))
            check(sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)))
        }
        f.until("Back retains original reply") { f.capture.onMain { reply.window.decorView.hasWindowFocus() && body(reply).text.toString() == BODY } }
        awaitWrites()
        check(drafts.messages.isEmpty() && outbox.messages.isEmpty())
        assertInboxes()
    }

    @Test
    fun acceptedSendCommitsReadyOutboxBeforeDelivery() = exercise("compose-send-queue") {
        val host = launchComposer()
        author(host, withRecipient = true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val timedOut = java.util.concurrent.atomic.AtomicBoolean()
        controller.putBackground("owned fixture hold before Demo delivery", null) {
            entered.countDown()
            try { if (!release.await(45, TimeUnit.SECONDS)) timedOut.set(true) }
            finally { ended.countDown() }
        }
        try {
            check(entered.await(10, TimeUnit.SECONDS))
            send(host)
            f.until("real composer finish after durable Outbox acknowledgment") {
                f.capture.onMain { host.isDestroyed } && outbox.messages.singleOrNull()?.subject == SUBJECT
            }
            val queued = outbox.messages.single()
            check(queued.getRecipients(RecipientType.TO).single().address == RECIPIENT)
            val state = store.outboxStateRepository.getOutboxState(queued.databaseId)
            check(state.sendState == SendState.READY && state.numberOfSendAttempts == 0)
            check(drafts.messages.isEmpty() && !timedOut.get())
            assertInboxes()
        } finally {
            try {
                f.guard()
                val owned = outbox.messages.filter { it.subject == SUBJECT && it.getRecipients(RecipientType.TO).singleOrNull()?.address == RECIPIENT }
                check(outbox.messages.size == owned.size && owned.size <= 1)
                outbox.destroyMessages(owned)
            } finally { release.countDown() }
        }
        check(ended.await(10, TimeUnit.SECONDS) && !timedOut.get())
        awaitWrites()
        check(outbox.messages.isEmpty())
        assertInboxes()
    }

    private fun exercise(marker: String, test: Session.() -> Unit) = MailBehaviorFixture.run(marker) {
        guard()
        val pm = context.packageManager
        val target = context.packageName
        val testPackage = instrumentation.context.packageName
        check(target == "app.smallthings.email.visual" && testPackage == target + ".tests")
        for (pkg in listOf(target, testPackage)) {
            check(pm.checkPermission(Manifest.permission.INTERNET, pkg) == PackageManager.PERMISSION_DENIED)
            check(Manifest.permission.INTERNET !in pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty())
        }
        val backends = GlobalContext.get().get<BackendManager>()
        check(listOf(first.accountId, second).all { backends.getBackend(it) is DemoBackend })
        val component = ComponentName(context, MessageCompose::class.java)
        val previous = pm.getComponentEnabledSetting(component)
        val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        check(!info.exported && info.applicationInfo.uid == Process.myUid())
        val general = GlobalContext.get().get<GeneralSettingsManager>()
        val confirm = general.getConfig().interaction.isConfirmDiscardMessage
        try {
            general.update { it.copy(interaction = it.interaction.copy(isConfirmDiscardMessage = true)) }
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            val session = Session(this)
            try { session.test() } finally { session.close() }
        } finally {
            try { general.update { it.copy(interaction = it.interaction.copy(isConfirmDiscardMessage = confirm)) } }
            finally { pm.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP) }
        }
    }

    private class Session(val f: MailBehaviorFixture) {
        private val koin = GlobalContext.get()
        val store = koin.get<LocalStoreProvider>().getInstance(f.first.accountId)
        val controller = koin.get<MessagingController>()
        val inbox = store.getFolder("inbox").also { it.open() }
        private val other = koin.get<LocalStoreProvider>().getInstance(f.second).getFolder("inbox").also { it.open() }
        private val inboxIds = inbox.messages.map { it.uid }.toSet()
        private val otherIds = other.messages.map { it.uid }.toSet()
        val drafts = store.getFolder(store.createLocalFolder("QA authored drafts", FolderType.DRAFTS)).also { it.open() }
        val outbox = store.getFolder(koin.get<OutboxFolderManager>().getOutboxFolderIdSync(f.first.accountId)).also { it.open() }
        private val hosts = mutableListOf<MessageCompose>()
        init {
            check(inboxIds == HomeOverviewVisualFixtures.expectedInboxMessageIds && drafts.messages.isEmpty() && outbox.messages.isEmpty())
            checkNotNull(f.manager.updateSync(f.first.accountId) { it.copy(draftsFolderId = drafts.databaseId) })
        }
        fun assertInboxes() = check(inbox.messages.map { it.uid }.toSet() == inboxIds && other.messages.map { it.uid }.toSet() == otherIds)
        fun subject(host: MessageCompose): EditText = host.findViewById(f.res("subject"))
        fun body(host: MessageCompose): EditText = host.findViewById(f.res("message_content"))
        fun recipient(host: MessageCompose): RecipientSelectView = host.findViewById(f.res("to"))
        fun launchComposer(action: String = MessageCompose.ACTION_COMPOSE, ref: MessageReference? = null): MessageCompose {
            val intent = Intent(f.context, MessageCompose::class.java).setAction(action).putExtra(MessageCompose.EXTRA_ACCOUNT, f.first.accountId.toString())
            if (ref != null) intent.putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, ref.toIdentityString())
            val host = f.launch(intent) as MessageCompose
            hosts.add(host)
            f.until("owned focused compose form") { f.capture.onMain { host.window.decorView.hasWindowFocus() && subject(host).isLaidOut } }
            return host
        }
        fun author(host: MessageCompose, withRecipient: Boolean) = f.capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
            subject(host).setText(SUBJECT)
            body(host).setText(BODY)
            if (withRecipient) recipient(host).addRecipients(RecipientSelectView.Recipient(Address(RECIPIENT)))
        }
        fun overflow(host: MessageCompose, resource: String) {
            f.click(host, host.window.decorView, host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))
            f.click(host, f.popup(host), f.string(resource))
        }
        fun send(host: MessageCompose) = f.tap(host, host.window.decorView) {
            host.findViewById<View>(f.res("send"))?.takeIf { it.isEnabled }
        }
        fun awaitWrites() {
            repeat(2) {
                f.instrumentation.waitForIdleSync()
                val drained = CountDownLatch(1)
                AsyncTask.SERIAL_EXECUTOR.execute { drained.countDown() }
                check(drained.await(10, TimeUnit.SECONDS))
            }
            val end = CountDownLatch(1)
            controller.putBackground("owned composer writes drained", null) { end.countDown() }
            check(end.await(10, TimeUnit.SECONDS))
            f.instrumentation.waitForIdleSync()
        }
        fun close() {
            try {
                for (host in hosts.asReversed()) if (!f.capture.onMain { host.isDestroyed }) f.finish(host)
            } finally { awaitWrites() }
        }
    }

    companion object {
        private const val SUBJECT = "Synthetic local handoff"
        private const val BODY = "Body kept by the local handoff fixture."
        private const val RECIPIENT = "owned-recipient@example.invalid"
    }
}
