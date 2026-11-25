package app.smallthings.email.visual

import android.app.Activity
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.MessageSearchActivity
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListViewItem
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeTopBarAction
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class MailListRecoveryTest {
    @Test
    fun rendersUnsyncedFolderThenSyncedEmptyState() = MailBehaviorFixture.run("home-empty-sync-recovery") {
        requireOfflineRecoveryFixture(context)
        val koin = GlobalContext.get()
        val storeProvider = koin.get<LocalStoreProvider>()
        val store = storeProvider.getInstance(second)
        val inboxId = requireNotNull(manager.findById(second)).inboxFolderId!!
        val archiveId = store.getFolder("archive").also { it.open() }.databaseId
        val neverSynced = string("message_list_not_synced")
        val syncHint = string("message_list_not_synced_hint")

        fun open(folderId: Long) = launch(MessageHomeActivity.intentDisplaySearch(
            context,
            LocalMessageSearch().apply {
                addAccountId(second)
                addAllowedFolder(folderId)
            },
            noThreading = false,
            newTask = true,
            clearTop = false,
        ))

        fun awaitNoPaginationFooter(host: Activity) {
            until("laid-out empty folder without pagination footer") {
                capture.onMain {
                    val list = host.findViewById<RecyclerView>(res("message_list")) ?: return@onMain false
                    val adapter = list.adapter as? MessageListAdapter ?: return@onMain false
                    list.isLaidOut && !list.hasPendingAdapterUpdates() &&
                        adapter.viewItems.none { it is MessageListViewItem.Footer } &&
                        list.findViewById<View>(res("main_text")) == null
                }
            }
        }

        check(store.getFolder(inboxId).also { it.open() }.let { it.messages.isEmpty() && it.lastChecked == 0L })
        val inboxHost = open(inboxId)
        try {
            awaitEmpty(inboxHost, neverSynced, syncHint)
            awaitNoPaginationFooter(inboxHost)
            capture.captureActivity(inboxHost, "home-inbox-not-synced")
        } finally {
            finish(inboxHost)
        }

        val initialArchive = store.getFolder(archiveId).also { it.open() }
        check(initialArchive.messages.isEmpty() && initialArchive.lastChecked == 0L && !initialArchive.isLocalOnly)
        val archiveHost = open(archiveId)
        try {
            awaitEmpty(archiveHost, neverSynced, syncHint)
            awaitNoPaginationFooter(archiveHost)
            val outboxManager = koin.get<OutboxFolderManager>()
            for (accountId in listOf(first.accountId, second)) {
                val outbox = storeProvider.getInstance(accountId)
                    .getFolder(outboxManager.getOutboxFolderIdSync(accountId)).also { it.open() }
                check(outbox.messages.isEmpty())
            }
            pullToRefresh(archiveHost)
            awaitEmpty(archiveHost, string("message_list_empty"), null)
            awaitNoPaginationFooter(archiveHost)
            check(store.getFolder(archiveId).also { it.open() }.let { it.messages.isEmpty() && it.lastChecked > 0L })
            capture.captureActivity(archiveHost, "home-archive-synced-empty")
            check(store.getFolder(inboxId).also { it.open() }.messages.isEmpty())
        } finally {
            finish(archiveHost)
        }
    }

    @Test
    fun emptySearchReturnsToMailbox() = MailBehaviorFixture.run("home-search-empty-recovery") {
        requireOfflineRecoveryFixture(context)
        val host = launch(homeIntent) as MessageHomeActivity
        var results: MessageSearchActivity? = null
        var submitted = false
        fun resumedSearch() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MessageSearchActivity>().singleOrNull()
        try {
            val knownSubject = HomeOverviewVisualFixtures.expectedTextFragments.first()
            awaitMessage(host, knownSubject)
            val root = host.window.decorView as ViewGroup
            tap(host, root) {
                root.descendants.filterIsInstance<NativeTopBarAction>().singleOrNull { button ->
                    errorRecoveryVisible(button) &&
                        button.descendants.any { it.contentDescription?.toString() == string("search_action") }
                }?.accessibilityAction?.takeIf { it.isClickable }
            }
            lateinit var field: EditText
            until("focused native Search editor") {
                capture.onMain {
                    val editor = root.descendants.filterIsInstance<EditText>()
                        .singleOrNull { errorRecoveryVisible(it) && it.hasFocus() }
                    if (editor == null) return@onMain false
                    field = editor
                    true
                }
            }
            capture.onMain {
                withRecoveryEditor(host, field) { input, editor ->
                    check(editor.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH)
                    check(input.commitText("zzzzsyntheticnomatch271828", 1))
                    submitted = true
                    check(input.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
                }
            }
            until("same-task owned search results") {
                capture.onMain {
                    val child = resumedSearch() ?: return@onMain false
                    IsolatedVisualDisplay.checkChild(host, child, MessageSearchActivity::class.java.name)
                    results = child
                    child.window.decorView.hasWindowFocus()
                }
            }
            val child = requireNotNull(results)
            awaitEmpty(child, string("message_list_empty_search"), null)
            capture.captureActivity(child, "home-search-no-results")
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(child, child.window.decorView)
                child.onBackPressedDispatcher.onBackPressed()
            }
            until("Back returned to owned mailbox") {
                capture.onMain { child.isDestroyed && root.hasWindowFocus() }
            }
            awaitMessage(host, knownSubject)
            check(capture.onMain { !host.findViewById<View>(res("message_list_empty")).isShown })
        } finally {
            if (submitted && results == null) {
                instrumentation.waitForIdleSync()
                results = capture.onMain {
                    resumedSearch()?.also { IsolatedVisualDisplay.checkChild(host, it, MessageSearchActivity::class.java.name) }
                }
            }
            results?.let { if (!capture.onMain { it.isDestroyed }) finish(it) }
            finish(host)
        }
    }

    @Test
    fun localQueryFailureRetriesAndRestoresMessages() = MailBehaviorFixture.run("home-local-query-error-retry") {
        requireOfflineRecoveryFixture(context)
        val koin = GlobalContext.get()
        val real = koin.get<MessageListRepository>()
        val failures = AtomicInteger()
        val recovered = AtomicInteger()
        val owned = first.accountId
        val scoped = object : MessageListRepository by real {
            private fun beforeQuery(account: AccountId) {
                if (account == owned) {
                    if (failures.compareAndSet(0, 1)) throw MessagingException("Owned synthetic local list failure")
                    recovered.incrementAndGet()
                }
            }

            override fun <T> getMessages(
                accountId: AccountId,
                selection: String,
                selectionArgs: Array<String>,
                sortOrder: String,
                messageMapper: MessageMapper<T>,
            ): List<T> {
                beforeQuery(accountId)
                return real.getMessages(accountId, selection, selectionArgs, sortOrder, messageMapper)
            }

            override fun <T> getThreadedMessages(
                accountId: AccountId,
                selection: String,
                selectionArgs: Array<String>,
                sortOrder: String,
                messageMapper: MessageMapper<T>,
            ): List<T> {
                beforeQuery(accountId)
                return real.getThreadedMessages(accountId, selection, selectionArgs, sortOrder, messageMapper)
            }
        }
        capture.onMain { koin.declare<MessageListRepository>(scoped, allowOverride = true) }
        try {
            val host = launch(homeIntent)
            try {
                val root = host.window.decorView
                val failText = string("message_list_load_error")
                fun errorView() = host.findViewById<View>(res("message_list_load_error"))
                fun retryButton() = host.findViewById<View>(res("message_list_retry"))
                until("local query error and Retry appear without empty feedback") {
                    capture.onMain {
                        root.hasWindowFocus() && errorView()?.let {
                            errorRecoveryVisible(it) && errorRecoveryText(it) == failText
                        } == true && retryButton()?.let {
                            val node = it.createAccessibilityNodeInfo()
                            errorRecoveryVisible(it) && node.isEnabled && node.isClickable && node.isFocusable
                        } == true && errorRecoveryLabel(root, string("message_list_empty")) == null &&
                            errorRecoveryLabel(root, string("message_list_empty_search")) == null
                    }
                }
                capture.captureActivity(host, "home-local-query-error")
                check(failures.get() == 1 && recovered.get() == 0)
                tap(host, root) { retryButton() }
                awaitMessage(host, HomeOverviewVisualFixtures.expectedTextFragments.first())
                check(capture.onMain { errorView()?.isShown == false && retryButton()?.isShown == false })
                check(recovered.get() > 0)
                capture.captureActivity(host, "home-local-query-recovered")
            } finally {
                finish(host)
            }
        } finally {
            capture.onMain {
                val replacement = koin.get<MessageListRepository>()
                koin.declare<MessageListRepository>(real, allowOverride = true)
                check(replacement === scoped)
            }
        }
    }

    private fun MailBehaviorFixture.awaitEmpty(host: Activity, message: String, hint: String?) {
        until("rendered empty mailbox state " + message) {
            capture.onMain {
                val root = host.window.decorView
                val status = host.findViewById<TextView>(res("message_list_empty_message"))
                val detail = host.findViewById<TextView>(res("message_list_empty_hint"))
                root.hasWindowFocus() && status?.let { it.text.toString() == message && errorRecoveryVisible(it) } == true &&
                    if (hint == null) detail?.isShown == false
                    else detail?.let { it.text.toString() == hint && errorRecoveryVisible(it) } == true
            }
        }
    }

    private fun MailBehaviorFixture.awaitMessage(host: Activity, subject: String) {
        until("owned synthetic message row") {
            capture.onMain {
                val root = host.window.decorView
                root.hasWindowFocus() && (root as ViewGroup).descendants.any {
                    errorRecoveryVisible(it) && (errorRecoveryText(it)?.contains(subject) == true ||
                        it.contentDescription?.toString()?.contains(subject) == true)
                }
            }
        }
    }

    private fun MailBehaviorFixture.pullToRefresh(host: Activity) {
        val root = host.window.decorView
        val coordinates = capture.onMain {
            val refresh = host.findViewById<View>(res("swiperefresh"))
            check(refresh.isEnabled && refresh.getGlobalVisibleRect(Rect()))
            val origin = IntArray(2).also(root::getLocationInWindow)
            val at = IntArray(2).also(refresh::getLocationInWindow)
            floatArrayOf(at[0] - origin[0] + refresh.width / 2f, at[1] - origin[1] + refresh.height * .2f,
                refresh.height * .45f)
        }
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, fraction: Float) = capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, root)
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, coordinates[0],
                coordinates[1] + coordinates[2] * fraction, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(root.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        dispatch(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..8) {
            SystemClock.sleep(16)
            dispatch(MotionEvent.ACTION_MOVE, step / 8f)
        }
        dispatch(MotionEvent.ACTION_UP, 1f)
    }
}
