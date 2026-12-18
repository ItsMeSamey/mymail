package app.smallthings.email.feature.mail.message.list.internal

import kotlin.test.Test
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.KoinTest
import org.koin.test.verify.definition
import org.koin.test.verify.verify

class FeatureMessageListModuleKtTest : KoinTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        featureMessageListModule.verify(
            extraTypes = listOf(
                Logger::class,
                StringsResourceManager::class,
                GeneralSettingsManager::class,
            ),
            injections = listOf(
                definition<SetupArchiveFolderDialogContract.ViewModel>(SetupArchiveFolderDialogContract.State::class),
            ),
        )
    }
}
