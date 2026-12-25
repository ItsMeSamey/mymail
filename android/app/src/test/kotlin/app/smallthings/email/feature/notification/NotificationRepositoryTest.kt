package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.FakePlatformConfigProvider
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.NotificationMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.stubbing
import org.mockito.kotlin.verify

private const val FOLDER_ID = 42L
private const val OTHER_EMAIL = "other@example.com"

class NotificationRepositoryTest {
    private val account = FakeLegacyAccount.ACCOUNT
    private val accountId = account.id
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val notificationMessageProvider = FakeNotificationMessageProvider()
    private val notificationStoreProvider = FakeNotificationStoreProvider()
    private val notificationStore = notificationStoreProvider.getNotificationStore(accountId)
    private val notificationContentCreator = mock<NotificationContentCreator>()

    private val testSubject = NotificationRepository(
        notificationStoreProvider = notificationStoreProvider,
        notificationMessageProvider = notificationMessageProvider,
        notificationContentCreator = notificationContentCreator,
        generalSettingsManager = FakeGeneralSettingsManager(
            GeneralSettings(platformConfigProvider = FakePlatformConfigProvider()),
        ),
        notificationDataStore = NotificationDataStore(
            accountManager = accountManager,
            notificationIdRegistry = DefaultAccountNotificationIdRegistry(accountManager),
        ),
        accountManager = accountManager,
    )

    @Test
    fun `restoreNotifications should restore active and inactive notifications`() {
        val activeContent = addNotificationMessage(messageUid = "active", notificationId = 10, timestamp = 20L)
        val inactiveContent = addNotificationMessage(messageUid = "inactive", notificationId = null, timestamp = 30L)

        val result = testSubject.restoreNotifications(accountId)

        assertThat(result).isNotNull().all {
            prop(NotificationData::activeNotifications).containsExactly(
                NotificationHolder(notificationId = 10, timestamp = 20L, content = activeContent),
            )
            prop(NotificationData::inactiveNotifications).containsExactly(
                InactiveNotificationHolder(timestamp = 30L, content = inactiveContent),
            )
        }
    }

    @Test
    fun `restoreNotifications should return null when there are no active notifications`() {
        addNotificationMessage(messageUid = "inactive", notificationId = null, timestamp = 30L)

        val result = testSubject.restoreNotifications(accountId)

        assertThat(result).isNull()
    }

    @Test
    fun `restoreNotifications should only restore notifications once`() {
        addNotificationMessage(messageUid = "active", notificationId = 10, timestamp = 20L)
        testSubject.restoreNotifications(accountId)

        val result = testSubject.restoreNotifications(accountId)

        assertThat(result).isNull()
    }

    @Test
    fun `restoreNotifications should return null when the account does not exist`() {
        addNotificationMessage(messageUid = "active", notificationId = 10, timestamp = 20L)
        accountManager.remove(accountId)

        val result = testSubject.restoreNotifications(accountId)

        assertThat(result).isNull()
    }

    @Test
    fun `restoreNotifications should tell the content creator whether a message was sent by the user`() {
        val ownMessage = createMessage(from = FakeLegacyAccount.ACCOUNT_EMAIL)
        val otherMessage = createMessage(from = OTHER_EMAIL)
        notificationMessageProvider.add(accountId, NotificationMessage(ownMessage, notificationId = 1, timestamp = 1L))
        notificationMessageProvider.add(
            accountId,
            NotificationMessage(otherMessage, notificationId = null, timestamp = 2L),
        )
        stubbing(notificationContentCreator) {
            on { createFromMessage(any(), any()) } doReturn createNotificationContent("irrelevant")
        }

        testSubject.restoreNotifications(accountId)

        verify(notificationContentCreator).createFromMessage(ownMessage, isFromSelf = true)
        verify(notificationContentCreator).createFromMessage(otherMessage, isFromSelf = false)
    }

    @Test
    fun `addNotification should persist the notification and mark the message as new`() {
        val content = createNotificationContent(messageUid = "new")

        val result = testSubject.addNotification(accountId, content, timestamp = 40L)

        assertThat(result).isNotNull().given { addResult ->
            val notificationId = addResult.notificationHolder.notificationId
            assertThat(notificationStore.operations).containsExactly(
                NotificationStoreOperation.Add(content.messageReference, notificationId, timestamp = 40L),
            )
        }
        assertThat(notificationStore.newMessageStates).containsOnly(content.messageReference to true)
    }

    @Test
    fun `removeNotifications should keep the new message state when asked to`() {
        val content = addNotificationMessage(messageUid = "active", notificationId = 10, timestamp = 20L)

        val result = testSubject.removeNotifications(accountId, clearNewMessageState = false) { it }

        assertThat(result).isNotNull()
        assertThat(notificationStore.operations).containsExactly(
            NotificationStoreOperation.Remove(content.messageReference, 10, 20L),
        )
        assertThat(notificationStore.newMessageStates).isEmpty()
    }

    @Test
    fun `clearNotifications should clear the notification store and the new message state`() {
        testSubject.clearNotifications(accountId, clearNewMessageState = true)

        assertThat(notificationStore.isCleared).isTrue()
        assertThat(notificationStore.clearedAccountIds).containsExactly(accountId)
    }

