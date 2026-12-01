package app.smallthings.email.feature.account.settings.impl

import kotlin.test.Test
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.feature.account.AccountCapabilities
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.featureAccountSettingsModule
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.verify

internal class AccountSettingsModuleKtTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should hava a valid di module`() {
        featureAccountSettingsModule.verify(
            extraTypes = listOf(
                AccountId::class,
                AccountCapabilities::class,
                AccountMailSyncScheduler::class,
                LegacyAccountRepository::class,
                GeneralSettingsContract.State::class,
                Logger::class,
                StringsResourceManager::class,
            ),
        )
    }
}
