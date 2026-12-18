package app.smallthings.email.legacy.notification

import app.smallthings.email.backend.MailNativeLibrary

internal object NotificationIds {
    const val PUSH_NOTIFICATION_ID = 1
    const val BACKGROUND_WORK_NOTIFICATION_ID = 2

    // Set once for the process, never crossing JNI for a notification or account number.
    private val layout: IntArray by lazy {
        MailNativeLibrary.load()
        layoutV1().also { check(it.size == 3 + AccountNotificationKind.entries.size) }
    }

    val maxActive: Int get() = layout[2]

    /** Validate before looking up (or remembering) an account number. */
    fun offset(kind: AccountNotificationKind, index: Int?): Int {
        val packet = layout
        val rule = packet[3 + kind.ordinal]
        if (rule >= 0) {
            require(index == null) { "Only SingleMessage notifications have an index" }
            return rule
        }
        val slot = requireNotNull(index) { "SingleMessage notification requires an index" }
        require(slot in 0 until packet[2]) { "Invalid index: $slot" }
        return rule.inv() + slot
    }

    fun signedId(accountNumber: Int, offset: Int): Int {
        val packet = layout
        return packet[0] + accountNumber * packet[1] + offset
    }

    fun getNewMailSummaryNotificationId(accountNumber: Int): Int =
        signedId(accountNumber, offset(AccountNotificationKind.NewMailSummary, null))

    fun getAllMessageNotificationIds(accountNumber: Int): List<Int> {
        val start = signedId(accountNumber, offset(AccountNotificationKind.SingleMessage, 0))
        val summary = getNewMailSummaryNotificationId(accountNumber)
        val active = maxActive
        return List(active + 1) { if (it < active) start + it else summary }
    }

    private external fun layoutV1(): IntArray
}
