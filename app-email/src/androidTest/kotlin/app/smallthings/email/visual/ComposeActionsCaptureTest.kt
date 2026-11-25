package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.AsyncTask
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog
import app.smallthings.email.legacy.view.RecipientSelectView
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.text.view.ParagraphView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ComposeActionsCaptureTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext

    @Test
    fun captureComposerAction() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-composer-actions")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        val action = when (id) {
            "compose-reply", "compose-source-recovery" -> MessageCompose.ACTION_REPLY
            "compose-reply-all" -> MessageCompose.ACTION_REPLY_ALL
            "compose-forward" -> MessageCompose.ACTION_FORWARD
            "compose-attachment" -> MessageCompose.ACTION_FORWARD_AS_ATTACHMENT
            "compose-recipients", "compose-draft-dialog" -> MessageCompose.ACTION_COMPOSE
            else -> error("Unsupported composer fixture")
        }
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val pm = context.packageManager
        val component = ComponentName(context, MessageCompose::class.java)
        val initial = pm.getComponentEnabledSetting(component)
        try {
            val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!info.exported && info.applicationInfo.uid == android.os.Process.myUid())
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            IsolatedVisualDisplay.runIfRequested {
                val intent = Intent(context, MessageCompose::class.java).setAction(action)
                    .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (action != MessageCompose.ACTION_COMPOSE) {
                    val sourceUid = when (id) {
                        "compose-reply-all" -> "02-many-recipients"
                        "compose-source-recovery" -> {
                            session.assertOwnedAccountsOnly()
                            val koin = GlobalContext.get()
                            val store = koin.get<LocalStoreProvider>().getInstance(session.accountId)
                            val drafts = store.getFolder("drafts").apply { open() }
                            check(drafts.serverId == "drafts" && drafts.databaseId > 0 && drafts.getMessages(false).isEmpty())
                            checkNotNull(koin.get<LegacyAccountManager>().updateSync(session.accountId) { it.copy(draftsFolderId = drafts.databaseId) })
                            val missing = "qa-source-intentionally-absent"
                            val inbox = store.getFolder("inbox").apply { open() }
                            check(inbox.getMessages(false).none { it.uid == missing })
                            missing
                        }
                        else -> "07-localpart-exceeds-length-limit"
                    }
                    val ref = MessageReference(session.accountId, session.inboxFolderId, sourceUid)
                    intent.putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, ref.toIdentityString())
                }
                val host = IsolatedVisualDisplay.startActivity(intent) as MessageCompose
                val decor = host.window.decorView as ViewGroup
                val capture = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                try {
                    val subject = awaitValue("Subject") { capture.onMain { host.findViewById<EditText>(R.id.subject)?.takeIf { it.isLaidOut && decor.hasWindowFocus() } } }
                    val body = capture.onMain { host.findViewById<EditText>(R.id.message_content) }
                    capture.onMain {
                        decor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        decor.descendants.filterIsInstance<EditText>().forEach { it.isCursorVisible = false }
                    }
                    when (id) {
                        "compose-source-recovery" -> sourceRecovery(host, capture, session, subject, body)
                        "compose-recipients", "compose-draft-dialog" -> {
                            capture.onMain {
                                IsolatedVisualDisplay.beforeLocalInput(host, decor)
                                check(subject.requestFocus())
                                val longSubject = "Quarterly review, revised dates and ownership for the upcoming offline milestone ".repeat(3)
                                subject.setText(longSubject)
                                subject.setSelection(longSubject.length)
                                subject.bringPointIntoView(longSubject.length)
                            }
                            awaitValue("single-line Subject end selection") { capture.onMain {
                                subject.takeIf { it.lineCount == 1 && it.selectionStart == it.length() && it.scrollX > 0 }
                            } }
                            capture.onMain {
                                subject.setSelection(0)
                                subject.bringPointIntoView(0)
                            }
                            awaitValue("Subject selection returned to the start") { capture.onMain {
                                subject.takeIf { it.selectionStart == 0 && it.scrollX == 0 }
                            } }
                            capture.onMain {
                                subject.onEditorAction(EditorInfo.IME_ACTION_NEXT)
                                check(body.hasFocus()) { "Subject Next did not move focus to the body" }
                                body.setText("Unsent synthetic draft.")
                            }
                            if (id == "compose-recipients") {
                                capture.onMain {
                                    val expand = host.findViewById<View>(R.id.recipient_expander)
                                    click(host, decor, expand)
                                }
                                for ((fieldId, value) in listOf(R.id.to to "to@example.invalid", R.id.cc to "cc@example.invalid", R.id.bcc to "bcc@example.invalid")) {
                                    val editor = awaitValue("recipient editor") { capture.onMain {
                                        host.findViewById<RecipientSelectView>(fieldId)?.takeIf { it.isShown && it.width > 0 }
                                    } }
                                    capture.onMain {
                                        IsolatedVisualDisplay.beforeLocalInput(host, decor)
                                        check(editor.requestFocus())
                                        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
                                        try {
                                            if (fieldId == R.id.to) {
                                                check(connection.commitText("müller@example.invalid", 1))
                                                editor.performCompletion()
                                                check(editor.objects.isEmpty())
                                                check(editor.error?.toString() == host.getString(R.string.recipient_error_non_ascii))
                                                editor.setText("")
                                            }
                                            check(connection.commitText(value, 1))
                                        } finally { connection.closeConnection() }
                                        editor.performCompletion()
                                        check(editor.objects.size == 1) { "Synthetic recipient failed to tokenize" }
                                    }
                                }
                                capture.onMain { body.requestFocus() }
                            }
                            capture.captureActivity(host, id)
                            val overflow = awaitValue("more options") { capture.onMain {
                                val more = host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
                                decor.descendants.firstOrNull { shown(it) && (it.contentDescription == more || it.tooltipText == more) }
                            } }
                            capture.onMain { click(host, decor, overflow) }
                            val menu = secondary(host, capture)
                            capture.captureViewWindow(host, menu, "compose-overflow")
                            dismiss(host, menu, capture)
                            if (id == "compose-draft-dialog") {
                                capture.onMain { host.onBackPressedDispatcher.onBackPressed() }
                                val dialog = awaitValue("owned draft decision") { capture.onMain {
                                    host.supportFragmentManager.fragments.filterIsInstance<ComposerDraftDialog>()
                                        .singleOrNull { it.activity === host }?.dialog?.takeIf { decision ->
                                            val decor = decision.window?.decorView
                                            decision.isShowing && decor != null && decor.isAttachedToWindow &&
                                                decor.hasWindowFocus() && decor.display?.displayId == host.display?.displayId
                                        }
                                } }
                                capture.captureDialog(host, dialog, "compose-unsaved-draft")
                                dismiss(host, checkNotNull(dialog.window).decorView, capture)
                                check(capture.onMain { body.text.toString() == "Unsent synthetic draft." })
                            }
                        }
                        else -> {
                            val prefix = if (action == MessageCompose.ACTION_REPLY || action == MessageCompose.ACTION_REPLY_ALL) "Re:" else "Fwd:"
                            awaitValue("prefilled $prefix Subject") { capture.onMain {
                                subject.takeIf { it.text.toString().startsWith(prefix, ignoreCase = true) }
                            } }
                            if (id == "compose-attachment") {
                                val name = awaitValue("loaded forwarded attachment") { capture.onMain {
                                    host.findViewById<View>(R.id.attachment_name)?.takeIf { v ->
                                        val label = when (v) { is TextView -> v.text; is ParagraphView -> v.getText(); else -> null }
                                        v.isShown && v.width > 0 && !label.isNullOrBlank()
                                    }
                                } }
                                capture.onMain { name.requestRectangleOnScreen(Rect(0, 0, name.width, name.height), true) }
                                SystemClock.sleep(650)
                            }
                            capture.captureActivity(host, id)
                        }
                    }
                } finally {
                    closeSyntheticComposer(host, capture, session)
                }
            }
        } finally {
            try {
                awaitComposerStorageIdle()
                session.close()
            } finally {
                pm.setComponentEnabledSetting(component, initial, PackageManager.DONT_KILL_APP)
            }
        }
    }

    private fun sourceRecovery(host: MessageCompose, capture: WindowCapture, session: HomeOverviewVisualFixtures.Session,
        subject: EditText, body: EditText) {
        val decor = host.window.decorView
        val authoredSubject = "Authored subject stays"
        val authoredBody = "Authored body stays after source recovery."
        val missingRef = checkNotNull(host.intent.getStringExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE))
        val koin = GlobalContext.get()
        val store = koin.get<LocalStoreProvider>().getInstance(session.accountId)
        val inbox = store.getFolder("inbox").apply { open() }
        val drafts = store.getFolder("drafts").apply { open() }
        val outbox = store.getFolder(koin.get<OutboxFolderManager>().getOutboxFolderIdSync(session.accountId)).apply { open() }
        fun unchangedMail() {
            session.assertOwnedAccountsOnly()
            check(inbox.getMessages(false).map { it.uid }.toSet() == HomeOverviewVisualFixtures.expectedInboxMessageIds)
            check(drafts.getMessages(false).isEmpty() && outbox.getMessages(false).isEmpty() && store.pendingCommands.isEmpty())
        }
        unchangedMail()
        val failed = MessageCompose::class.java.getDeclaredField("sourceFailed").apply { isAccessible = true }
        val loader = MessageCompose::class.java.getDeclaredField("messageLoaderHelper").apply { isAccessible = true }
        fun awaitFailure(previous: Any? = null): Any = awaitValue("local missing source callback") { capture.onMain {
            IsolatedVisualDisplay.checkActivity(host)
            loader.get(host)?.takeIf { it !== previous && failed.getBoolean(host) && decor.hasWindowFocus() }
        } }
        val firstLoader = awaitFailure()
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, decor)
            subject.setText(authoredSubject)
            body.setText(authoredBody)
        }
        fun retained() = capture.onMain {
            check(subject.text.toString() == authoredSubject && body.text.toString() == authoredBody)
        }
        fun openRecovery(): NativeActionSheet {
            val clicker = HomeControlsInteractionTest()
            clicker.clickLabel(host, decor, host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description), capture)
            val overflow = secondary(host, capture)
            clicker.clickLabel(host, overflow, host.getString(R.string.save_draft_action), capture)
            return awaitValue("original source recovery sheet") { capture.onMain {
                val window = WindowInspector.getGlobalWindowViews().singleOrNull { v ->
                    v !== decor && v.hasWindowFocus() && v.isAttachedToWindow && v.context.packageName == host.packageName &&
                        v.display?.displayId == host.display?.displayId && v.findViewTreeOnBackPressedDispatcherOwner() is NativeActionSheet
                } ?: return@onMain null
                val sheet = window.findViewTreeOnBackPressedDispatcherOwner() as NativeActionSheet
                val anchor = NativeActionSheet::class.java.getDeclaredField("anchor").apply { isAccessible = true }
                check(anchor.get(sheet) === decor && sheet.window?.decorView === window)
                sheet.takeIf { it.isShowing && it.acceptsContentActions && sheet.hasCurrentWindowFocus }
            } }
        }
        val first = openRecovery()
        val window = checkNotNull(first.window).decorView as ViewGroup
        val title = host.getString(R.string.compose_source_unavailable)
        val details = host.getString(R.string.compose_source_recovery_details)
        val retry = host.getString(R.string.messageview_decrypt_retry)
        val asNew = host.getString(R.string.compose_continue_as_new)
        awaitValue("recovery explanation and both actions") { capture.onMain {
            val labels = window.descendants.filterIsInstance<ParagraphView>().filter { it.isShown }.toList()
            if (!listOf(title, details, retry, asNew).all { name -> labels.any { it.getText() == name } }) return@onMain null
            true
        } }
        capture.captureDialog(host, first, "compose-source-recovery")
        capture.onMain {
            val paragraph = window.descendants.filterIsInstance<ParagraphView>().single { it.isShown && it.getText() == details }
            val actual = Rect().also { check(paragraph.getGlobalVisibleRect(it)) }
            val bounds = Rect().also { check(window.getGlobalVisibleRect(it)) }
            val geometry = "visible=$actual window=$bounds height=${paragraph.height} baseline=${paragraph.baseline}"
            check(actual.left > bounds.left && actual.right < bounds.right) { geometry }
            check(actual.height() == paragraph.height && paragraph.baseline > 0 && paragraph.height > 2 * paragraph.baseline) { geometry }
        }
        dismiss(host, window, capture)
        retained()
        check(host.intent.getStringExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE) == missingRef)
        unchangedMail()
        val second = openRecovery()
        HomeControlsInteractionTest().clickLabel(host, checkNotNull(second.window).decorView, retry, capture)
        awaitFailure(firstLoader)
        retained()
        unchangedMail()
        val third = openRecovery()
        HomeControlsInteractionTest().clickLabel(host, checkNotNull(third.window).decorView, asNew, capture)
        awaitValue("independent unsent composition") { capture.onMain {
            true.takeIf { !third.isShowing && decor.hasWindowFocus() && host.intent.action == MessageCompose.ACTION_COMPOSE &&
                !host.intent.hasExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE) &&
                listOf(R.id.to, R.id.cc).all { host.findViewById<RecipientSelectView>(it).objects.isEmpty() } }
        } }
        retained()
        unchangedMail()
        ins.sendStatus(0, Bundle().apply { putString("emailSourceRecovery", "back,retry,continue,authored-text-retained,no-mail-write") })
    }

    @Suppress("DEPRECATION")
    private fun awaitComposerStorageIdle() {
        ins.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            }) { "Cannot remove the fixture store while a target Activity is live" }
        }
        // MessageBuilder.buildAsync posts its completed message to the main thread, which
        // enqueues SaveMessageTask on the same serial executor. Drain both stages in order.
        ins.waitForIdleSync()
        repeat(2) {
            val reached = CountDownLatch(1)
            AsyncTask.SERIAL_EXECUTOR.execute { reached.countDown() }
            check(reached.await(10, TimeUnit.SECONDS)) { "A fixture draft write is still running" }
            ins.waitForIdleSync()
        }
        // The offline DemoBackend also enqueues an upload command. Its controller runs
        // background commands in sequence; this marker follows every completed draft save.
        val pendingDraftCommands = CountDownLatch(1)
        GlobalContext.get().get<MessagingController>().putBackground("fixture draft cleanup", null) {
            pendingDraftCommands.countDown()
        }
        check(pendingDraftCommands.await(10, TimeUnit.SECONDS)) { "The fixture draft command is still running" }
        ins.waitForIdleSync()
    }

    private fun secondary(host: MessageCompose, capture: WindowCapture) = awaitValue("owned secondary window") {
        capture.onMain {
            val decor = host.window.decorView
            WindowInspector.getGlobalWindowViews().singleOrNull { v ->
                v !== decor && v.display?.displayId == decor.display?.displayId && v.context.packageName == context.packageName &&
                    v.hasWindowFocus() && shown(v)
            }
        }
    }

    private fun dismiss(host: MessageCompose, decor: View, capture: WindowCapture) {
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, decor)
            decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        awaitValue("return to composer") { capture.onMain { host.takeIf { !decor.isAttachedToWindow && it.window.decorView.hasWindowFocus() } } }
    }

    private fun click(host: MessageCompose, decor: View, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(host, decor)
        val button = generateSequence(target) { it.parent as? View }.first { it.isEnabled && it.isClickable }
        check(button.rootView === decor && shown(button) && button.performClick())
    }

    private fun shown(view: View) = view.isShown && view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(Rect())
    private fun <T : Any> awaitValue(description: String, find: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do {
            find()?.let { return it }
            SystemClock.sleep(40)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $description")
    }
}
