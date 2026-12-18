package app.smallthings.email.app.composition

import android.app.PendingIntent
import android.content.ComponentName
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.impl.ui.action.NotificationActionCreator
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(sdk = [35])
class ServerSettingsNotificationIntentTest : RobolectricTest() {
    @Test
    fun incomingAuthenticationErrorOpensIncomingSettings() {
        assertSettingsIntent(incoming = true, expectedPath = "incoming")
    }

    @Test
    fun outgoingAuthenticationErrorOpensOutgoingSettings() {
        assertSettingsIntent(incoming = false, expectedPath = "outgoing")
    }

    private fun assertSettingsIntent(incoming: Boolean, expectedPath: String) {
        val application = RuntimeEnvironment.getApplication()
        val accountId = AccountIdFactory.of("752a2015-c321-43eb-9ac9-235ea10f0836")
        val accountNumber = 42
        val koin = startKoin {
            androidContext(application)
            modules(appCompositionModule, module { single<Logger> { TestLogger() } })
        }.koin

        try {
            val pending = runBlocking {
                val notification = AuthenticationErrorNotification(accountId, "Example", accountNumber, incoming)
                val action = notification.actions.single { it !is NotificationAction.Tap }
                val creator = koin.get<NotificationActionCreator<SystemNotification>>(
                    named(NotificationActionCreator.TypeQualifier.System),
                )
                requireNotNull(creator.create(notification, action).pendingIntent)
            }

            val shadow = shadowOf(pending)
            assertEquals(accountNumber, shadow.requestCode)
            assertTrue(pending.isImmutable)
            assertTrue(shadow.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)
            val intent = shadow.savedIntent
            assertEquals(ComponentName(application, FeatureLauncherActivity::class.java), intent.component)
            assertEquals("app://account/edit/$expectedPath/$accountId", intent.dataString)
            assertEquals(0, intent.flags)
            assertNull(intent.extras)
        } finally {
            stopKoin()
        }
    }
}
