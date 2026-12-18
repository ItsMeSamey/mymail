package app.smallthings.email.core.android.account

import app.smallthings.email.legacy.preferences.BackupPolicy

internal object FixedAccountSettings {
    const val ALL_MESSAGES = 0
    val storageValues: Map<String, String> get() = BackupPolicy.account
    private val size = storageValues.getValue("maximumAutoDownloadMessageSize").toInt()
    private val idle = storageValues.getValue("idleRefreshMinutes").toInt()
    val DELETE_POLICY = DeletePolicy.fromInt(storageValues.getValue("deletePolicy").toInt())
    private val mark = storageValues.getValue("markMessageAsReadOnDelete").toBooleanStrict()
    private val format = MessageFormat.valueOf(storageValues.getValue("messageFormat"))
    private val sync = storageValues.getValue("notifyMailCheck").toBooleanStrict()

    fun applyTo(account: LegacyAccount): LegacyAccount = account.copy(
        maximumAutoDownloadMessageSize = size,
        idleRefreshMinutes = idle,
        deletePolicy = DELETE_POLICY,
        isMarkMessageAsReadOnDelete = mark,
        messageFormat = format,
        isMessageFormatAuto = AccountPreferences.flag("messageFormatAuto"),
        isNotifySync = sync,
    )
}
