package app.smallthings.email.compat.feature.account.edit

import android.content.Context
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract
import app.smallthings.email.feature.account.AccountId
import org.junit.Test
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.KoinTest
import org.koin.test.verify.verify

class AccountEditModuleKtTest : KoinTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        featureAccountEditModule.verify(
            extraTypes = listOf(
                AccountId::class,
                Context::class,
                AccountState::class,
                Class.forName("net.openid.appauth.AppAuthConfiguration").kotlin,
                ServerValidationContract.State::class,
                ServerCertificateErrorContract.State::class,
                IncomingServerSettingsContract.State::class,
                OutgoingServerSettingsContract.State::class,
                SaveServerSettingsContract.State::class,
                AccountCommonExternalContract.AccountStateLoader::class,
                AccountEditExternalContract.AccountServerSettingsUpdater::class,
                InteractionMode::class,
            ),
        )
    }
}
