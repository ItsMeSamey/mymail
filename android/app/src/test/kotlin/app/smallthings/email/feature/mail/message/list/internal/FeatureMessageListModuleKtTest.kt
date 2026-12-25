package app.smallthings.email.feature.mail.message.list.internal

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccount
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccountManager
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlin.test.BeforeTest
import kotlin.test.Test
import net.thunderbird.components.core.logging.Logger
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

class LocalDeleteOperationDeciderTest {

    private val accountId = AccountIdFactory.create()
    private val accountManager = FakeLegacyAccountManager(mutableListOf())
    private val localDeleteOperationDecider = DefaultLocalDeleteOperationDecider(accountManager)

    @BeforeTest
    fun setup() {
        accountManager.findAll().forEach { accountManager.remove(it.id) }
    }

    @Test
    fun `delete message from trash folder`() {
        val account = createAccount(trashFolderId = TRASH_FOLDER_ID, spamFolderId = SPAM_FOLDER_ID)
        accountManager.replace(account)

        val result = localDeleteOperationDecider.isDeleteImmediately(accountId, TRASH_FOLDER_ID)

        assertThat(result).isTrue()
    }

    @Test
    fun `delete message from spam folder`() {
        val account = createAccount(trashFolderId = TRASH_FOLDER_ID, spamFolderId = SPAM_FOLDER_ID)
        accountManager.replace(account)

        val result = localDeleteOperationDecider.isDeleteImmediately(accountId, SPAM_FOLDER_ID)

        assertThat(result).isTrue()
    }

    @Test
    fun `delete message from regular folder`() {
        val account = createAccount(trashFolderId = TRASH_FOLDER_ID, spamFolderId = SPAM_FOLDER_ID)
        accountManager.replace(account)

        val result = localDeleteOperationDecider.isDeleteImmediately(accountId, REGULAR_FOLDER_ID)

        assertThat(result).isFalse()
    }

    @Test
    fun `delete message from regular folder without trash folder configured`() {
        val account = createAccount(trashFolderId = null, spamFolderId = SPAM_FOLDER_ID)
        accountManager.replace(account)

        val result = localDeleteOperationDecider.isDeleteImmediately(accountId, REGULAR_FOLDER_ID)

        assertThat(result).isTrue()
    }

    private fun createAccount(trashFolderId: Long?, spamFolderId: Long?): LegacyAccount {
        return FakeLegacyAccount(id = accountId).copy(
            trashFolderId = trashFolderId,
            spamFolderId = spamFolderId,
        )
    }

    companion object {
        private const val REGULAR_FOLDER_ID = 1L
        private const val SPAM_FOLDER_ID = 2L
        private const val TRASH_FOLDER_ID = 3L
    }
}
