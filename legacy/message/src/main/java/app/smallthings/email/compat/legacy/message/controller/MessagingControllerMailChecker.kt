package app.smallthings.email.compat.legacy.message.controller

import app.smallthings.email.feature.account.AccountId

interface MessagingControllerMailChecker {
    fun checkMail(
        accountId: AccountId?,
        ignoreLastCheckedTime: Boolean,
        useManualWakeLock: Boolean,
        notify: Boolean,
        listener: MessagingListener?,
    )
}
