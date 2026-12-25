package app.smallthings.email.legacy.notification

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.NotificationMessage
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsNoDuplicates
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class AccountNotificationIdRegistryTest : RobolectricTest() {
    private val accountOne = createAccount(uuid = "00000000-0000-4000-0000-000000000001", accountNumber = 4)
    private val accountTwo = createAccount(uuid = "00000000-0000-4000-0000-000000000002", accountNumber = 5)
    private val accountManager = FakeLegacyAccountManager(listOf(accountOne, accountTwo))
    private val testSubject = DefaultAccountNotificationIdRegistry(accountManager)

    @Test
    fun `allocates stable distinct ids for indexed single message notifications`() {
        val firstIndexId = testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.SingleMessage, 0)
        val secondIndexId = testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.SingleMessage, 1)

        assertThat(testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.SingleMessage, 0))
            .isEqualTo(firstIndexId)
        assertThat(firstIndexId).isNotEqualTo(secondIndexId)
    }

    @Test
    fun `allocates notification ids independently per account`() {
        val accountOneId = testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.Sync)
        val accountTwoId = testSubject.getOrAllocate(accountTwo.id, AccountNotificationKind.Sync)

        assertThat(accountOneId)
            .isEqualTo(NotificationId(NotificationIds.getFetchingMailNotificationId(accountOne.accountNumber)))
        assertThat(accountTwoId)
            .isEqualTo(NotificationId(NotificationIds.getFetchingMailNotificationId(accountTwo.accountNumber)))
        assertThat(accountOneId).isNotEqualTo(accountTwoId)
    }

    @Test
    fun `uses current account number when it changes after initial allocation`() {
        // Arrange
        val initialId = testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.Sync)
        accountManager.replace(accountOne.copy(accountNumber = 6))

        // Act
        val updatedId = testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.Sync)

        // Assert
        assertThat(initialId).isEqualTo(NotificationId(NotificationIds.getFetchingMailNotificationId(4)))
        assertThat(updatedId).isEqualTo(NotificationId(NotificationIds.getFetchingMailNotificationId(6)))
    }

    @Test
    fun `uses last known account number after the account was removed`() {
        // Arrange
        val idsBeforeRemoval = testSubject.getAllNewMailNotificationIds(accountOne.id)
        accountManager.remove(accountOne.id)

        // Act
        val idsAfterRemoval = testSubject.getAllNewMailNotificationIds(accountOne.id)

        // Assert
        assertThat(idsAfterRemoval).isEqualTo(idsBeforeRemoval)
    }

    @Test
    fun `fails for an account that was never seen`() {
        val unknownAccountId = AccountIdFactory.create()

        assertFailure { testSubject.getOrAllocate(unknownAccountId, AccountNotificationKind.Sync) }
            .isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `returns no new mail notification ids for an account that was never seen`() {
        val ids = testSubject.getAllNewMailNotificationIds(AccountIdFactory.create())

        assertThat(ids).isEmpty()
    }

    @Test
    fun `returns all single message and summary notification ids for account`() {
        val ids = testSubject.getAllNewMailNotificationIds(accountOne.id)

        assertThat(ids).isEqualTo(
            NotificationIds.getAllMessageNotificationIds(accountOne.accountNumber).map(::NotificationId),
        )
    }

    @Test
    fun `all new mail ids differ between accounts`() {
        val firstAccountIds = testSubject.getAllNewMailNotificationIds(accountOne.id)
        val secondAccountIds = testSubject.getAllNewMailNotificationIds(accountTwo.id)

        assertThat(firstAccountIds.intersect(secondAccountIds.toSet())).isEqualTo(emptySet())
    }

    @Test
    fun `single message notification requires an index`() {
        assertThat(
            runCatching {
                testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.SingleMessage)
            }.isFailure,
        )
            .isTrue()
    }

    @Test
    fun `rejects indexes outside available single message slots`() {
        assertThat(
            runCatching {
                testSubject.getOrAllocate(
                    accountOne.id,
                    AccountNotificationKind.SingleMessage,
                    MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS,
                )
            }.isFailure,
        ).isTrue()
    }

    @Test
    fun `rejects indexes for notification kinds other than single message`() {
        assertThat(
            runCatching { testSubject.getOrAllocate(accountOne.id, AccountNotificationKind.Sync, 0) }.isFailure,
        )
            .isTrue()
    }

    private fun createAccount(uuid: String, accountNumber: Int): LegacyAccount {
        val id = AccountIdFactory.of(uuid)
        return LegacyAccount(
            id = id,
            name = "Account",
            email = "irrelevant@example.com",
            profile = ProfileDto(
                id = id,
                name = "Account",
                color = 0,
                avatar = AvatarDto(
                    accountId = id,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = null,
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            incomingServerSettings = createServerSettings(Protocols.IMAP, 993),
            outgoingServerSettings = createServerSettings("smtp", 587),
            identities = emptyList(),
            accountNumber = accountNumber,
        )
    }

    private fun createServerSettings(type: String, port: Int) = ServerSettings(
        type = type,
        host = "example.com",
        port = port,
        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        authenticationType = AuthType.PLAIN,
        username = "irrelevant",
        password = "irrelevant",
        clientCertificateAlias = null,
    )
}

class AndroidNotificationIdLayoutTest {
    @Test fun exactLegacySignedIdsAndCancellationOrder() {
        val kinds = AccountNotificationKind.entries
        val slots = intArrayOf(1, 2, 3, 4, 5, 0, 7, 6)
        for (account in intArrayOf(Int.MIN_VALUE, -2, 0, 7, 134_217_727, Int.MAX_VALUE)) {
            val base = 3 + account * 16
            val actual = kinds.map { kind ->
                val offset = NotificationIds.offset(kind, if (kind == AccountNotificationKind.SingleMessage) 0 else null)
                NotificationIds.signedId(account, offset)
            }
            check(actual == slots.map { base + it })
            check(NotificationIds.getAllMessageNotificationIds(account) == (7..15).map { base + it } + (base + 6))
        }
    }

    @Test fun indexedAndScalarKindsKeepTheirDistinctFailures() {
        fun error(kind: AccountNotificationKind, index: Int?): String? =
            runCatching { NotificationIds.offset(kind, index) }.exceptionOrNull()?.message

        check(error(AccountNotificationKind.SingleMessage, null) == "SingleMessage notification requires an index")
        check(error(AccountNotificationKind.Sync, 0) == "Only SingleMessage notifications have an index")
        check(error(AccountNotificationKind.SingleMessage, -1) == "Invalid index: -1")
        check(error(AccountNotificationKind.SingleMessage, 9) == "Invalid index: 9")
    }
}

class BaseNotificationDataCreatorTest {
    private val account = createAccount()
    private val notificationDataCreator = BaseNotificationDataCreator()

    @Test
    fun `account id`() {
        val notificationData = createNotificationData(
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.accountId).isEqualTo(account.id)
    }

    @Test
    fun `account name from name property`() {
        val account = createAccount(name = "name", email = "irrelevant@k9mail.example")
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.accountName).isEqualTo("name")
    }

    @Test
    fun `account name is blank`() {
        val account = createAccount(name = "", email = "test@k9mail.example")
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.accountName).isEqualTo("test@k9mail.example")
    }

    @Test
    fun `account name is null`() {
        val account = createAccount(name = null, email = "test@k9mail.example")
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.accountName).isEqualTo("test@k9mail.example")
    }

    @Test
    fun `group key`() {
        val account = createAccount(accountNumber = 42)
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.groupKey).isEqualTo("newMailNotifications-42")
    }

    @Test
    fun `notification color`() {
        val account = createAccount(color = 0xFF0000)
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.color).isEqualTo(0xFF0000)
    }

    @Test
    fun `new messages count`() {
        val notificationData = createNotificationData(
            senders = listOf("irrelevant", "irrelevant"),
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.newMessagesCount).isEqualTo(2)
    }

    @Test
    fun `legacy hidden mode still delegates lockscreen visibility to Android`() {
        val notificationData = createNotificationData(
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.NOTHING,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.lockScreenNotificationData).isEqualTo(LockScreenNotificationData.MessageCount)
    }

    @Test
    fun `legacy app-name mode uses count-only redaction`() {
        val notificationData = createNotificationData(
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.APP_NAME,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.lockScreenNotificationData).isEqualTo(LockScreenNotificationData.MessageCount)
    }

    @Test
    fun `display new message count on lock screen`() {
        val notificationData = createNotificationData(
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.lockScreenNotificationData).isEqualTo(LockScreenNotificationData.MessageCount)
    }

    @Test
    fun `legacy sender mode cannot publish sender names`() {
        val notificationData = createNotificationData(
            senders = listOf("Sender One", "Sender Two", "Sender Three"),
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.SENDERS,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.lockScreenNotificationData).isEqualTo(LockScreenNotificationData.MessageCount)
    }

    @Test
    fun `legacy public mode cannot publish mail contents`() {
        val notificationData = createNotificationData(
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.EVERYTHING,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.lockScreenNotificationData).isEqualTo(LockScreenNotificationData.MessageCount)
    }

    @Test
    fun `disabled ring omits a previously selected ringtone`() {
        val silent = account.copy(notificationSettings = account.notificationSettings.copy(
            isRingEnabled = false, ringtone = "content://ringtone/1",
        ))
        val data = createNotificationData(
            account = silent, lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )
        assertThat(notificationDataCreator.createBaseNotificationData(data).appearance.ringtone).isEqualTo(null)
    }

    @Test
    fun ringtone() {
        val account = this.account.copy(
            notificationSettings = this.account.notificationSettings.copy(isRingEnabled = true, ringtone = "content://ringtone/1"),
        )
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.appearance.ringtone).isEqualTo("content://ringtone/1")
    }

    @Test
    fun `vibration pattern`() {
        val account = this.account.copy(
            notificationSettings = this.account.notificationSettings.copy(
                vibration = NotificationVibration(
                    isEnabled = true,
                    pattern = VibratePattern.Pattern3,
                    repeatCount = 2,
                ),
            ),
        )
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.appearance.vibrationPattern).isNotNull()
            .isEqualTo(
                NotificationVibration.getSystemPattern(
                    VibratePattern.Pattern3,
                    2,
                ),
            )
    }

    @Test
    fun `led color`() {
        val account = this.account.copy(
            notificationSettings = this.account.notificationSettings.copy(
                light = NotificationLight.Green,
            ),
        )
        val notificationData = createNotificationData(
            account = account,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
        )

        val result = notificationDataCreator.createBaseNotificationData(notificationData)

        assertThat(result.appearance.ledColor).isEqualTo(0xFF00FF00L.toInt())
    }

    private fun createNotificationData(
        account: LegacyAccount = this.account,
        senders: List<String> = emptyList(),
        lockScreenNotificationVisibility: LockScreenNotificationVisibility,
    ): NotificationData {
        val activeNotifications = senders.mapIndexed { index, sender ->
            NotificationHolder(
                notificationId = index,
                timestamp = 0L,
                content = NotificationContent(
                    messageReference = mock(),
                    sender = Address("irrelevant", sender),
                    preview = "irrelevant",
                    summary = "irrelevant",
                    subject = "irrelevant",
                ),
            )
        }
        return NotificationData(
            account = account,
            activeNotifications = activeNotifications,
            inactiveNotifications = emptyList(),
            lockScreenNotificationVisibility = lockScreenNotificationVisibility,
        )
    }

    private fun createAccount(
        name: String? = "account name",
        email: String = "test@k9mail.example",
        accountNumber: Int = 1,
        color: Int = -1,
        notificationSettings: NotificationSettings = NotificationSettings(),
    ): LegacyAccount {
        val id = AccountIdFactory.create()
        return FakeLegacyAccount.ACCOUNT.copy(
            id = id,
            name = name,
            email = email,
            accountNumber = accountNumber,
            profile = ProfileDto(
                id = id,
                name = name ?: "",
                color = color,
                avatar = AvatarDto(
                    accountId = id,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "AN",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            notificationSettings = notificationSettings,
        )
    }
}

internal class FakeNotificationMessageProvider : NotificationMessageProvider {
    private val notificationMessages = mutableMapOf<AccountId, MutableList<NotificationMessage>>()

    fun add(accountId: AccountId, notificationMessage: NotificationMessage) {
        notificationMessages.getOrPut(accountId) { mutableListOf() }.add(notificationMessage)
    }

    override fun getNotificationMessages(accountId: AccountId): List<NotificationMessage> {
        return notificationMessages[accountId].orEmpty().toList()
    }
}

internal class FakeNotificationStoreProvider : NotificationStoreProvider {
    private val notificationStores = mutableMapOf<AccountId, FakeNotificationStore>()

    var lookups = 0
        private set

    override fun getNotificationStore(accountId: AccountId): FakeNotificationStore {
        lookups++
        return notificationStores.getOrPut(accountId) { FakeNotificationStore(accountId) }
    }
}

internal class FakeNotificationStore(private val account: AccountId) : NotificationStore {
    val operations = mutableListOf<NotificationStoreOperation>()
    val newMessageStates = mutableMapOf<MessageReference, Boolean>()
    val clearedAccountIds = mutableListOf<AccountId>()
    var isCleared = false
    var reject = false
    var afterCommit: (() -> Unit)? = null

    val stale = mutableSetOf<MessageReference>()
    override fun persistRemoval(updateNewMessageState: Boolean, plan: RemovalPlan): Boolean {
        return persistNotificationChanges(plan { ref, _ -> ref in stale }, updateNewMessageState)
    }

    override fun persistNotificationChanges(
        operations: List<NotificationStoreOperation>,
        updateNewMessageState: Boolean,
    ): Boolean {
        if (reject) return false
        this.operations.addAll(operations)
        if (updateNewMessageState) {
            for (op in operations) when (op) {
                is NotificationStoreOperation.Add -> newMessageStates[op.messageReference] = true
                is NotificationStoreOperation.Remove -> if (!op.stale) newMessageStates[op.messageReference] = false
                else -> Unit
            }
        }
        afterCommit?.let(NotificationPublication::committed)
        return true
    }

    override fun clearNotifications(clearNewMessageState: Boolean): Boolean {
        if (reject) return false
        isCleared = true
        if (clearNewMessageState) clearedAccountIds.add(account)
        afterCommit?.let(NotificationPublication::committed)
        return true
    }
}

class LegacyMailNotificationStrategyTest {
    private val accountId = AccountIdFactory.create()
    private val account = mock<LegacyAccount> {
        on { isNotifyNewMail } doReturn true
        on { isNotifySelfNewMail } doReturn true
    }
    private val accountManager = mock<LegacyAccountManager> {
        on { findById(accountId) } doReturn account
    }
    private val generalSettings = mock<GeneralSettingsManager> {
        on { getConfig() } doAnswer { error("Legacy quiet periods must not control notification eligibility") }
    }
    private val strategy = LegacyMailNotificationStrategy(generalSettings, accountManager)

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `eligible mail reaches Android without consulting a custom quiet period`() {
        assertTrue(strategy.shouldNotifyForMessage(accountId, folder(), message(), isOldMessage = false))
        verifyNoInteractions(generalSettings)
    }

    @Test
    fun `folder notification choice and read status still suppress ineligible mail`() {
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(enabled = false), message(), false))
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(), message(read = true), false))
        verifyNoInteractions(generalSettings)
    }

    @Test
    fun `new unread chat mail from an unknown sender uses the ordinary notification policy`() {
        val chat = mock<LocalMessage> {
            on { getHeader("Chat-Version") } doReturn arrayOf("1.0")
            on { from } doReturn arrayOf(Address("unknown@example.invalid"))
        }

        assertTrue(strategy.shouldNotifyForMessage(accountId, folder(), chat, isOldMessage = false))
        assertFalse(strategy.shouldNotifyForMessage(accountId, folder(), chat, isOldMessage = true))
    }

    private fun folder(enabled: Boolean = true): LocalFolder = mock {
        on { isVisible } doReturn true
        on { isNotificationsEnabled } doReturn enabled
    }

    private fun message(read: Boolean = false): LocalMessage = mock {
        on { isSet(Flag.SEEN) } doReturn read
    }
}

