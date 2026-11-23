package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

class NotificationOperationsTest {
    private val firstAccount = createAccount(inboxFolderId = 10, spamFolderId = 12)
    private val secondAccount = createAccount(inboxFolderId = 20, spamFolderId = null)
    private val accountWithoutInbox = createAccount(inboxFolderId = null, spamFolderId = 32)

    private val selectors = mutableMapOf<AccountId, (List<MessageReference>) -> List<MessageReference>>()
    private val notificationController = mock<NotificationController> {
        on { clearNewMailNotifications(any(), any<(List<MessageReference>) -> List<MessageReference>>()) } doAnswer {
            selectors[it.getArgument(0)] = it.getArgument(1)
        }
    }

    private val testSubject = NotificationOperations(
        notificationController = notificationController,
        accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount, accountWithoutInbox)),
        outboxFolderManager = FakeOutboxFolderManager(),
    )

    @Test
    fun `clearing the unified inbox should clear notifications of each account's inbox only`() {
        // Act
        testSubject.clearNotifications(LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX))

        // Assert
        assertThat(selectors.keys).isEqualTo(setOf(firstAccount.id, secondAccount.id))
        val firstAccountMessages = listOf(firstAccount.message(folderId = 10), firstAccount.message(folderId = 11))
        assertThat(selectors.getValue(firstAccount.id)(firstAccountMessages))
            .containsExactly(firstAccount.message(folderId = 10))
        val secondAccountMessages = listOf(secondAccount.message(folderId = 10), secondAccount.message(folderId = 20))
        assertThat(selectors.getValue(secondAccount.id)(secondAccountMessages))
            .containsExactly(secondAccount.message(folderId = 20))
    }

    @Test
    fun `clearing a unified folder should clear notifications of each account's folder with that role only`() {
        // Act
        testSubject.clearNotifications(LocalMessageSearch.createUnifiedSearch(FolderRole.SPAM))

        // Assert
        assertThat(selectors.keys).isEqualTo(setOf(firstAccount.id, accountWithoutInbox.id))
        val firstAccountMessages = listOf(firstAccount.message(folderId = 10), firstAccount.message(folderId = 12))
        assertThat(selectors.getValue(firstAccount.id)(firstAccountMessages))
            .containsExactly(firstAccount.message(folderId = 12))
        val otherAccountMessages = listOf(accountWithoutInbox.message(folderId = 32))
        assertThat(selectors.getValue(accountWithoutInbox.id)(otherAccountMessages))
            .containsExactly(accountWithoutInbox.message(folderId = 32))
    }

    private fun createAccount(inboxFolderId: Long?, spamFolderId: Long?) =
        FakeLegacyAccount.create(id = AccountIdFactory.create())
            .copy(inboxFolderId = inboxFolderId, spamFolderId = spamFolderId)

    private fun LegacyAccount.message(folderId: Long) = MessageReference(id, folderId, uid = "uid-$folderId")
}
