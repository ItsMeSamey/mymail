package app.smallthings.email.core.android.account.fake

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.account.fake.FakeAccountManager

/**
 * In-memory [LegacyAccountManager] for tests. See [FakeAccountManager].
 */
open class FakeLegacyAccountManager(
    initialAccounts: List<LegacyAccount> = emptyList(),
) : FakeAccountManager<LegacyAccount>(initialAccounts), LegacyAccountManager
