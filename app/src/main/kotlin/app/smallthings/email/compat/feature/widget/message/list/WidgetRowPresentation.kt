package app.smallthings.email.compat.feature.widget.message.list

import org.smallthingz.ui.NativeInboxRow as Row

@JvmInline
internal value class WidgetRowPresentation private constructor(private val roles: Int) {
    val bold: Boolean get() = roles and Row.BOLD != 0
    val senderFirst: Boolean get() = roles and Row.SENDER_TITLE != 0
    val showThreadCount: Boolean get() = roles and Row.THREAD_COUNT != 0
    val showAttachment: Boolean get() = roles and Row.ATTACHMENT != 0
    val noSubject: Boolean get() = roles and Row.NO_SUBJECT != 0

    companion object {
        // Launcher bind threads can share a factory. The SDK projector has a mutable one-row cache.
        private val projector = ThreadLocal.withInitial { Row() }

        fun project(
            senderAboveSubject: Boolean,
            isRead: Boolean,
            hasAttachments: Boolean,
            threadCount: Int,
            hasSubject: Boolean,
        ): WidgetRowPresentation {
            if (!Row.isAvailable()) {
                var roles = 0
                if (senderAboveSubject) roles = roles or Row.SENDER_TITLE
                if (!isRead) roles = roles or Row.BOLD
                if (hasAttachments) roles = roles or Row.ATTACHMENT
                if (threadCount > 1) roles = roles or Row.THREAD_COUNT
                if (!hasSubject) roles = roles or Row.NO_SUBJECT
                return WidgetRowPresentation(roles)
            }
            // The widget always supports a thread badge. The projector decides whether to display it.
            var flags = Row.GROUPED
            if (senderAboveSubject) flags = flags or Row.SENDER_FIRST
            if (isRead) flags = flags or Row.READ
            if (hasAttachments) flags = flags or Row.ATTACHMENTS
            if (hasSubject) flags = flags or Row.HAS_SUBJECT
            return WidgetRowPresentation(projector.get()!!.project(flags, threadCount, 0).toInt())
        }
    }
}
