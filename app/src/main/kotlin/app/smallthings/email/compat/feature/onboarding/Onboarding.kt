package app.smallthings.email.compat.feature.onboarding

import app.smallthings.email.backend.MailNativeLibrary

// V1 wire order: native/mail-backend/src/account_setup/onboarding.rs.
internal enum class Onboarding {
    Start, NewAccount, Import, Configured, Resume,
    AllowContacts, AllowNotifications, Next, Checked, ContactsResult, NotificationsResult, Footer;

    private external fun transitionV1(input: Int, a: Int, b: Int, flag: Boolean): Int

    operator fun invoke(a: Int = 0, b: Int = 0, flag: Boolean = false): Int =
        transitionV1(ordinal, a, b, flag).also { check(it >= 0) { "Unexpected case" } }

    companion object {
        init { MailNativeLibrary.load() }
    }
}
