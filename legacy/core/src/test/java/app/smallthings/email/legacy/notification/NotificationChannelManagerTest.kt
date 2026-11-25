package app.smallthings.email.legacy.notification

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Color
import android.net.Uri
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
