package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.FakeFeatureFlagProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal class GetDisplayAccountsTest {
    @Test
    fun `an empty account list emits an empty drawer with either unified folder setting`() = runTest {
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.observeAll()).thenReturn(flowOf(emptyList()))
        val getAccounts = GetDisplayAccounts(
            accountManager = accounts,
            messageCountsProvider = mock(),
            messageListRepository = mock(),
            notificationStream = mock(),
            featureFlagProvider = FakeFeatureFlagProvider(),
            avatarMapper = mock(),
        )

        for (showUnified in listOf(false, true)) {
            assertEquals(emptyList(), getAccounts(showUnified).single())
        }
    }
}