    @Test
    fun `clearNotifications should keep the new message state when asked to`() {
        testSubject.clearNotifications(accountId, clearNewMessageState = false)

        assertThat(notificationStore.isCleared).isTrue()
        assertThat(notificationStore.clearedAccountIds).isEmpty()
    }

    @Test
    fun `removed account cannot open a new writer even with a cached snapshot`() {
        testSubject.restoreNotifications(accountId)
        val before = notificationStoreProvider.lookups
        accountManager.remove(accountId)
        assertThat(testSubject.addNotification(accountId, createNotificationContent("A"), 4L)).isNull()
        assertThat(testSubject.removeNotifications(accountId) { it }).isNull()
        check(notificationStoreProvider.lookups == before)
    }

    @Test
    fun `cascade skips a deleted promotion without losing the active cancellation`() {
        val active = addNotificationMessage("A", 10, 30L)
        val deleted = addNotificationMessage("B", null, 20L)
        val survivor = addNotificationMessage("C", null, 10L)
        notificationStore.stale += deleted.messageReference
        var selections = 0
        val result = checkNotNull(testSubject.removeNotifications(accountId) {
            selections++
            listOf(active.messageReference)
        })
        check(selections == 1)
        assertThat(result.cancelNotificationIds).containsExactly(10)
        assertThat(result.notificationHolders).containsExactly(NotificationHolder(10, 10L, survivor))
        check(deleted.messageReference !in notificationStore.newMessageStates)
    }

    @Test
    fun `a rejected insert is reloaded rather than silently treated as a refresh`() {
        val content = createNotificationContent(messageUid = "new")
        notificationStore.reject = true
        assertThat(testSubject.addNotification(accountId, content, 1L)).isNull()
        notificationStore.reject = false
        val retry = checkNotNull(testSubject.addNotification(accountId, content, 2L))
        assertThat(notificationStore.operations).containsExactly(
            NotificationStoreOperation.Add(content.messageReference, retry.notificationHolder.notificationId, 2L),
        )
    }

    @Test
    fun `the outer single posts before an independent nested single and a clear`() {
        val events = mutableListOf<String>()
        notificationStore.afterCommit = {
            events += "refresh A"
            notificationStore.afterCommit = {
                events += "refresh B"
                notificationStore.afterCommit = null
                NotificationPublication.publish {
                    check(testSubject.clearNotifications(accountId, true))
                    events += "cancel all"
                }
            }
            NotificationPublication.publish {
                checkNotNull(testSubject.addNotification(accountId, createNotificationContent("B"), 5L))
                events += "post B"
            }
        }
        NotificationPublication.publish {
            checkNotNull(testSubject.addNotification(accountId, createNotificationContent("A"), 4L))
            events += "post A"
        }
        assertThat(events).containsExactly("post A", "refresh A", "post B", "refresh B", "cancel all")
    }

    @Test
    fun `refresh failures cannot lose nested cancellations or mask the original post failure`() {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("post")
        val result = runCatching {
            NotificationPublication.publish {
                NotificationPublication.committed {
                    NotificationPublication.publish {
                        NotificationPublication.committed { events += "refresh B" }
                        events += "cancel B"
                    }
                    error("observer")
                }
                events += "cancel A"
                throw failure
            }
        }
        check(result.exceptionOrNull() === failure)
        check(failure.suppressed.single().message == "observer")
        NotificationPublication.committed { events += "outside" }
        assertThat(events).containsExactly("cancel A", "cancel B", "refresh B", "outside")
    }

    private fun addNotificationMessage(messageUid: String, notificationId: Int?, timestamp: Long): NotificationContent {
        val message = createMessage(from = OTHER_EMAIL)
        val content = createNotificationContent(messageUid)
        stubbing(notificationContentCreator) {
            on { createFromMessage(eq(message), any()) } doReturn content
        }
        notificationMessageProvider.add(accountId, NotificationMessage(message, notificationId, timestamp))

        return content
    }

    private fun createMessage(from: String): LocalMessage {
        return mock {
            on { this.from } doReturn arrayOf(Address(from))
        }
    }

    private fun createNotificationContent(messageUid: String): NotificationContent {
        return NotificationContent(
            messageReference = MessageReference(accountId, FOLDER_ID, messageUid),
            sender = Address(OTHER_EMAIL),
            subject = "subject",
            preview = "preview",
            summary = "summary",
        )
    }

    private class FakeGeneralSettingsManager(generalSettings: GeneralSettings) : GeneralSettingsManager {
        private val settings = MutableStateFlow(generalSettings)

        @Deprecated("Use PreferenceManager<GeneralSettings>.getConfig() instead")
        override fun getSettings(): GeneralSettings = settings.value

        @Deprecated("Use PreferenceManager<GeneralSettings>.getConfigFlow() instead")
        override fun getSettingsFlow(): Flow<GeneralSettings> = settings

        override fun save(config: GeneralSettings) {
            settings.value = config
        }

        override fun getConfig(): GeneralSettings = settings.value

        override fun getConfigFlow(): Flow<GeneralSettings> = settings
    }
}
