package app.smallthings.email.visual

import android.app.Dialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentFactory
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.LocalDateTime
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

/** Actual production notification DialogFragment fed only an isolated in-memory fixture stream. */
internal object NotificationVisualFixtures {
    val ids = setOf("notification-content")

    fun create(host: FragmentActivity, id: String): View {
        requireMainThread()
        require(id in ids)
        return FixtureHost(host)
    }

    fun showDialog(anchor: View, id: String): Dialog? {
        requireMainThread()
        if (id !in ids) return null
        fun find(view: View): FixtureHost? {
            if (view is FixtureHost) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return checkNotNull(find(anchor)).open()
    }

    private class FixtureHost(private val owner: FragmentActivity) : View(owner), AutoCloseable {
        private val koin = GlobalContext.get()
        private val originalStream = koin.get<InAppNotificationStream>()
        private val fixtureStream = object : InAppNotificationStream {
            override val notifications = MutableStateFlow<Set<InAppNotification>>(setOf(CaptureNotice()))
        }
        private var dialogFragment: DialogFragment? = null
        private var showRequested = false
        private var closed = false

        init {
            requireMainThread()
            check(owner.supportFragmentManager.findFragmentByTag(DIALOG_TAG) == null) {
                "Capture host already contains a notification dialog."
            }
            try {
                koin.declare<InAppNotificationStream>(fixtureStream, allowOverride = true)
            } catch (failure: Throwable) {
                try {
                    koin.declare<InAppNotificationStream>(originalStream, allowOverride = true)
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }

        fun open(): Dialog? {
            requireMainThread()
            check(!closed)
            if (!isAttachedToWindow) return null
            check(koin.get<InAppNotificationStream>() === fixtureStream)
            val manager = owner.supportFragmentManager
            if (!showRequested) {
                check(!manager.isStateSaved)
                check(manager.findFragmentByTag(DIALOG_TAG) == null)
                showRequested = true
                koin.get<ErrorNotificationsDialogFragmentFactory>().show(manager)
            }
            manager.executePendingTransactions()
            dialogFragment = manager.findFragmentByTag(DIALOG_TAG) as? DialogFragment
            val dialog = dialogFragment?.dialog ?: return null
            // STARTED stream collection and native card layout can follow Dialog creation.
            return dialog.takeIf(::hasSyntheticContent)
        }

        override fun close() {
            requireMainThread()
            if (closed) return
            closed = true
            var failure: Throwable? = null
            fun attempt(block: () -> Unit) {
                try { block() } catch (error: Throwable) {
                    if (failure == null) failure = error else failure!!.addSuppressed(error)
                }
            }
            val manager = owner.supportFragmentManager
            // Recover our fragment even when opening failed before its handle was assigned.
            if (showRequested) {
                attempt { manager.executePendingTransactions() }
                attempt {
                    val fragment = dialogFragment ?: manager.findFragmentByTag(DIALOG_TAG) as? DialogFragment
                    if (fragment?.isAdded == true) fragment.dismissAllowingStateLoss()
                }
                attempt { manager.executePendingTransactions() }
            }
            attempt {
                check(koin.get<InAppNotificationStream>() === fixtureStream) {
                    "Fixture notification stream ownership changed."
                }
            }
            // Always restore the original binding, even when dismissal/ownership checks fail.
            attempt { koin.declare<InAppNotificationStream>(originalStream, allowOverride = true) }
            dialogFragment = null
            failure?.let { throw it }
        }
    }

    private fun hasSyntheticContent(dialog: Dialog): Boolean {
        val root = dialog.window?.decorView ?: return false
        if (!dialog.isShowing || !root.isAttachedToWindow || root.width <= 0 || root.height <= 0 ||
            root.isLayoutRequested
        ) return false
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                yieldAll(descendants(view.getChildAt(index)))
            }
        }
        val labels = descendants(root).filterIsInstance<ParagraphView>()
            .filter { it.isShown && it.width > 0 && it.height > 0 && !it.isLayoutRequested }
            .map { it.getText() }.toSet()
        return NOTICE_TITLE in labels && NOTICE_BODY in labels
    }

    private fun requireMainThread() = check(Looper.myLooper() == Looper.getMainLooper())
    private const val DIALOG_TAG = "ErrorNotificationsDialogFragment"
    private const val NOTICE_TITLE = "Authentication failed"
    private val NOTICE_BODY = "Synthetic detailed message. ".repeat(6).trimEnd()

    private class CaptureNotice : AppNotification(), InAppNotification {
        override val accountId: AccountId? = null
        override val title = NOTICE_TITLE
        override val contentText = NOTICE_BODY
        override val accessibilityText = title
        override val severity = NotificationSeverity.Critical
        override val icon = NotificationIcon(inAppNotificationIcon = android.R.drawable.ic_dialog_info)
        override val inAppNotificationStyle = InAppNotificationStyle.BannerInlineNotification
        override val actions: Set<NotificationAction> = linkedSetOf(
            NotificationAction.CustomAction("Retry"),
            NotificationAction.ViewSupportArticle("https://example.invalid/capture"),
        )
        override val createdAt = LocalDateTime.parse("2026-01-01T00:00:00")
    }
}
