package app.smallthings.email.legacy.notification

import android.content.Intent
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.feature.account.AccountIdFactory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.Answers
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric

class NotificationActionServiceTest : RobolectricTest() {
    private val accountManager = mock<LegacyAccountManager>()
    private val messagingController = mock<MessagingController>()
    private val localStoreProvider = mock<LocalStoreProvider>()
    private val interactionPreferences = mock<InteractionSettingsPreferenceManager>()
    private val messages = LinkedBlockingQueue<String>()
    private val logger = mock<Logger>(defaultAnswer = { invocation ->
        invocation.arguments.filterIsInstance<Function0<*>>().forEach { messages.add(it.invoke().toString()) }
        Answers.RETURNS_DEFAULTS.answer(invocation)
    })

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { accountManager }
                    single { messagingController }
                    single { interactionPreferences }
                    single { localStoreProvider }
                    single<Logger> { this@NotificationActionServiceTest.logger }
                    single<CoroutineScope>(named("AppCoroutineScope")) { CoroutineScope(UnconfinedTestDispatcher()) }
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `onStartCommand should ignore an invalid account id without accessing accounts`() {
        // Arrange
        val testSubject = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val intent = Intent().putExtra(EXTRA_ACCOUNT_UUID, "not-a-uuid")

        // Act
        val result = testSubject.onStartCommand(intent, 0, 1)

        // Assert
        assertThat(result).isEqualTo(android.app.Service.START_NOT_STICKY)
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("NotificationActionService started with startId = 1")
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Missing or invalid account ID")
        verifyNoInteractions(accountManager, messagingController)
    }

    @Test
    fun `malformed references are reported without logging their content`() {
        val service = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val intent = Intent(ACTION_SPAM)
            .putExtra(EXTRA_ACCOUNT_UUID, "11111111-1111-4111-8111-111111111111")
            .putExtra(EXTRA_MESSAGE_REFERENCE, "synthetic-private-malformed-reference")

        service.onStartCommand(intent, 0, 2)

        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("NotificationActionService started with startId = 2")
        // The next informational record announces the action.
        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Invalid notification message reference")
        verifyNoInteractions(accountManager, messagingController, localStoreProvider)
    }

    @Test
    fun `stale spam action retains the notification and can be retried when its folder returns`() {
        val service = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val accountId = AccountIdFactory.of("11111111-1111-4111-8111-111111111111")
        val message = MessageReference(accountId, folderId = 1, uid = "synthetic-message")
        val spamFolderId = 2L
        val account = mock<LegacyAccount>()
        val store = mock<LocalStore>()
        val spamFolder = mock<LocalFolder>()
        whenever(accountManager.findById(accountId)).thenReturn(account)
        whenever(account.spamFolderId).thenReturn(spamFolderId)
        whenever(interactionPreferences.getConfig()).thenReturn(InteractionSettings(isConfirmSpam = false))
        whenever(messagingController.isMoveCapable(accountId)).thenReturn(true)
        whenever(localStoreProvider.getInstance(accountId)).thenReturn(store)
        whenever(store.getFolder(spamFolderId)).thenReturn(spamFolder)
        whenever(spamFolder.exists()).thenReturn(false, true)
        val intent = NotificationActionIntents.createMarkMessageAsSpamIntent(service, message)

        service.onStartCommand(intent, 0, 3)

        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Spam folder unavailable for notification action")
        verify(messagingController, never()).moveMessage(accountId, message.folderId, message, spamFolderId)
        verify(messagingController, never()).cancelNotificationForMessage(accountId, message)
        verify(messagingController, never()).cancelNotificationsForAccount(accountId)

        service.onStartCommand(intent, 0, 4)

        verify(messagingController, timeout(5_000)).cancelNotificationForMessage(accountId, message)
        verify(messagingController).moveMessage(accountId, message.folderId, message, spamFolderId)
    }
}
