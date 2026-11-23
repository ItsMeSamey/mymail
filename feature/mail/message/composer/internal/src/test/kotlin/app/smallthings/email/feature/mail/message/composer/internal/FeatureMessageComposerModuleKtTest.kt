package app.smallthings.email.feature.mail.message.composer.internal

import app.smallthings.email.core.ui.theme.api.ThemeManager
import org.junit.Test
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.KoinTest
import org.koin.test.verify.verify

class FeatureMessageComposerModuleKtTest : KoinTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        featureMessageComposerModule.verify(
            extraTypes = listOf(
                ThemeManager::class,
            ),
        )
    }
}
