package app.smallthings.email.legacy.ui.settings.account

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.LegacyMailJobManager
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.specialFolderAssignment
import app.smallthings.email.legacy.mailstore.SpecialFolderAssignment
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.ui.settings.settingsUiModule
import java.util.concurrent.ExecutorService
import net.thunderbird.components.core.logging.Logger
import org.junit.Test
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions

class AccountSettingsDataStoreTest {
    private val account = UiFakeLegacyAccount.create(name = "Old name")
    private val accountManager = FailingSaveAccountManager(listOf(account))

    private var storedSubscribedFoldersOnlyOnRefresh: Boolean? = null
    private val messagingController = mock<MessagingController> {
        on { refreshFolderList(account.id) } doAnswer {
            storedSubscribedFoldersOnlyOnRefresh = accountManager.findById(account.id)?.isSubscribedFoldersOnly
        }
    }

    private var scheduledAccount: LegacyAccount? = null
    private val jobManager = mock<LegacyMailJobManager> {
        on { scheduleMailSync(any()) } doAnswer { scheduledAccount = it.getArgument(0) }
    }

    private val notificationChannels = mock<NotificationChannelManager>()

    private val testSubject = AccountSettingsDataStore(
        accountManager = accountManager,
        executorService = DirectExecutorService(),
        account = account,
        jobManager = lazyOf(jobManager),
        notificationChannelManager = notificationChannels,
        notificationController = mock(),
        messagingController = messagingController,
        logger = TestLogger(),
    )

    @Test
    fun `retired settings do not stage account changes`() {
        accountManager.failingSaveCount = 1
        val retiredChoices = mapOf(
            "account_display_count" to "100",
            "account_message_age" to "7",
            "account_autodownload_size" to "32768",
            "delete_policy" to "NEVER",
            "idle_refresh_period" to "6",
            "message_format" to "TEXT",
            "account_quote_prefix" to "|",
        )
        for ((key, value) in retiredChoices) {
            assertThat(testSubject.getString(key, null)).isNull()
            testSubject.putString(key, value)
        }
        testSubject.putBoolean("mark_message_as_read_on_view", false)

        assertThat(accountManager.failingSaveCount).isEqualTo(1)
        assertThat(testSubject.bindOverview(account)).isEqualTo(account)
        assertThat(accountManager.findById(account.id)).isEqualTo(account)
    }

    @Test
    fun `read-only settings expose legacy values without staging writes`() {
        val legacy = account.copy(isSyncRemoteDeletions = false, isUploadSentMessages = false, maxPushFolders = 50)
        testSubject.bindOverview(legacy)
        accountManager.failingSaveCount = 1

        testSubject.putBoolean("account_sync_remote_deletetions", true)
        testSubject.putBoolean("upload_sent_messages", true)
        testSubject.putString("max_push_folders", "1000")

        assertThat(accountManager.failingSaveCount).isEqualTo(1)
        assertThat(testSubject.getBoolean("account_sync_remote_deletetions", true)).isFalse()
        assertThat(testSubject.getBoolean("upload_sent_messages", true)).isFalse()
        assertThat(testSubject.getString("max_push_folders", null)).isEqualTo("50")
        assertThat(testSubject.bindOverview(legacy)).isEqualTo(legacy)
    }

    @Test
    fun `unversioned folder choices do not stage account changes`() {
        accountManager.failingSaveCount = 1
        val folderKeys = listOf("auto_select_folder", "archive_folder", "drafts_folder", "sent_folder", "spam_folder", "trash_folder")
        for (key in folderKeys) {
            testSubject.putString(key, "MANUAL|42")
        }

        assertThat(accountManager.failingSaveCount).isEqualTo(1)
        assertThat(testSubject.bindOverview(account)).isEqualTo(account)
        assertThat(accountManager.findById(account.id)).isEqualTo(account)
    }

