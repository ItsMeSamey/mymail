package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.mail.Address
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.core.preference.NotificationQuickDelete
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Test

class SingleMessageNotificationDataCreatorTest {

    private val accountId = AccountIdFactory.create()
    private val account = createAccount()
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val notificationIdRegistry = DefaultAccountNotificationIdRegistry(accountManager)
    private val fakeInteractionPreferences = FakeInteractionSettingsPreferenceManager()
    private val fakeNotificationPreferences = FakeNotificationPreferenceManager()
    private val notificationDataCreator = SingleMessageNotificationDataCreator(
        interactionPreferences = fakeInteractionPreferences,
        notificationPreference = fakeNotificationPreferences,
        accountManager = accountManager,
        notificationIdRegistry = notificationIdRegistry,
    )

    @Test
    fun `base properties`() {
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 23,
            content = content,
            timestamp = 9000,
            addLockScreenNotification = true,
        )

        assertThat(result.notificationId).isEqualTo(23)
        assertThat(result.isSilent).isTrue()
        assertThat(result.timestamp).isEqualTo(9000)
        assertThat(result.content).isEqualTo(content)
        assertThat(result.addLockScreenNotification).isTrue()
    }

    @Test
    fun `summary notification base properties`() {
        val content = createNotificationContent()
        val notificationData = createNotificationData(content)

        val result = notificationDataCreator.createSummarySingleNotificationData(
            timestamp = 9000,
            silent = false,
            data = notificationData,
        )

        assertThat(result.singleNotificationData.notificationId).isEqualTo(
            NotificationIds.getNewMailSummaryNotificationId(account.accountNumber),
        )
        assertThat(result.singleNotificationData.isSilent).isFalse()
        assertThat(result.singleNotificationData.timestamp).isEqualTo(9000)
        assertThat(result.singleNotificationData.content).isEqualTo(content)
        assertThat(result.singleNotificationData.addLockScreenNotification).isFalse()
    }

    @Test
    fun `default actions`() {
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.actions).contains(NotificationAction.Reply)
        assertThat(result.actions).contains(NotificationAction.MarkAsRead)
        assertThat(result.wearActions).contains(NotificationAction.Reply)
        assertThat(result.wearActions).contains(NotificationAction.MarkAsRead)
    }

    @Test
    fun `unavailable actions keep their configured slot and duplicates consume no slot`() {
        accountManager.replace(account.copy(spamFolderId = null))
        fakeNotificationPreferences.setMessageActions(listOf("unknown", "spam", "spam", "star", "reply"), cutoff = 2)
        val result = notificationDataCreator.createSingleNotificationData(accountId, 17, createNotificationContent(), 3, false)
        assertThat(result.actions).isEqualTo(listOf(NotificationAction.Star))
        assertThat(result.wearActions).doesNotContain(NotificationAction.Spam)
    }

    @Test
    fun `always show delete action without confirmation`() {
        setMessageActions(cutoff = 3)
        fakeInteractionPreferences.setConfirmDeleteFromNotification(false)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.actions).contains(NotificationAction.Delete)
        assertThat(result.wearActions).contains(NotificationAction.Delete)
    }

    @Test
    fun `always show delete action with confirmation`() {
        setMessageActions(cutoff = 3)
        fakeInteractionPreferences.setConfirmDeleteFromNotification(true)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.actions).contains(NotificationAction.Delete)
        assertThat(result.wearActions).doesNotContain(NotificationAction.Delete)
    }

    @Test
    fun `only show actions above cutoff`() {
        setMessageActions(cutoff = 2)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.actions).containsExactly(
            NotificationAction.Reply,
            NotificationAction.MarkAsRead,
        )
    }

    @Test
    fun `show no actions when cutoff is zero`() {
        setMessageActions(cutoff = 0)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.actions).isEmpty()
    }

    @Test
    fun `archive action with archive folder`() {
        val accountWithArchive = account.copy(archiveFolderId = 1L)
        accountManager.replace(accountWithArchive)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.wearActions).contains(NotificationAction.Archive)
    }

    @Test
    fun `archive action without archive folder`() {
        val accountWithoutArchive = account.copy(archiveFolderId = null)
        accountManager.replace(accountWithoutArchive)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.wearActions).doesNotContain(NotificationAction.Archive)
    }

    @Test
    fun `spam action with spam folder and without spam confirmation`() {
        val accountWithSpam = account.copy(spamFolderId = 1L)
        accountManager.replace(accountWithSpam)
        fakeInteractionPreferences.setConfirmSpam(false)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.wearActions).contains(NotificationAction.Spam)
    }

    @Test
    fun `spam action with spam folder and with spam confirmation`() {
        val accountWithSpam = account.copy(spamFolderId = 1L)
        accountManager.replace(accountWithSpam)
        fakeInteractionPreferences.setConfirmSpam(true)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.wearActions).doesNotContain(NotificationAction.Spam)
    }

    @Test
    fun `spam action without spam folder and without spam confirmation`() {
        val accountWithoutSpam = account.copy(spamFolderId = null)
        accountManager.replace(accountWithoutSpam)
        fakeInteractionPreferences.setConfirmSpam(false)
        val content = createNotificationContent()

        val result = notificationDataCreator.createSingleNotificationData(
            accountId = accountId,
            notificationId = 0,
            content = content,
            timestamp = 0,
            addLockScreenNotification = false,
        )

        assertThat(result.wearActions).doesNotContain(NotificationAction.Spam)
    }

    private fun setMessageActions(cutoff: Int) {
        fakeNotificationPreferences.setMessageActions(
            order = listOf("reply", "mark_as_read", "delete", "archive", "spam"),
            cutoff = cutoff,
        )
    }

    private fun createAccount(): LegacyAccount {
        return FakeLegacyAccount.ACCOUNT.copy(
            id = accountId,
            accountNumber = 42,
        )
    }

    private fun createNotificationContent() = NotificationContent(
        messageReference = MessageReference(accountId, 1, "irrelevant"),
        sender = Address("irrelevant", "irrelevant"),
        subject = "irrelevant",
        preview = "irrelevant",
        summary = "irrelevant",
    )

    private fun createNotificationData(content: NotificationContent): NotificationData {
        return NotificationData(
            account,
            activeNotifications = listOf(
                NotificationHolder(
                    notificationId = 1,
                    timestamp = 0,
                    content = content,
                ),
            ),
            inactiveNotifications = emptyList(),
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )
    }

    private class FakeInteractionSettingsPreferenceManager : InteractionSettingsPreferenceManager {
        override fun updateChoice(
            key: app.smallthings.email.core.preference.interaction.InteractionSettingKey,
            update: (InteractionSettings) -> InteractionSettings,
        ) = save(update(getConfig()))

        private val prefs = MutableStateFlow(InteractionSettings())

        override fun save(config: InteractionSettings) = Unit

        override fun getConfig(): InteractionSettings = prefs.value

        override fun getConfigFlow(): Flow<InteractionSettings> = prefs

        fun setConfirmDeleteFromNotification(confirm: Boolean) {
            prefs.update { it.copy(isConfirmDeleteFromNotification = confirm) }
        }

        fun setConfirmSpam(confirm: Boolean) {
            prefs.update { it.copy(isConfirmSpam = confirm) }
        }
    }
    private class FakeNotificationPreferenceManager : NotificationPreferenceManager {
        private val prefs = MutableStateFlow(NotificationPreference())

        override fun save(config: NotificationPreference) = Unit

        override fun getConfig(): NotificationPreference = prefs.value

        override fun getConfigFlow(): Flow<NotificationPreference> = prefs

        fun setNotificationQuickDeleteBehaviour(behaviour: NotificationQuickDelete) {
            prefs.update { it.copy(notificationQuickDeleteBehaviour = behaviour) }
        }

        fun setMessageActions(order: List<String>, cutoff: Int) {
            prefs.update { it.copy(messageActionsOrder = order, messageActionsCutoff = cutoff) }
        }
    }
}

private val SingleNotificationData.actions: List<NotificationAction>
    get() = buildList {
        PortableNotificationPresentation.forEachPhone(actionPlan) { add(NotificationAction.fromNative(it)) }
    }

private val SingleNotificationData.wearActions: List<NotificationAction>
    get() = buildList {
        PortableNotificationPresentation.forEachWear(actionPlan, summary = false) { add(NotificationAction.fromNative(it)) }
    }