@Config(sdk = [28])
class LockScreenNotificationCreatorTest : RobolectricTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resourceProvider = object : NotificationResourceProvider by TestNotificationResourceProvider() {
        override val iconNewMail: Int = android.R.drawable.ic_dialog_email
    }
    private val creator = LockScreenNotificationCreator(
        notificationHelper = mock {
            on { createNotificationBuilder(any(), any(), any()) } doAnswer {
                NotificationCompat.Builder(context, "test-mail")
            }
        },
        resourceProvider = resourceProvider,
    )

    @Test
    fun `every legacy visibility mode produces private content and a count-only public version`() {
        val legacyModes = listOf(
            LockScreenNotificationData.None,
            LockScreenNotificationData.AppName,
            LockScreenNotificationData.Public,
            LockScreenNotificationData.MessageCount,
            LockScreenNotificationData.SenderNames("Secret Sender"),
        )
        for (mode in legacyModes) {
            val builder = NotificationCompat.Builder(context, "test-mail")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Secret Sender")
                .setContentText("Secret subject")
                .setSubText("Secret account")
                .setTicker("Secret ticker")
                .setLargeIcon(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
                .setStyle(NotificationCompat.BigTextStyle().bigText("Secret body"))
                .addPerson("mailto:secret@example.invalid")
                .addAction(0, "Delete Secret Sender", null)

            creator.configureLockScreenNotification(builder, createBaseNotificationData(mode))
            val full = builder.build()
            val redacted = requireNotNull(full.publicVersion)

            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, full.visibility)
            assertEquals("Secret Sender", full.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals(NotificationCompat.VISIBILITY_PUBLIC, redacted.visibility)
            assertEquals(23, redacted.number)
            assertEquals("23 new messages", redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(redacted.tickerText)
            assertNull(redacted.largeIcon)
            assertNull(redacted.getLargeIcon())
            assertNull(redacted.contentIntent)
            assertNull(redacted.deleteIntent)
            assertNull(redacted.fullScreenIntent)
            assertTrue(redacted.actions.isNullOrEmpty())
            for (key in listOf(
                Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_TEXT_LINES, Notification.EXTRA_PEOPLE, Notification.EXTRA_PEOPLE_LIST,
            )) {
                assertNull("Private notification value leaked: $key", redacted.extras.get(key))
            }
            assertFalse(redacted.extras.toString().contains("Secret"))
            assertFalse(redacted.extras.toString().contains("secret@example.invalid"))
        }
    }

    private fun createBaseNotificationData(mode: LockScreenNotificationData) = BaseNotificationData(
        accountId = AccountIdFactory.create(),
        accountName = "Secret account",
        messagesNotificationChannelVersion = 1,
        groupKey = "private-group",
        color = 0,
        newMessagesCount = 23,
        lockScreenNotificationData = mode,
        appearance = NotificationAppearance(null, null, null),
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class NotificationChannelManagerTest {
    private val accountId = AccountIdFactory.of("00000000-0000-4000-8000-000000000001")
    private val account = LegacyAccount(
        id = accountId,
        name = "Test",
        email = "test@example.invalid",
        profile = mock<ProfileDto> {
            on { name } doReturn "Test"
            on { color } doReturn Color.BLUE
        },
        incomingServerSettings = mock(),
        outgoingServerSettings = mock(),
        identities = emptyList(),
        notificationSettings = NotificationSettings(
            isRingEnabled = true,
            ringtone = "content://notification-sounds/original",
        ),
    )
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val notificationManager = requireNotNull(
        RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java),
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val testSubject = NotificationChannelManager(
        accountManager = accountManager,
        backgroundExecutor = Executor { it.run() },
        notificationManager = notificationManager,
        resourceProvider = TestNotificationResourceProvider(),
        notificationLightDecoder = NotificationLightDecoder(),
        coroutineScope = scope,
    )
    private val channelId = testSubject.getChannelIdFor(
        accountId,
        NotificationChannelManager.ChannelType.MESSAGES,
        channelVersion = 0,
    )

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `turning sound off clears the old channel ringtone and stays silent on repeat`() {
        val type = NotificationChannelManager.ChannelType.MESSAGES
        assertThat(notificationManager.getNotificationChannel(channelId).sound)
            .isEqualTo(Uri.parse("content://notification-sounds/original"))
        accountManager.updateSync(accountId) {
            it.copy(notificationSettings = it.notificationSettings.copy(isRingEnabled = false))
        }

        testSubject.recreateMessagesNotificationChannel(accountId)

        val silent = requireNotNull(testSubject.getCurrentChannelIdFor(accountId, type))
        assertThat(notificationManager.getNotificationChannel(silent).sound).isNull()
        assertThat(notificationManager.getNotificationChannel(channelId)).isNull()
        testSubject.recreateMessagesNotificationChannel(accountId)
        assertThat(testSubject.getCurrentChannelIdFor(accountId, type)).isEqualTo(silent)
    }

    @Test
    fun `current channel ID follows a recreated messages channel`() {
        val type = NotificationChannelManager.ChannelType.MESSAGES
        assertThat(testSubject.getCurrentChannelIdFor(accountId, type)).isEqualTo(channelId)

        accountManager.updateSync(accountId) {
            it.copy(notificationSettings = it.notificationSettings.copy(ringtone = "content://notification-sounds/new"))
        }
        testSubject.recreateMessagesNotificationChannel(accountId)

        val recreatedChannelId = testSubject.getChannelIdFor(accountId, type, channelVersion = 1)
        assertThat(notificationManager.getNotificationChannel(channelId)).isNull()
        assertThat(testSubject.getCurrentChannelIdFor(accountId, type)).isEqualTo(recreatedChannelId)
    }

    @Test
    fun `current channel ID is unavailable after platform channel removal`() {
        val type = NotificationChannelManager.ChannelType.MESSAGES
        notificationManager.deleteNotificationChannel(channelId)

        assertThat(testSubject.getCurrentChannelIdFor(accountId, type)).isNull()
    }

    @Test
    fun `deleted message channel has no configuration`() {
        assertThat(notificationManager.getNotificationChannel(channelId)).isNotNull()
        notificationManager.deleteNotificationChannel(channelId)

        val result = testSubject.getNotificationConfiguration(accountId, channelVersion = 0)

        assertThat(result).isNull()
        assertThat(notificationManager.getNotificationChannel(channelId)).isNull()
    }

    @Test
    fun `missing channel version does not read an older channel`() {
        assertThat(notificationManager.getNotificationChannel(channelId)).isNotNull()

        val result = testSubject.getNotificationConfiguration(accountId, channelVersion = 1)

        assertThat(result).isNull()
        assertThat(notificationManager.getNotificationChannel(channelId)).isNotNull()
    }

    @Test
    fun `existing channel preserves its platform configuration`() {
        val sound = Uri.parse("content://notification-sounds/custom")
        val pattern = longArrayOf(0, 100, 50, 100)
        val versionedChannelId = testSubject.getChannelIdFor(
            accountId,
            NotificationChannelManager.ChannelType.MESSAGES,
            channelVersion = 2,
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(versionedChannelId, "Messages", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(sound, Notification.AUDIO_ATTRIBUTES_DEFAULT)
                enableLights(true)
                lightColor = Color.GREEN
                enableVibration(true)
                vibrationPattern = pattern
            },
        )

        val result = testSubject.getNotificationConfiguration(accountId, channelVersion = 2)

        assertThat(result).isEqualTo(
            NotificationConfiguration(sound, true, Color.GREEN, true, pattern.toList()),
        )
    }

    @Test
    fun `refreshing settings after channel removal preserves the stored account`() {
        notificationManager.deleteNotificationChannel(channelId)
        val converter = mock<NotificationConfigurationConverter>()
        val updater = NotificationSettingsUpdater(testSubject, converter, accountManager)

        updater.updateNotificationSettings(listOf(accountId.toString()))

        assertThat(accountManager.findById(accountId)).isEqualTo(account)
        verifyNoInteractions(converter)
    }

    @Test
    fun `recreating a removed channel does not reset settings or increment its version`() {
        notificationManager.deleteNotificationChannel(channelId)

        testSubject.recreateMessagesNotificationChannel(accountId)

        assertThat(notificationManager.getNotificationChannel(channelId)).isNull()
        assertThat(accountManager.findById(accountId)).isEqualTo(account)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class NotificationChannelSettingsIntentTest {
    @Test
    fun replacingChannelUpdatesRecoveryActionForOnlyItsAccount() {
        val app = RuntimeEnvironment.getApplication()
        val original = requireNotNull(channelSettingsPendingIntent(app, 1, "messages-first-v1"))
        val other = requireNotNull(channelSettingsPendingIntent(app, 2, "messages-other"))
        val current = requireNotNull(channelSettingsPendingIntent(app, 1, "messages-first-v2"))

        assertThat(current).isEqualTo(original)
        current.send()
        val launched = shadowOf(app).nextStartedActivity
        assertThat(launched.action).isEqualTo(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        assertThat(launched.getStringExtra(Settings.EXTRA_APP_PACKAGE)).isEqualTo(app.packageName)
        assertThat(launched.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo("messages-first-v2")
        other.send()
        assertThat(shadowOf(app).nextStartedActivity.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo("messages-other")
    }
}

class NotificationIdsTest {
    @Test
    fun `all general notification IDs are unique`() {
        val notificationIds = getGeneralNotificationIds()

        assertThat(notificationIds).containsNoDuplicates()
    }

    @Test
    fun `avoid notification ID 0`() {
        val notificationIds = getGeneralNotificationIds()

        assertThat(notificationIds).doesNotContain(0)
    }

    @Test
    fun `all notification IDs of an account are unique`() {
        val notificationIds = getAccountNotificationIds(0)

        assertThat(notificationIds).containsNoDuplicates()
    }

    @Test
    fun `notification IDs of adjacent accounts do not overlap`() {
        val notificationIds1 = getAccountNotificationIds(0)
        val notificationIds2 = getAccountNotificationIds(1)

        assertThat(actual = notificationIds1 intersect notificationIds2, name = "Reused notification IDs").isEmpty()
    }

    @Test
    fun `no gaps between general and account notification IDs`() {
        // We avoid gaps. So this test failing is an indication that getGeneralNotificationIds() and/or
        // getAccountNotificationIds() need to be updated.
        val generalNotificationIds = getGeneralNotificationIds()
        val accountNotificationIds = getAccountNotificationIds(0)

        val maxGeneralNotificationId = requireNotNull(generalNotificationIds.maxOrNull())
        val minAccountNotificationId = requireNotNull(accountNotificationIds.minOrNull())
        assertThat(maxGeneralNotificationId + 1).isEqualTo(minAccountNotificationId)
    }

    @Test
    fun `no gaps in notification IDs of an account`() {
        // We avoid gaps. So this test failing is an indication that getAccountNotificationIds() needs to be updated.
        val notificationIds = getAccountNotificationIds(0)

        val minNotificationId = requireNotNull(notificationIds.minOrNull())
        val maxNotificationId = requireNotNull(notificationIds.maxOrNull())
        val notificationIdRange = (minNotificationId..maxNotificationId)
        assertThat(actual = notificationIdRange - notificationIds, name = "Skipped notification IDs").isEmpty()
    }

    @Test
    fun `no gap between notification IDs of adjacent accounts`() {
        // We avoid gaps. So this test failing is an indication that getAccountNotificationIds() needs to be updated.
        val notificationIds1 = getAccountNotificationIds(1)
        val notificationIds2 = getAccountNotificationIds(2)

        val maxNotificationId1 = requireNotNull(notificationIds1.maxOrNull())
        val minNotificationId2 = requireNotNull(notificationIds2.minOrNull())
        assertThat(maxNotificationId1 + 1).isEqualTo(minNotificationId2)
    }

    @Test
    fun `all message notification IDs`() {
        val accountNumber = 1

        val notificationIds = NotificationIds.getAllMessageNotificationIds(accountNumber)

        val expected = getNewMessageNotificationIds(accountNumber) +
            NotificationIds.getNewMailSummaryNotificationId(accountNumber)
        assertThat(notificationIds).containsExactly(*expected)
    }

    private fun getGeneralNotificationIds(): List<Int> {
        return listOf(NotificationIds.PUSH_NOTIFICATION_ID, NotificationIds.BACKGROUND_WORK_NOTIFICATION_ID)
    }

    private fun getAccountNotificationIds(accountNumber: Int): List<Int> {
        return listOf(
            NotificationIds.getSendFailedNotificationId(accountNumber),
            NotificationIds.getCertificateErrorNotificationId(accountNumber, true),
            NotificationIds.getCertificateErrorNotificationId(accountNumber, false),
            NotificationIds.getAuthenticationErrorNotificationId(accountNumber, true),
            NotificationIds.getAuthenticationErrorNotificationId(accountNumber, false),
            NotificationIds.getFetchingMailNotificationId(accountNumber),
            NotificationIds.getNewMailSummaryNotificationId(accountNumber),
        ) + getNewMessageNotificationIds(accountNumber)
    }

    private fun getNewMessageNotificationIds(accountNumber: Int): Array<Int> {
        return (0 until MAX_NUMBER_OF_NEW_MESSAGE_NOTIFICATIONS).map { index ->
            NotificationIds.getSingleMessageNotificationId(accountNumber, index)
        }.toTypedArray()
    }
}

class TestNotificationIconResourceProvider(
    override val pushNotificationIcon: Int = 9999,
) : NotificationIconResourceProvider
