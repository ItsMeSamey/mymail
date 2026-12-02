package app.smallthings.email.legacy.ui.settings.general

import android.os.Looper
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangePublisher
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.core.preference.interaction.ReaderReplyForwardMode
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.LegacyUiTestApp
import app.smallthings.email.legacy.notification.NotificationController
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.component.inject
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(application = InteractionChoiceImportTestApp::class)
class InteractionChoiceImportTest : LegacyUiRobolectricTest() {
    @After
    fun drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun staleWheelCannotReplaceImportedChoiceBeforeBrokerPublication() {
        val journal: PendingPreferenceWrites by inject()
        val storage: StorageProvider by inject()
        val broker: PreferenceChangePublisher by inject()
        val store: GeneralSettingsDataStore by inject()
        val key = InteractionSettingKey.MessageViewPostDeleteAction.value
        val field = "post_remove_navigation"
        val original = PostRemoveNavigation.ReturnToMessageList.name
        val imported = PostRemoveNavigation.ShowNextMessage.name
        val requested = PostRemoveNavigation.ShowPreviousMessage.name
        assertEquals(original, store.getString(field, null))

        // The import owner commits and refreshes the journal before it publishes the subgroup notification.
        val editor = storage.createStorageEditor().putString(key, imported)
        assertTrue(journal.commitImport(setOf(key), editor::commit) {})
        assertEquals(imported, storage.storage.getString(key))
        store.commitInteractionChoice(field, original, requested)
        assertEquals("Wheel must immediately rebind the committed import", imported, store.getString(field, null))
        broker.publish(PreferenceScope.INTERACTION)
        assertEquals(imported, store.getString(field, null))

        store.commitInteractionChoice(field, imported, requested)
        assertEquals(requested, store.getString(field, null))
    }

    @Test
    fun unknownStoredReaderModeDefaultsToMenuAndCanBeReplaced() {
        val journal: PendingPreferenceWrites by inject()
        val storage: StorageProvider by inject()
        val broker: PreferenceChangePublisher by inject()
        val store: GeneralSettingsDataStore by inject()
        val key = InteractionSettingKey.ReaderReplyForwardMode.value
        val choice = READER_REPLY_FORWARD_MODE_PREFERENCE
        val menu = ReaderReplyForwardMode.Menu.name
        val direct = ReaderReplyForwardMode.TapPrimaryHoldAlternate.name

        val editor = storage.createStorageEditor().putString(key, "future-mode")
        assertThat(journal.commitImport(setOf(key), editor::commit) {}).isTrue()
        broker.publish(PreferenceScope.INTERACTION)
        assertThat(store.getString(choice, null)).isEqualTo(menu)

        store.commitInteractionChoice(choice, menu, direct)
        assertThat(store.getString(choice, null)).isEqualTo(direct)
    }
}

class InteractionChoiceImportTestApp : LegacyUiTestApp() {
    override fun onCreate() {
        val notificationsRestored = CountDownLatch(1)
        val startupModule = module {
            single<NotificationController> {
                mock {
                    on { restoreNewMailNotifications(any()) } doAnswer {
                        notificationsRestored.countDown()
                    }
                }
            }
        }
        startTestApplication(listOf(startupModule))
        // Core starts restoration on IO. Wait for it to resolve its dependencies while Koin is open.
        check(notificationsRestored.await(10, TimeUnit.SECONDS)) { "Notification restoration did not finish" }
    }
}
