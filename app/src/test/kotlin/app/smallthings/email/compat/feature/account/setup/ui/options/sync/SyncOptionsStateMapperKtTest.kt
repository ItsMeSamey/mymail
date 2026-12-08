package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailCheckFrequency
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class SyncOptionsStateMapperKtTest {

    @Test
    fun `should map state to account options`() {
        val state = SyncOptionsContract.State(
            checkFrequency = EmailCheckFrequency.EVERY_2_HOURS,
            showNotification = true,
        )

        val result = state.toAccountSyncOptions()

        assertThat(result).isEqualTo(
            AccountSyncOptions(
                checkFrequencyInMinutes = 120,
                showNotification = true,
            ),
        )
    }
}
