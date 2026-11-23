package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import assertk.assertThat
import assertk.assertions.isTrue
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Test

class SaveIncomingServerSettingsViewModelTest {

    @Test
    fun `should set is incoming to true`() {
        val testSubject = SaveIncomingServerSettingsViewModel(
            accountId = AccountIdFactory.create(),
            saveServerSettings = { _, _ -> },
        )

        assertThat(testSubject.isIncoming).isTrue()
    }
}
