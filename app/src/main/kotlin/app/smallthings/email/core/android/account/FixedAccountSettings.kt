package app.smallthings.email.core.android.account

import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_FORMAT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_FORMAT_AUTO
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_READ_RECEIPT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTED_TEXT_SHOWN
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_PREFIX
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_REPLY_AFTER_QUOTE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_STRIP_SIGNATURE

internal object FixedAccountSettings {
    const val ALL_MESSAGES = 0
    const val ALL_DATES = -1
    // Upstream Thunderbird for Android account default.
    const val IDLE_REFRESH_MINUTES = 24
    val DELETE_POLICY = DeletePolicy.ON_DELETE

    private const val SHOW_CC_BCC = false
    private const val MARK_READ_WHEN_DELETED = true
    private const val NOTIFY_CONTACTS_ONLY = false
    private const val IGNORE_CHAT = false
    private const val NOTIFY_SYNC = false

    fun applyTo(account: LegacyAccount): LegacyAccount = account.copy(
        displayCount = ALL_MESSAGES,
        maximumPolledMessageAge = ALL_DATES,
        maximumAutoDownloadMessageSize = DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE,
        idleRefreshMinutes = IDLE_REFRESH_MINUTES,
        deletePolicy = DELETE_POLICY,
        isMarkMessageAsReadOnDelete = MARK_READ_WHEN_DELETED,
        messageFormat = DEFAULT_MESSAGE_FORMAT,
        isMessageFormatAuto = DEFAULT_MESSAGE_FORMAT_AUTO,
        isMessageReadReceipt = DEFAULT_MESSAGE_READ_RECEIPT,
        isDefaultQuotedTextShown = DEFAULT_QUOTED_TEXT_SHOWN,
        quotePrefix = DEFAULT_QUOTE_PREFIX,
        isReplyAfterQuote = DEFAULT_REPLY_AFTER_QUOTE,
        isStripSignature = DEFAULT_STRIP_SIGNATURE,
        isAlwaysShowCcBcc = SHOW_CC_BCC,
        isNotifyContactsMailOnly = NOTIFY_CONTACTS_ONLY,
        isIgnoreChatMessages = IGNORE_CHAT,
        isNotifySync = NOTIFY_SYNC,
    )

    val storageValues: Map<String, String> = mapOf(
        "displayCount" to ALL_MESSAGES.toString(),
        "maximumPolledMessageAge" to ALL_DATES.toString(),
        "maximumAutoDownloadMessageSize" to DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE.toString(),
        "idleRefreshMinutes" to IDLE_REFRESH_MINUTES.toString(),
        "deletePolicy" to DELETE_POLICY.setting.toString(),
        "markMessageAsReadOnDelete" to MARK_READ_WHEN_DELETED.toString(),
        "messageFormat" to DEFAULT_MESSAGE_FORMAT.name,
        "messageReadReceipt" to DEFAULT_MESSAGE_READ_RECEIPT.toString(),
        "defaultQuotedTextShown" to DEFAULT_QUOTED_TEXT_SHOWN.toString(),
        "quotePrefix" to DEFAULT_QUOTE_PREFIX,
        "replyAfterQuote" to DEFAULT_REPLY_AFTER_QUOTE.toString(),
        "stripSignature" to DEFAULT_STRIP_SIGNATURE.toString(),
        "alwaysShowCcBcc" to SHOW_CC_BCC.toString(),
        "notifyContactsMailOnly" to NOTIFY_CONTACTS_ONLY.toString(),
        "ignoreChatMessages" to IGNORE_CHAT.toString(),
        "notifyMailCheck" to NOTIFY_SYNC.toString(),
    )
}
