package app.smallthings.email.visual

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.AsyncTask
import android.os.Bundle
import android.os.Process
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SendState
import app.smallthings.email.legacy.message.html.HtmlConverter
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
    fun legacyBottomPostedReplyReopensAndSavesAboveItsQuote() = exercise("compose-legacy-reply-draft") {
        val uid = seedLegacyReply()
        val initial = launchComposer(MessageCompose.ACTION_EDIT_DRAFT, checkNotNull(drafts.getMessage(uid)).makeMessageReference())
        assertLegacyReplyEditor(initial, LEGACY_REPLY, LEGACY_CURSOR)
        val edited = LEGACY_REPLY.substring(0, LEGACY_CURSOR) + "!" + LEGACY_REPLY.substring(LEGACY_CURSOR)
        f.capture.onMain {
            val editor = body(initial)
            withRecoveryEditor(initial, editor) { input, _ -> check(input.commitText("!", 1)) }
            check(editor.text.toString() == edited && editor.selectionStart == LEGACY_CURSOR + 1)
        }
        overflow(initial, "save_draft_action")
        f.until("legacy draft saved and original editor closed") { f.capture.onMain { initial.isDestroyed } }
        awaitWrites()
        val saved = drafts.messages.single()
        check(saved.uid == uid && saved.subject == LEGACY_SUBJECT)
        assertLegacyReplyParts(uid, edited, replyAfterQuote = false)
        val reopened = launchComposer(MessageCompose.ACTION_EDIT_DRAFT, saved.makeMessageReference())
        check(reopened !== initial)
        assertLegacyReplyEditor(reopened, edited, LEGACY_CURSOR + 1)
        captureLegacyReplyEditor(reopened, edited, LEGACY_CURSOR + 1)
        f.finish(reopened)
        awaitWrites()
        assertLegacyReplyParts(uid, edited, replyAfterQuote = false)
        check(drafts.messages.single().uid == uid && outbox.messages.isEmpty())
        assertInboxes()
        f.instrumentation.sendStatus(0, Bundle().apply {
            putString("emailLegacyReplyDraft", "restored-caret,reply-above-quote,local-save,reopen,html,plain,attachment,outbox-empty")
        })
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
        check(target == VisualFixtureAdapter.expectedPackage && testPackage == target + ".tests")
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
        fun seedLegacyReply(): String {
            f.guard()
            check(drafts.isLocalOnly && drafts.messages.isEmpty() && outbox.messages.isEmpty())
            checkNotNull(f.manager.updateSync(f.first.accountId) {
                it.copy(messageFormat = MessageFormat.HTML)
            })
            // The bottom-posted C82 MIME fixture, including the UTF-16 offsets and attached bytes.
            val replyHtml = HtmlConverter.textToHtmlFragment(LEGACY_REPLY)
            val footer = LEGACY_HEAD.length + LEGACY_WRAPPER.length
            val identity = "!f=HTML&q=SHOW&qs=PREFIX&o=$footer&l=${replyHtml.length}&fo=$footer" +
                "&po=${LEGACY_PLAIN_QUOTE.length + 2}&pl=${LEGACY_REPLY.length}&p=$LEGACY_CURSOR"
            val raw = listOf(
                "From: Sender <sender@example.invalid>", "To: $RECIPIENT", "Subject: $LEGACY_SUBJECT",
                "Date: Mon, 01 Jan 2024 12:00:00 +0000", "Message-ID: <qa-legacy-draft@example.invalid>",
                "MIME-Version: 1.0", "$LEGACY_IDENTITY_HEADER: $identity", "Content-Type: multipart/mixed; boundary=mixed", "",
                "--mixed", "Content-Type: multipart/alternative; boundary=alt", "",
                "--alt", "Content-Type: text/plain; charset=utf-8", "Content-Transfer-Encoding: 8bit", "",
                "$LEGACY_PLAIN_QUOTE\r\n$LEGACY_REPLY",
                "--alt", "Content-Type: text/html; charset=utf-8", "Content-Transfer-Encoding: 8bit", "",
                LEGACY_HEAD + LEGACY_WRAPPER + replyHtml + LEGACY_TAIL, "--alt--",
                "--mixed", "Content-Type: application/octet-stream; name=\"data.bin\"",
                "Content-Disposition: attachment; filename=\"data.bin\"; size=999", "Content-ID: <opaque@example.org>",
                "Content-Transfer-Encoding: base64", "", "YWJj", "--mixed--", "",
            ).joinToString("\r\n")
            val mime = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { setFlag(Flag.DRAFT, true) }
            val id = checkNotNull(controller.saveDraft(f.first.accountId, mime, null, LEGACY_SUBJECT))
            val stored = drafts.messages.single()
            check(stored.databaseId == id && stored.subject == LEGACY_SUBJECT)
            return stored.uid.also { assertLegacyReplyParts(it, LEGACY_REPLY, replyAfterQuote = true) }
        }

        fun assertLegacyReplyParts(uid: String, reply: String, replyAfterQuote: Boolean) {
            f.guard()
            val stored = controller.loadMessage(f.first.accountId, drafts.databaseId, uid)
            fun part(parent: Part, type: String) = checkNotNull(MimeUtility.findFirstPartByMimeType(parent, type))
            fun text(part: Part) = checkNotNull(MessageExtractor.getTextFromPart(part))
            // The shared leaf lookup deliberately skips multipart containers.
            fun findAlternative(parent: Part): Part? {
                val multipart = parent.body as? Multipart ?: return null
                if (parent.isMimeType("multipart/alternative")) return parent
                return multipart.bodyParts.firstNotNullOfOrNull(::findAlternative)
            }
            val alternative = checkNotNull(findAlternative(stored)) { "Legacy draft is missing its multipart/alternative" }
            val fragment = HtmlConverter.textToHtmlFragment(reply)
            val expectedHtml = if (replyAfterQuote) LEGACY_HEAD + LEGACY_WRAPPER + fragment + LEGACY_TAIL
                else LEGACY_HEAD + fragment + LEGACY_WRAPPER + LEGACY_TAIL
            val expectedPlain = if (replyAfterQuote) "$LEGACY_PLAIN_QUOTE\n$reply" else "$reply\n\n$LEGACY_PLAIN_QUOTE"
            check(text(part(alternative, "text/html")) == expectedHtml) { "Legacy draft HTML or quote order changed" }
            check(text(part(alternative, "text/plain")).replace("\r\n", "\n") == expectedPlain) { "Legacy draft plain quote or reply order changed" }
            val attachments = mutableListOf<Part>()
            MessageExtractor.findViewablesAndAttachments(stored, null, attachments)
            val attachment = attachments.single()
            check(attachment.isMimeType("application/octet-stream"))
            check(MimeUtility.getHeaderParameter(attachment.disposition, "filename") == "data.bin")
            val bytes = MimeUtility.decodeBody(attachment.body)
            try {
                check(bytes.readNBytes(4).contentEquals("abc".toByteArray()))
            } finally {
                MimeUtility.closeInputStreamWithoutDeletingTemporaryFiles(bytes)
            }
            check(outbox.messages.isEmpty() && store.pendingCommands.isEmpty())
        }

        fun assertLegacyReplyEditor(host: MessageCompose, reply: String, caret: Int) {
            val decor = host.window.decorView
            val editor = f.capture.onMain { body(host) }
            val quote = f.capture.onMain { checkNotNull(host.findViewById<WebView>(f.res("quoted_html"))) }
            fun editorAboveQuote(): Boolean {
                val bodyBounds = Rect()
                val quoteBounds = Rect()
                return decor.hasWindowFocus() && editor.hasFocus() && editor.isEnabled &&
                    editor.text.toString() == reply && editor.selectionStart == caret && editor.selectionEnd == caret &&
                    subject(host).text.toString() == LEGACY_SUBJECT &&
                    recipient(host).objects.singleOrNull()?.address?.address == RECIPIENT &&
                    editor.rootView === decor && editor.isShown && editor.getGlobalVisibleRect(bodyBounds) &&
                    quote.rootView === decor && quote.isShown && quote.getGlobalVisibleRect(quoteBounds) &&
                    bodyBounds.bottom <= quoteBounds.top && quote.progress == 100 && quote.contentHeight > 0
            }
            f.until("focused authored reply above the restored HTML quote") { f.capture.onMain { editorAboveQuote() } }
            val drawn = CountDownLatch(1)
            var verifying = true
            var matches = 0
            try {
                f.capture.onMain {
                    IsolatedVisualDisplay.checkActivity(host)
                    quote.setFindListener { _, count, done ->
                        if (done) {
                            matches = count
                            quote.setFindListener(null)
                            quote.clearMatches()
                            quote.postVisualStateCallback(2L, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) { drawn.countDown() }
                            })
                        }
                    }
                    quote.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (!verifying) return
                            if (editorAboveQuote()) quote.findAllAsync(LEGACY_QUOTE_MARKER) else drawn.countDown()
                        }
                    })
                }
                check(drawn.await(5, TimeUnit.SECONDS) && matches == 1) { "Original quote did not render exactly once" }
                check(f.capture.onMain { editorAboveQuote() })
            } finally {
                f.capture.onMain {
                    verifying = false
                    quote.setFindListener(null)
                    quote.clearMatches()
                }
            }
        }

        fun captureLegacyReplyEditor(host: MessageCompose, reply: String, caret: Int) {
            val editor = f.capture.onMain { body(host) }
            fun checkFocusedCaret() {
                IsolatedVisualDisplay.checkActivity(host)
                val decor = host.window.decorView
                check(decor.hasWindowFocus() && decor.findFocus() === editor && editor.rootView === decor)
                check(body(host) === editor && editor.isShown && editor.text.toString() == reply)
                check(editor.selectionStart == caret && editor.selectionEnd == caret)
            }
            val cursorWasVisible = f.capture.onMain {
                checkFocusedCaret()
                editor.isCursorVisible.also { check(it) { "Expected the focused draft editor to show its cursor" } }
            }
            try {
                f.capture.onMain {
                    // PixelCopy compares the entire window. Keep the editor focused and suppress only its blinking glyph.
                    editor.isCursorVisible = false
                    checkFocusedCaret()
                    check(!editor.isCursorVisible)
                }
                f.capture.captureActivity(host, "compose-legacy-reply-draft")
                f.capture.onMain {
                    checkFocusedCaret()
                    check(!editor.isCursorVisible)
                }
            } finally {
                f.capture.onMain { editor.isCursorVisible = cursorWasVisible }
            }
            f.capture.onMain {
                checkFocusedCaret()
                check(editor.isCursorVisible == cursorWasVisible)
            }
            f.instrumentation.sendStatus(0, Bundle().apply {
                putString("emailLegacyReplyCapture",
                    "focused=true selection=$caret..$caret cursorVisibleBefore=$cursorWasVisible cursorVisibleDuring=false cursorVisibleAfter=$cursorWasVisible")
            })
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
        private const val LEGACY_SUBJECT = "Synthetic legacy reply draft"
        private const val LEGACY_IDENTITY_HEADER = "X-K9mail-Identity"
        private const val LEGACY_REPLY = "Draft & reply"
        private const val LEGACY_CURSOR = 3
        private const val LEGACY_PLAIN_QUOTE = "> Original 📎"
        private const val LEGACY_HEAD = "<!doctype html><html><head><title>📎</title></head><body>"
        private const val LEGACY_QUOTE_MARKER = "Nested original"
        private const val LEGACY_WRAPPER = "<div class=\"gmail_quote\">Writer:<blockquote class=\"gmail_quote\" style=\"padding-left:1ex\">" +
            "<div class=\"gmail_quote\">$LEGACY_QUOTE_MARKER</div><img src=\"cid:opaque@example.org\"></blockquote></div>"
        private const val LEGACY_TAIL = "</body></html>"
        private const val SUBJECT = "Synthetic local handoff"
        private const val BODY = "Body kept by the local handoff fixture."
        private const val RECIPIENT = "owned-recipient@example.invalid"
    }
}
