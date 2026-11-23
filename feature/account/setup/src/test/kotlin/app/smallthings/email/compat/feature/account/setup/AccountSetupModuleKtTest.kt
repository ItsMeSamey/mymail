package app.smallthings.email.compat.feature.account.setup

import android.content.Context
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import org.junit.Test
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.KoinTest
import org.koin.test.verify.verify

class AccountSetupModuleKtTest : KoinTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        featureAccountSetupModule.verify(
            extraTypes = listOf(
                AccountCommonExternalContract.AccountStateLoader::class,
                AccountAutoDiscoveryContract.State::class,
                AccountOAuthContract.State::class,
                ServerValidationContract.State::class,
                IncomingServerSettingsContract.State::class,
                OutgoingServerSettingsContract.State::class,
                DisplayOptionsContract.State::class,
                SyncOptionsContract.State::class,
                AccountState::class,
                ServerCertificateErrorContract.State::class,
                AuthStateStorage::class,
                Context::class,
                Boolean::class,
                Class.forName("net.openid.appauth.AppAuthConfiguration").kotlin,
                InteractionMode::class,
                SpecialFoldersContract.State::class,
                CreateAccountContract.State::class,
                AccountSetupExternalContract.AccountOwnerNameProvider::class,
            ),
        )
    }
}
