package app.smallthings.email.legacy

import android.app.NotificationManager
import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class ReaderTestApp : LegacyUiTestApp() {
    override fun onCreate() {
        startTestApplication(listOf(readerStartupModule)) {
            // Bind startup to the fixture account owner before individual tests override it.
            DI.get<NotificationController>()
        }
    }
}

internal val readerStartupModule = module {
    single<LegacyAccountManager> {
        mock {
            on { findAll() }.thenReturn(emptyList())
            on { observeAll() }.thenReturn(flowOf(emptyList()))
        }
    }
    single<LocalMessageUidPrefixProvider> {
        object : LocalMessageUidPrefixProvider {
            override fun get() = "K9LOCAL:"
        }
    }
    single<NotificationIconResourceProvider> {
        object : NotificationIconResourceProvider {
            override val pushNotificationIcon = R.drawable.ic_mark_email_unread
        }
    }
    single {
        // Consume the fixed snapshot inside startup, before another test can use the sandbox.
        NotificationChannelManager(
            accountManager = get(),
            backgroundExecutor = { it.run() },
            notificationManager = get<Context>().getSystemService(NotificationManager::class.java),
            resourceProvider = get(),
            notificationLightDecoder = get(),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
        )
    }
}

@Config(application = ReaderTestApp::class, sdk = [28])
class ReaderTestAppStartupTest : LegacyUiRobolectricTest() {
    @Test
    fun startupCreatesTheSharedNotificationChannelsForAnEmptyAccountList() {
        val notifications = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)

        assertNotNull(notifications.getNotificationChannel("push"))
        assertNotNull(notifications.getNotificationChannel("misc"))
    }
}