    @Test
    fun `explicit no folder clears the pending imported auto-expand choice`() {
        val imported = requireNotNull(accountManager.updateSync(account.id) { it.copy(importedAutoExpandFolder = "Imported") })
        testSubject.bindOverview(imported)
        val displayed = SpecialFolderAssignment(imported.autoExpandFolderId, SpecialFolderSelection.MANUAL, imported.importedAutoExpandFolder)
        val noFolder = FolderListPreference.MANUAL_PREFIX + FolderListPreference.NO_FOLDER_VALUE

        testSubject.setFolderChoice(null, noFolder, imported.lastFolderListRefreshTime, displayed)

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::autoExpandFolderId).isNull()
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `pending trash import survives display and can be replaced by explicit no folder`() {
        val imported = checkNotNull(accountManager.updateSync(account.id) {
            it.copy(importedTrashFolder = "Deleted Items", trashFolderSelection = SpecialFolderSelection.MANUAL,
                importedDraftsFolder = "Entwürfe")
        })
        testSubject.bindOverview(imported)
        val pending = requireNotNull(testSubject.getString("trash_folder", null))
        val displayed = imported.specialFolderAssignment(FolderType.TRASH)
        assertThat(pending).isEqualTo(FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE)
        testSubject.setFolderChoice(FolderType.TRASH, pending, imported.lastFolderListRefreshTime, displayed)
        assertThat(accountManager.findById(account.id)?.importedTrashFolder).isEqualTo("Deleted Items")

        val noFolder = FolderListPreference.MANUAL_PREFIX + FolderListPreference.NO_FOLDER_VALUE
        testSubject.setFolderChoice(FolderType.TRASH, noFolder, imported.lastFolderListRefreshTime, displayed)

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::importedTrashFolder).isNull()
            prop(LegacyAccount::trashFolderId).isNull()
            prop(LegacyAccount::trashFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
            prop(LegacyAccount::importedDraftsFolder).isEqualTo("Entwürfe")
        }
    }

    @Test
    fun `stale role and auto-select commits preserve newer assignments at the same refresh time`() {
        val shown = account.specialFolderAssignment(FolderType.TRASH)
        val initial = SpecialFolderAssignment(account.autoExpandFolderId, SpecialFolderSelection.MANUAL, account.importedAutoExpandFolder)
        val newer = requireNotNull(accountManager.updateSync(account.id) {
            it.copy(importedTrashFolder = "New pending trash", importedAutoExpandFolder = "New pending startup")
        })

        testSubject.setFolderChoice(FolderType.TRASH, "MANUAL|42", account.lastFolderListRefreshTime, shown)
        testSubject.setFolderChoice(null, "MANUAL|42", account.lastFolderListRefreshTime, initial)

        assertThat(accountManager.findById(account.id)).isEqualTo(newer)
    }

    @Test
    fun `renaming account updates name and profile name before saving`() {
        // Act
        testSubject.putString("account_description", "New name")

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::name).isEqualTo("New name")
            prop("profileName") { it.profile.name }.isEqualTo("New name")
        }
        assertThat(testSubject.getString("account_description", "")).isEqualTo("New name")
    }

    @Test
    fun `observing another account edit keeps an overview change waiting to be saved`() {
        accountManager.failingSaveCount = 1
        testSubject.putString("account_description", "Pending name")
        val changed = requireNotNull(accountManager.updateSync(account.id) { it.copy(showPictures = ShowPictures.ALWAYS) })

        val displayed = testSubject.bindOverview(changed)

        assertThat(displayed.profile.name).isEqualTo("Pending name")
        assertThat(testSubject.getString("show_pictures_enum", null)).isEqualTo(ShowPictures.ALWAYS.name)
        assertThat(accountManager.findById(account.id)?.name).isEqualTo(account.name)
        testSubject.putBoolean("account_hide_timezone", true)
        assertThat(accountManager.findById(account.id)?.name).isEqualTo("Pending name")
        assertThat(accountManager.findById(account.id)?.showPictures).isEqualTo(ShowPictures.ALWAYS)
    }

    @Test
    fun `saving a setting should keep account changes made elsewhere after the screen was opened`() {
        // Arrange
        accountManager.updateSync(account.id) {
            it.copy(
                oAuthState = "refreshed-oauth-state",
                openPgpProvider = "org.sufficientlysecure.keychain",
                inboxFolderId = INBOX_FOLDER_ID,
                messagesNotificationChannelVersion = 3,
            )
        }

        // Act
        testSubject.putBoolean("account_notify", true)

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::isNotifyNewMail).isTrue()
            prop(LegacyAccount::oAuthState).isEqualTo("refreshed-oauth-state")
            prop(LegacyAccount::openPgpProvider).isEqualTo("org.sufficientlysecure.keychain")
            prop(LegacyAccount::inboxFolderId).isEqualTo(INBOX_FOLDER_ID)
            prop(LegacyAccount::messagesNotificationChannelVersion).isEqualTo(3)
        }
    }

    @Test
    fun `saving several settings should keep all of them`() {
        // Act
        testSubject.putString("show_pictures_enum", ShowPictures.ALWAYS.name)
        testSubject.putString("account_remote_search_num_results", "100")
        testSubject.putBoolean("account_notify", true)

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::showPictures).isEqualTo(ShowPictures.ALWAYS)
            prop(LegacyAccount::remoteSearchNumResults).isEqualTo(100)
            prop(LegacyAccount::isNotifyNewMail).isTrue()
        }
    }

    @Test
    fun `changing subscribed folders only should refresh the folder list after saving`() {
        // Act
        testSubject.putBoolean("subscribed_folders_only", true)

        // Assert
        assertThat(storedSubscribedFoldersOnlyOnRefresh).isNotNull().isTrue()
    }

    @Test
    fun `changing the check frequency should reschedule mail sync with the saved account`() {
        // Arrange
        accountManager.updateSync(account.id) { it.copy(lastSyncTime = LAST_SYNC_TIME) }

        // Act
        testSubject.putString("account_check_frequency", "30")

        // Assert
        assertThat(scheduledAccount).isNotNull().all {
            prop(LegacyAccount::automaticCheckIntervalMinutes).isEqualTo(30)
            prop(LegacyAccount::lastSyncTime).isEqualTo(LAST_SYNC_TIME)
        }
    }

    @Test
    fun `the settings factory defers and retries scheduler resolution after saving`() {
        var schedulerResolutions = 0
        val dependencies = module {
            single<LegacyAccountManager> { accountManager }
            single<ExecutorService>(named("SaveSettingsExecutorService")) { DirectExecutorService() }
            single { notificationChannels }
            single<NotificationController> { mock() }
            single { messagingController }
            single<Logger> { TestLogger() }
            single {
                schedulerResolutions++
                val interval = accountManager.findById(account.id)?.automaticCheckIntervalMinutes
                if (schedulerResolutions == 1) {
                    assertThat(interval).isEqualTo(30)
                    error("Simulated scheduler resolution failure")
                }
                assertThat(interval).isEqualTo(45)
                // Simulate an independent account change during the first successful scheduler resolution.
                accountManager.updateSync(account.id) { it.copy(automaticCheckIntervalMinutes = 60) }
                jobManager
            }
        }
        val app = koinApplication { modules(settingsUiModule, dependencies) }
        try {
            val dataStore = app.koin.get<AccountSettingsDataStoreFactory>().create(account)
            val initial = dataStore.getString("account_check_frequency", null)
            assertThat(initial).isEqualTo(account.automaticCheckIntervalMinutes.toString())
            assertThat(schedulerResolutions).isEqualTo(0)

            dataStore.putString("account_check_frequency", initial)
            assertThat(schedulerResolutions).isEqualTo(0)

            accountManager.failingSaveCount = 1
            dataStore.putString("account_check_frequency", "30")
            assertThat(accountManager.findById(account.id)?.automaticCheckIntervalMinutes)
                .isEqualTo(account.automaticCheckIntervalMinutes)
            assertThat(schedulerResolutions).isEqualTo(0)
            assertThat(scheduledAccount).isNull()

            dataStore.putBoolean("subscribed_folders_only", true)

            assertThat(schedulerResolutions).isEqualTo(1)
            assertThat(accountManager.findById(account.id)?.automaticCheckIntervalMinutes).isEqualTo(30)
            assertThat(storedSubscribedFoldersOnlyOnRefresh).isNotNull().isTrue()
            assertThat(scheduledAccount).isNull()

            // A later save must retry scheduling using the current account, without replaying earlier edits.
            accountManager.updateSync(account.id) { it.copy(automaticCheckIntervalMinutes = 45) }
            dataStore.putBoolean("account_notify", true)

            assertThat(schedulerResolutions).isEqualTo(2)
            val savedAccount = requireNotNull(accountManager.findById(account.id))
            assertThat(savedAccount.automaticCheckIntervalMinutes).isEqualTo(60)
            assertThat(scheduledAccount).isEqualTo(savedAccount)
            verify(jobManager).scheduleMailSync(savedAccount)
            verify(messagingController).refreshFolderList(account.id)
        } finally {
            app.close()
        }
    }

    @Test
    fun `a failed save should keep the change and its follow-up action for the next save`() {
        // Arrange
        accountManager.failingSaveCount = 1
        testSubject.putBoolean("subscribed_folders_only", true)
        assertThat(accountManager.findById(account.id)).isNotNull()
            .prop(LegacyAccount::isSubscribedFoldersOnly).isFalse()
        assertThat(storedSubscribedFoldersOnlyOnRefresh).isNull()

        // Act
        testSubject.putBoolean("account_notify", true)

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::isSubscribedFoldersOnly).isTrue()
            prop(LegacyAccount::isNotifyNewMail).isTrue()
        }
        assertThat(storedSubscribedFoldersOnlyOnRefresh).isNotNull().isTrue()
    }

    @Test
    fun `privacy flags survive a failed save without overwriting a newer OAuth state`() {
        accountManager.failingSaveCount = 1

        testSubject.putBoolean("account_hide_mail_client", true)
        assertThat(testSubject.getBoolean("account_hide_mail_client", false)).isTrue()
        assertThat(accountManager.findById(account.id)).isNotNull()
            .prop(LegacyAccount::isHideUserAgent).isFalse()

        accountManager.updateSync(account.id) { it.copy(oAuthState = "newer-oauth-state") }
        testSubject.putBoolean("account_hide_timezone", true)

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::isHideUserAgent).isTrue()
            prop(LegacyAccount::isHideTimeZone).isTrue()
            prop(LegacyAccount::oAuthState).isEqualTo("newer-oauth-state")
        }
        assertThat(testSubject.getBoolean("account_hide_timezone", false)).isTrue()

        testSubject.putBoolean("account_hide_mail_client", false)
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::isHideUserAgent).isFalse()
            prop(LegacyAccount::isHideTimeZone).isTrue()
            prop(LegacyAccount::oAuthState).isEqualTo("newer-oauth-state")
        }
    }

    @Test
    fun `Android channel changes rebind without writing and preserve unedited settings on next edit`() {
        val observed = account.notificationSettings.copy(
            isRingEnabled = true,
            ringtone = SYSTEM_SOUND,
            light = NotificationLight.Disabled,
            vibration = NotificationVibration(true, VibratePattern.Default, 2),
        )

        assertThat(testSubject.bindNotificationChannel(account, observed)).isEqualTo(observed)
        assertThat(testSubject.getString("account_ringtone", null)).isEqualTo(SYSTEM_SOUND)
        assertThat(testSubject.getString("notification_light", null)).isEqualTo(observed.light.name)
        assertThat(testSubject.getString("account_combined_vibration", null)).isEqualTo("true|Default|2")
        assertThat(accountManager.findById(account.id)?.notificationSettings).isEqualTo(account.notificationSettings)
        verifyNoInteractions(notificationChannels)

        testSubject.putString("account_ringtone", "")

        val expected = observed.copy(isRingEnabled = false, ringtone = null)
        assertThat(accountManager.findById(account.id)?.notificationSettings).isEqualTo(expected)
        assertThat(testSubject.getString("account_ringtone", null)).isNull()
        verify(notificationChannels).recreateMessagesNotificationChannel(account.id)
    }

    @Test
    fun `combined vibration keeps the legacy value without its old preference dialog`() {
        val key = "account_combined_vibration"
        val initial = testSubject.getString(key, null)
        for (bad in listOf("true", "true|unknown|3", "true|Pattern4|not-a-number")) {
            assertThat(runCatching { testSubject.putString(key, bad) }.isFailure).isTrue()
            assertThat(testSubject.getString(key, null)).isEqualTo(initial)
        }
        verifyNoInteractions(notificationChannels)
        testSubject.putString(key, "TRUE|Pattern4|3")
        assertThat(testSubject.getString(key, null)).isEqualTo("true|Pattern4|3")
        assertThat(accountManager.findById(account.id)?.notificationSettings?.vibration)
            .isEqualTo(NotificationVibration(true, VibratePattern.Pattern4, 3))
    }

    @Test
    fun `recorded channel projection cannot overwrite a later channel generation`() {
        val observed = account.notificationSettings.copy(isRingEnabled = true, ringtone = SYSTEM_SOUND)
        testSubject.bindNotificationChannel(account, observed)
        val newer = account.notificationSettings.copy(isRingEnabled = true, ringtone = NEWER_SOUND)
        accountManager.updateSync(account.id) {
            it.copy(
                messagesNotificationChannelVersion = it.messagesNotificationChannelVersion + 1,
                notificationSettings = newer,
            )
        }

        testSubject.putString("notification_light", NotificationLight.White.name)

        val current = requireNotNull(accountManager.findById(account.id))
        assertThat(current.notificationSettings).isEqualTo(newer.copy(light = NotificationLight.White))
    }

    @Test
    fun `channel rebind does not replace an app edit waiting for a successful write`() {
        accountManager.failingSaveCount = 1
        testSubject.putString("account_ringtone", NEWER_SOUND)

        val observed = account.notificationSettings.copy(isRingEnabled = true, ringtone = SYSTEM_SOUND)
        assertThat(testSubject.bindNotificationChannel(account, observed).ringtone).isEqualTo(NEWER_SOUND)
        verifyNoInteractions(notificationChannels)

        testSubject.putBoolean("account_notify", true)

        val current = requireNotNull(accountManager.findById(account.id))
        assertThat(current.notificationSettings.ringtone).isEqualTo(NEWER_SOUND)
        verify(notificationChannels).recreateMessagesNotificationChannel(account.id)
    }

    private companion object {
        const val LAST_SYNC_TIME = 1_700_000_000_000L
        const val INBOX_FOLDER_ID = 42L
        const val SYSTEM_SOUND = "content://test.example.invalid/system"
        const val NEWER_SOUND = "content://test.example.invalid/newer"
    }

    /** Fake account manager whose next [failingSaveCount] saves fail, like a storage commit that doesn't succeed. */
    private class FailingSaveAccountManager(accounts: List<LegacyAccount>) : FakeLegacyAccountManager(accounts) {
        var failingSaveCount = 0

        override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
            if (failingSaveCount > 0) {
                failingSaveCount--
                error("Simulated save failure")
            }
            return super.updateSync(accountId, transform)
        }
    }
}
