package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.legacy.LegacyMail

/** Android wire adapter. SortType order matches SortField::ANDROID_FIELDS. */
internal object InboxSort {
    private external fun change(current: Int, ascending: Boolean, requested: Int, saved: Int): Int

    @JvmInline
    value class Decision(val bits: Int) {
        val field get() = SortType.entries[bits and 7]
        val ascending get() = bits and 8 != 0
        val dateAscending get() = bits and 16 != 0
    }

    fun choose(current: SortType, ascending: Boolean, requested: SortType?, account: LegacyAccount?): Decision {
        var saved = 0
        for (field in SortType.entries) {
            if (account?.isSortAscending(field) ?: LegacyMail.isSortAscending(field)) {
                saved = saved or (1 shl field.ordinal)
            }
        }
        MailNativeLibrary.load()
        val result = change(current.ordinal, ascending, requested?.ordinal ?: -1, saved)
        check(result >= 0)
        return Decision(result)
    }
}
