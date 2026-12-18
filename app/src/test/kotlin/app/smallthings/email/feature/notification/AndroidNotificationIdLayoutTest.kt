package app.smallthings.email.legacy.notification

import org.junit.Test

class AndroidNotificationIdLayoutTest {
    @Test fun exactLegacySignedIdsAndCancellationOrder() {
        val kinds = AccountNotificationKind.entries
        val slots = intArrayOf(1, 2, 3, 4, 5, 0, 7, 6)
        for (account in intArrayOf(Int.MIN_VALUE, -2, 0, 7, 134_217_727, Int.MAX_VALUE)) {
            val base = 3 + account * 16
            val actual = kinds.map { kind ->
                val offset = NotificationIds.offset(kind, if (kind == AccountNotificationKind.SingleMessage) 0 else null)
                NotificationIds.signedId(account, offset)
            }
            check(actual == slots.map { base + it })
            check(NotificationIds.getAllMessageNotificationIds(account) == (7..15).map { base + it } + (base + 6))
        }
    }

    @Test fun indexedAndScalarKindsKeepTheirDistinctFailures() {
        fun error(kind: AccountNotificationKind, index: Int?): String? =
            runCatching { NotificationIds.offset(kind, index) }.exceptionOrNull()?.message

        check(error(AccountNotificationKind.SingleMessage, null) == "SingleMessage notification requires an index")
        check(error(AccountNotificationKind.Sync, 0) == "Only SingleMessage notifications have an index")
        check(error(AccountNotificationKind.SingleMessage, -1) == "Invalid index: -1")
        check(error(AccountNotificationKind.SingleMessage, 9) == "Invalid index: 9")
    }
}
