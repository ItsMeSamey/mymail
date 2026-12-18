package app.smallthings.email.compat.feature.widget.unread

import android.os.Bundle
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.dsl.module
import org.koin.test.AutoCloseKoinTest
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UnreadWidgetConfigurationFragmentTest : AutoCloseKoinTest() {
    private val accountManager = mock<LegacyAccountManager>()

    @Before
    fun setUp() {
        startKoin {
            modules(module { single<LegacyAccountManager> { accountManager } })
        }
    }

    @Test
    fun missingRestoredAccountClearsAccountAndFolderSelection() {
        val removedAccount = AccountIdFactory.create()
        val saved = Bundle().apply {
            putString(ACCOUNT_KEY, removedAccount.toString())
            putBoolean(FOLDER_COUNT_KEY, true)
            putLong(FOLDER_ID_KEY, 42L)
            putString(FOLDER_NAME_KEY, "Removed folder")
        }
        val fragment = UnreadWidgetConfigurationFragment.create(appWidgetId = 7)

        fragment.restoreInstanceState(saved)
        val restored = Bundle().also(fragment::onSaveInstanceState)

        verify(accountManager).findById(removedAccount)
        assertNull(restored.getString(ACCOUNT_KEY))
        assertFalse(restored.getBoolean(FOLDER_COUNT_KEY))
        assertFalse(restored.containsKey(FOLDER_ID_KEY))
        assertNull(restored.getString(FOLDER_NAME_KEY))
    }

    private companion object {
        const val ACCOUNT_KEY = "app.smallthings.email.legacy.widget.unread.selectedAccountUuid"
        const val FOLDER_COUNT_KEY = "app.smallthings.email.widget.unread.folderCountEnabled"
        const val FOLDER_ID_KEY = "app.smallthings.email.legacy.widget.unread.selectedFolderId"
        const val FOLDER_NAME_KEY = "app.smallthings.email.legacy.widget.unread.selectedFolderDisplayName"
    }
}
