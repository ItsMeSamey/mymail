package app.smallthings.email.core.preference

import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.debugging.DefaultDebuggingSettingsPreferenceManager
import app.smallthings.email.core.preference.debugging.DebuggingSettings
import app.smallthings.email.core.preference.display.coreSettings.DefaultDisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.display.visualSettings.DefaultDisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.DefaultMessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.interaction.DefaultInteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.network.DefaultNetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.notification.DefaultNotificationPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.ToggleableLogger
import net.thunderbird.components.core.logging.testing.TestLogger

class FixedSettingsPolicyTest {
    @Test
    fun `compose and stars remain visible after old storage direct saves and preference reload`() = runTest {
        val disabled = mapOf(
            "showComposeButtonOnMessageList" to "false",
            "showStarredCount" to "false",
            "messageListStars" to "false",
        )
        val provider = TestStorageProvider(disabled)
        val manager = DefaultDisplayInboxSettingsPreferenceManager(
            TestLogger(), provider, StandardTestDispatcher(testScheduler), this, DefaultPreferenceChangeBroker(),
        )
        assertEquals(DisplayInboxSettings(), manager.getConfig())

        val expected = DisplayInboxSettings(isMessageListSenderAboveSubject = true, isThreadedViewEnabled = false)
        manager.save(expected)
        assertEquals(expected, manager.getConfig())
        assertEquals(disabled, provider.values)
        testScheduler.runCurrent()
        disabled.keys.forEach { assertEquals("true", provider.values[it]) }
        assertEquals("true", provider.values["messageListSenderAboveSubject"])
        assertEquals("false", provider.values["isThreadedViewEnabled"])
        assertEquals(expected, manager.getConfig())

        provider.values.putAll(disabled)
        manager.receive(PreferenceScope.DISPLAY_INBOX)
        assertEquals(expected, manager.getConfig())

        // Saving unchanged supported choices must still repair an old snapshot through the journal.
        manager.saveChanges(expected, expected)
        assertEquals("false", provider.values["showStarredCount"])
        testScheduler.runCurrent()
        disabled.keys.forEach { assertEquals("true", provider.values[it]) }
    }

    @Test
    fun `legacy reader shortcuts normalize on save and preserve independent auto-fit`() = runTest {
        val obsolete = mapOf(
            "messageViewDeleteActionVisible" to "false", "messageViewArchiveActionVisible" to "true",
            "messageViewMoveActionVisible" to "true", "messageViewCopyActionVisible" to "true",
            "messageViewSpamActionVisible" to "true",
        )
        val provider = TestStorageProvider(obsolete + ("autofitWidth" to "false"))
        val logger = TestLogger()
        val broker = DefaultPreferenceChangeBroker()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val list = DefaultMessageListPreferencesManager(logger, provider, broker, dispatcher, backgroundScope)
        val manager = DefaultDisplayVisualSettingsPreferenceManager(logger, provider, list, dispatcher, backgroundScope, broker)
        manager.saveVisualSettings(manager.getConfig())
        testScheduler.runCurrent()
        for ((key, oldValue) in obsolete) {
            val expected = (!oldValue.toBooleanStrict()).toString()
            assertEquals(expected, provider.values[key])
            assertEquals(expected, FixedSettingsPolicy.storageValues(false)[key])
        }
        assertFalse(manager.getConfig().isAutoFitWidth)
    }

    @Test
    fun `visual settings ignore legacy animation values and repair them on an unchanged save`() = runTest {
        val provider = TestStorageProvider(mapOf("autofitWidth" to "false", "animations" to "OFF"))
        val logger = TestLogger()
        val broker = DefaultPreferenceChangeBroker()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val list = DefaultMessageListPreferencesManager(logger, provider, broker, dispatcher, backgroundScope)
        val manager = DefaultDisplayVisualSettingsPreferenceManager(logger, provider, list, dispatcher, backgroundScope, broker)
        val supported = manager.getConfig()
        assertFalse(supported.isAutoFitWidth)

        for (old in listOf("OFF", "ON", "true", "unknown")) {
            provider.values["animations"] = old
            manager.receive(PreferenceScope.DISPLAY_VISUAL)
            assertEquals(supported, manager.getConfig())
            manager.saveVisualSettingsChanges(supported, supported)
            assertEquals(old, provider.values["animations"])
            testScheduler.runCurrent()
            assertEquals("FOLLOW_SYSTEM", provider.values["animations"])
            assertEquals("false", provider.values["autofitWidth"])
        }
    }

    @Test
    fun `reader keeps proportional fonts and prefers HTML despite old settings`() = runTest {
        val old = mapOf(
            "messageViewFixedWidthFont" to "true", "messageViewBodyContentType" to "TEXT_PLAIN",
            "drawerExpandAllFolder" to "true", "autofitWidth" to "false",
        )
        val provider = TestStorageProvider(old)
        val logger = TestLogger()
        val broker = DefaultPreferenceChangeBroker()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val list = DefaultMessageListPreferencesManager(logger, provider, broker, dispatcher, backgroundScope)
        val manager = DefaultDisplayVisualSettingsPreferenceManager(
            logger, provider, list, dispatcher, backgroundScope, broker,
        )
        val config = manager.getConfig()
        assertTrue(config.drawerExpandAllFolder)
        assertFalse(config.isAutoFitWidth)
        manager.saveVisualSettingsChanges(config, config)
        assertEquals(old, provider.values)
        testScheduler.runCurrent()
        assertEquals("false", provider.values["messageViewFixedWidthFont"])
        assertEquals("TEXT_HTML", provider.values["messageViewBodyContentType"])
        assertEquals("true", provider.values["drawerExpandAllFolder"])
        assertEquals("false", provider.values["autofitWidth"])

        val edited = config.copy(drawerExpandAllFolder = false)
        manager.saveVisualSettingsChanges(config, edited)
        testScheduler.runCurrent()
        assertEquals(edited, manager.getConfig())
        assertEquals("false", provider.values["drawerExpandAllFolder"])
        assertEquals("false", provider.values["messageViewFixedWidthFont"])
        assertEquals("TEXT_HTML", provider.values["messageViewBodyContentType"])
    }

    @Test
    fun `old unread background choice cannot change the message list appearance`() = runTest {
        val key = "isUseBackgroundAsUnreadIndicator"
        val provider = TestStorageProvider(mapOf(key to "false"))
        val manager = DefaultMessageListPreferencesManager(
            TestLogger(), provider, DefaultPreferenceChangeBroker(), StandardTestDispatcher(testScheduler), this,
        )
        val initial = manager.getConfig()
        for (value in listOf("true", "false")) {
            provider.values[key] = value
            manager.receive(PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST)
            assertEquals(initial, manager.getConfig())
        }
        manager.save(initial.copy(previewLines = 4))
        testScheduler.runCurrent()
        assertEquals("true", provider.values[key])
        assertEquals("4", provider.values["messageListPreviewLines"])
    }

    @Test
    fun `old monochrome choice is repaired without turning contact photos back on`() = runTest {
        val provider = TestStorageProvider(mapOf("colorizeMissingContactPictures" to "false", "showContactPicture" to "false"))
        val manager = DefaultMessageListPreferencesManager(
            TestLogger(), provider, DefaultPreferenceChangeBroker(), StandardTestDispatcher(testScheduler), this,
        )
        assertFalse(manager.getConfig().isShowContactPicture)
        manager.save(manager.getConfig())
        testScheduler.runCurrent()
        assertEquals("true", provider.values["colorizeMissingContactPictures"])
        assertEquals("false", provider.values["showContactPicture"])
    }

    @Test
    fun `an inactive backup contact color neither changes display preferences nor gets overwritten`() = runTest {
        val provider = TestStorageProvider(mapOf("changeRegisteredNameColor" to "true", "registeredNameColor" to "-65536"))
        val manager = DefaultMessageListPreferencesManager(
            TestLogger(), provider, DefaultPreferenceChangeBroker(), StandardTestDispatcher(testScheduler), this,
        )
        val edited = manager.getConfig().copy(previewLines = 4)
        manager.save(edited)
        assertEquals("true", provider.values["changeRegisteredNameColor"])
        assertEquals("-65536", provider.values["registeredNameColor"])
        assertEquals(edited, manager.getConfig())

        // A compatible storage update may contain non-opaque ARGB while a list edit is pending.
        provider.values["registeredNameColor"] = 0x12345678.toString()
        manager.receive(PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST)
        assertEquals(edited, manager.getConfig())
        testScheduler.runCurrent()
        assertEquals("4", provider.values["messageListPreviewLines"])
        assertEquals(edited, manager.getConfig())
        assertEquals("false", provider.values["changeRegisteredNameColor"])
        assertEquals(0x12345678.toString(), provider.values["registeredNameColor"])
    }

    @Test
    fun `legacy density is ignored by the inbox and normalized by saves`() = runTest {
        val key = "messageListDensity"
        val oldStorage = mapOf(
            key to "Relaxed",
            "changeRegisteredNameColor" to "false",
            "colorizeMissingContactPictures" to "true",
            "isUseBackgroundAsUnreadIndicator" to "true",
            "showContactPicture" to "true",
        )
        val provider = TestStorageProvider(oldStorage)
        val manager = DefaultMessageListPreferencesManager(
            TestLogger(), provider, DefaultPreferenceChangeBroker(), StandardTestDispatcher(testScheduler), this,
        )
        val initial = manager.getConfig()
        assertEquals(DisplayMessageListSettings(), initial)
        assertEquals(oldStorage, provider.values)

        manager.save(initial)
        assertEquals(oldStorage, provider.values)
        testScheduler.runCurrent()
        assertEquals(oldStorage + (key to "Compact"), provider.values)
        assertEquals(initial, manager.getConfig())

        provider.values[key] = "Default"
        manager.receive(PreferenceScope.ALL)
        assertEquals(initial, manager.getConfig())
        manager.saveChanges(initial, initial.copy(previewLines = 4))
        provider.values["showContactPicture"] = "false"
        manager.receive(PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST)
        testScheduler.runCurrent()
        assertEquals("Compact", provider.values[key])
        assertEquals("4", provider.values["messageListPreviewLines"])
        assertEquals("false", provider.values["showContactPicture"])
        assertEquals(initial.copy(previewLines = 4, isShowContactPicture = false), manager.getConfig())
    }

    @Test
    fun `theme switches are immediately visible and a refresh cannot revert a pending selection`() = runTest {
        val provider = TestStorageProvider(mapOf("theme" to "DARK", "language" to "fr"))
        val broker = DefaultPreferenceChangeBroker()
        val manager = DefaultDisplayCoreSettingsPreferenceManager(
            TestLogger(), provider, StandardTestDispatcher(testScheduler), this, broker,
        )
        val initial = manager.getConfig()
        assertEquals(AppTheme.DARK, initial.appTheme)
        manager.save(initial.copy(appTheme = AppTheme.FOLLOW_SYSTEM))
        assertEquals(AppTheme.FOLLOW_SYSTEM, manager.getConfigFlow().first().appTheme)
        manager.save(initial.copy(appTheme = AppTheme.LIGHT))
        broker.publish(PreferenceScope.ALL)
        assertEquals(AppTheme.LIGHT, manager.getConfig().appTheme)
        assertEquals("DARK", provider.values["theme"])

        testScheduler.runCurrent()
        assertEquals("LIGHT", provider.values["theme"])
        assertEquals("", provider.values["language"])
        manager.save(manager.getConfig().copy(appTheme = AppTheme.DARK))
        // A historic language override must not displace the pending theme.
        provider.values["language"] = "de"
        manager.reloadImported(setOf(DisplayCoreSettingKey.AppLanguage))
        broker.publish(PreferenceScope.DISPLAY_CORE)
        testScheduler.runCurrent()
        assertEquals(AppTheme.DARK, manager.getConfig().appTheme)
        assertEquals("DARK", provider.values["theme"])
        assertEquals("", provider.values["language"])

        manager.save(manager.getConfig().copy(appTheme = AppTheme.LIGHT))
        provider.values["theme"] = "FOLLOW_SYSTEM"
        manager.reloadImported(setOf(DisplayCoreSettingKey.Theme))
        testScheduler.runCurrent()
        assertEquals(AppTheme.FOLLOW_SYSTEM, manager.getConfig().appTheme)
        assertEquals("FOLLOW_SYSTEM", provider.values["theme"])
        assertEquals("", provider.values["language"])
    }

    @Test
    fun `theme overrides cannot be restored by old storage or direct saves`() = runTest {
        val historical = mapOf(
            "messageViewTheme" to "DARK", "messageComposeTheme" to "LIGHT",
            "fixedMessageViewTheme" to "false", "language" to "de",
        )
        val provider = TestStorageProvider(historical)
        val manager = DefaultDisplayCoreSettingsPreferenceManager(
            TestLogger(), provider, StandardTestDispatcher(testScheduler), this, DefaultPreferenceChangeBroker(),
        )
        assertEquals(DisplayCoreSettings(AppTheme.FOLLOW_SYSTEM), manager.getConfig())
        assertEquals(historical, provider.values) // Loading old settings alone does not rewrite them.
        manager.save(DisplayCoreSettings(appTheme = AppTheme.DARK))
        testScheduler.runCurrent()
        assertEquals("DARK", provider.values["theme"])
        assertEquals("USE_GLOBAL", provider.values["messageViewTheme"])
        assertEquals("USE_GLOBAL", provider.values["messageComposeTheme"])
        assertEquals("true", provider.values["fixedMessageViewTheme"])
        assertEquals("", provider.values["language"])
        val exported = FixedSettingsPolicy.storageValues(isDebugBuild = false)
        historical.keys.forEach { assertEquals(exported[it], provider.values[it]) }
    }

    @Test
    fun `legacy master sync and volume keys normalize without changing account scheduling`() = runTest {
        val provider = TestStorageProvider(
            mapOf(
                "backgroundOperations" to "NEVER",
                "useVolumeKeysForNavigation" to "true",
                "account.pollInterval" to "-1",
            ),
        )
        val broker = DefaultPreferenceChangeBroker()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val network = DefaultNetworkSettingsPreferenceManager(TestLogger(), provider, dispatcher, this, broker)
        val interaction = DefaultInteractionSettingsPreferenceManager(TestLogger(), provider, dispatcher, this, broker)
        assertEquals(BackgroundOps.ALWAYS, network.getConfig().backgroundOps)
        val initial = interaction.getConfig()
        assertEquals(InteractionSettings(), initial)
        assertEquals("true", provider.values["useVolumeKeysForNavigation"])
        assertEquals(PreferenceScope.INTERACTION, getPreferenceScope("useVolumeKeysForNavigation"))

        interaction.saveChanges(initial, initial)
        testScheduler.runCurrent()
        assertEquals("false", provider.values["useVolumeKeysForNavigation"])

        network.save(NetworkSettings(backgroundOps = BackgroundOps.NEVER))
        interaction.save(initial.copy(isConfirmDelete = true))
        testScheduler.runCurrent()
        assertEquals("ALWAYS", provider.values["backgroundOperations"])
        assertEquals("false", provider.values["useVolumeKeysForNavigation"])
        assertEquals("-1", provider.values["account.pollInterval"])
        assertTrue(interaction.getConfig().isConfirmDelete)
    }

    @Test
    fun `release canonicalization disables imported logging while preserving wire keys and account values`() {
        val imported = mutableMapOf(
            "enableDebugLogging" to "true",
            "enableSyncDebugLogging" to "true",
            "enableSensitiveLogging" to "true",
            "messageViewTheme" to "DARK",
            "backgroundOperations" to "NEVER",
            "account.pollInterval" to "-1",
            "theme" to "DARK",
        )
        imported.putAll(FixedSettingsPolicy.storageValues(isDebugBuild = false))
        assertEquals("false", imported["enableDebugLogging"])
        assertEquals("false", imported["enableSyncDebugLogging"])
        assertEquals("false", imported["enableSensitiveLogging"])
        assertEquals("USE_GLOBAL", imported["messageViewTheme"])
        assertEquals("FOLLOW_SYSTEM", imported["animations"])
        assertEquals("ALWAYS", imported["backgroundOperations"])
        assertEquals("-1", imported["account.pollInterval"])
        assertEquals("DARK", imported["theme"])

        val enabled = DebuggingSettings(true, true, true)
        assertEquals(DebuggingSettings(false, false, false), FixedSettingsPolicy.normalize(enabled, false))
        assertEquals(DebuggingSettings(true, true, false), FixedSettingsPolicy.normalize(enabled, true))
        assertEquals("false", FixedSettingsPolicy.storageValues(true)["enableSensitiveLogging"])
        assertFalse(FixedSettingsPolicy.storageValues(true).containsKey("enableDebugLogging"))
        assertFalse(FixedSettingsPolicy.storageValues(true).containsKey("enableSyncDebugLogging"))
    }

    @Test
    fun `release manager rejects persisted imported and direct debug enabling at its logging sinks`() = runTest {
        val provider = TestStorageProvider(
            mapOf(
                "enableDebugLogging" to "true",
                "enableSyncDebugLogging" to "true",
                "enableSensitiveLogging" to "true",
            ),
        )
        var loggingEnabled = true
        var syncLoggingEnabled = true
        val loggingControl = object : LoggingControl by ToggleableLogger(delegate = TestLogger(), enabled = true) {
            override fun setEnabled(enabled: Boolean) { loggingEnabled = enabled }
        }
        val syncConfigurator = object : DebugLogConfigurator {
            override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) { syncLoggingEnabled = isSyncLoggingEnabled }
        }
        val manager = DefaultDebuggingSettingsPreferenceManager(
            logger = TestLogger(),
            storageProvider = provider,
            loggingControl = loggingControl,
            debugLogConfigurator = syncConfigurator,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            scope = this,
            platformConfigProvider = object : PlatformConfigProvider { override val isDebug = false },
            preferenceChangeBroker = DefaultPreferenceChangeBroker(),
        )
        assertFalse(loggingEnabled)
        assertFalse(syncLoggingEnabled)
        assertFalse(manager.getConfig().isSensitiveLoggingEnabled)

        manager.save(DebuggingSettings(true, true, true))
        testScheduler.runCurrent()
        assertEquals("false", provider.values["enableDebugLogging"])
        assertEquals("false", provider.values["enableSyncDebugLogging"])
        assertEquals("false", provider.values["enableSensitiveLogging"])

        provider.values["enableDebugLogging"] = "true"
        provider.values["enableSyncDebugLogging"] = "true"
        provider.values["enableSensitiveLogging"] = "true"
        manager.receive(PreferenceScope.ALL)
        assertFalse(loggingEnabled)
        assertFalse(syncLoggingEnabled)
        assertEquals(DebuggingSettings(false, false, false), manager.getConfig())
    }

    @Test
    fun `notification policy normalizes old storage without changing single message delete or inactive times`() = runTest {
        for (visibility in LockScreenNotificationVisibility.entries) {
            for (quickDelete in NotificationQuickDelete.entries) {
                val provider = TestStorageProvider(
                    mapOf(
                        "quietTimeEnabled" to "true",
                        "notificationDuringQuietTimeEnabled" to "false",
                        "isSummaryDeleteActionEnabled" to "false",
                        "showContactPictureInNotification" to "false",
                        "lockScreenNotificationVisibility" to visibility.name,
                        "notificationQuickDelete" to quickDelete.name,
                        "quietTimeStarts" to "23:45",
                        "quietTimeEnds" to "08:15",
                        "messageActionsCutoff" to "2",
                    ),
                )
                val manager = DefaultNotificationPreferenceManager(
                    TestLogger(), provider, StandardTestDispatcher(testScheduler), this, DefaultPreferenceChangeBroker(),
                )

                assertCanonicalNotifications(manager.getConfig())
                assertCanonicalNotifications(manager.getConfigFlow().first())
                assertEquals(quickDelete, manager.getConfig().notificationQuickDeleteBehaviour)
                assertEquals("23:45", manager.getConfig().quietTimeStarts)
                assertEquals("08:15", manager.getConfig().quietTimeEnds)
                assertEquals(2, manager.getConfig().messageActionsCutoff)
            }
        }
    }

    @Test
    fun `notification direct saves persist canonical choices and preserve supported action preferences`() = runTest {
        val provider = TestStorageProvider(emptyMap())
        val manager = DefaultNotificationPreferenceManager(
            TestLogger(), provider, StandardTestDispatcher(testScheduler), this, DefaultPreferenceChangeBroker(),
        )
        val custom = NotificationPreference(
            isQuietTimeEnabled = true,
            isNotificationDuringQuietTimeEnabled = false,
            isSummaryDeleteActionEnabled = false,
            isShowContactPictureInNotification = false,
            lockScreenNotificationVisibility = LockScreenNotificationVisibility.EVERYTHING,
            notificationQuickDeleteBehaviour = NotificationQuickDelete.NEVER,
            quietTimeStarts = "23:45",
            quietTimeEnds = "08:15",
            messageActionsOrder = NotificationPreference().messageActionsOrder.reversed(),
            messageActionsCutoff = 2,
        )

        manager.save(custom)
        testScheduler.runCurrent()

        assertCanonicalNotifications(manager.getConfig())
        assertCanonicalNotifications(manager.getConfigFlow().first())
        assertEquals(NotificationQuickDelete.NEVER, manager.getConfig().notificationQuickDeleteBehaviour)
        assertEquals(custom.messageActionsOrder, manager.getConfig().messageActionsOrder)
        assertEquals(2, manager.getConfig().messageActionsCutoff)
        assertEquals("false", provider.values["quietTimeEnabled"])
        assertEquals("true", provider.values["notificationDuringQuietTimeEnabled"])
        assertEquals("true", provider.values["isSummaryDeleteActionEnabled"])
        assertEquals("true", provider.values["showContactPictureInNotification"])
        assertEquals("MESSAGE_COUNT", provider.values["lockScreenNotificationVisibility"])
        assertEquals("NEVER", provider.values["notificationQuickDelete"])
        assertEquals("23:45", provider.values["quietTimeStarts"])
        assertEquals("08:15", provider.values["quietTimeEnds"])
    }

    @Test
    fun `import notification refresh rejects obsolete choices and no longer migrates summary delete from quick delete`() =
        runTest {
            val provider = TestStorageProvider(mapOf("notificationQuickDelete" to "FOR_SINGLE_MSG"))
            val manager = DefaultNotificationPreferenceManager(
                TestLogger(), provider, StandardTestDispatcher(testScheduler), this, DefaultPreferenceChangeBroker(),
            )
            assertCanonicalNotifications(manager.getConfig())
            assertFalse(provider.values.containsKey("isSummaryDeleteActionEnabled"))

            for (scope in listOf(PreferenceScope.ALL, PreferenceScope.NOTIFICATION)) {
                provider.values.putAll(
                    mapOf(
                        "quietTimeEnabled" to "true",
                        "notificationDuringQuietTimeEnabled" to "false",
                        "isSummaryDeleteActionEnabled" to "false",
                        "showContactPictureInNotification" to "false",
                        "lockScreenNotificationVisibility" to "EVERYTHING",
                        "notificationQuickDelete" to "FOR_SINGLE_MSG",
                    ),
                )
                manager.receive(scope)
                assertCanonicalNotifications(manager.getConfig())
                assertCanonicalNotifications(manager.getConfigFlow().first())
                assertEquals(NotificationQuickDelete.FOR_SINGLE_MSG, manager.getConfig().notificationQuickDeleteBehaviour)
            }
        }

    private fun assertCanonicalNotifications(settings: NotificationPreference) {
        assertFalse(settings.isQuietTimeEnabled)
        assertTrue(settings.isNotificationDuringQuietTimeEnabled)
        assertTrue(settings.isSummaryDeleteActionEnabled)
        assertTrue(settings.isShowContactPictureInNotification)
        assertEquals(LockScreenNotificationVisibility.MESSAGE_COUNT, settings.lockScreenNotificationVisibility)
    }

    private class TestStorageProvider(initial: Map<String, String>) : StorageProvider {
        val values = initial.toMutableMap()
        override val storage: Storage
            get() = InMemoryStorage(values.toMap(), TestLogger())

        override fun createStorageEditor(): StorageEditor = object : StorageEditor {
            private val pending = mutableMapOf<String, String?>()
            override fun putString(key: String, value: String?): StorageEditor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): StorageEditor = putString(key, value.toString())
            override fun putInt(key: String, value: Int): StorageEditor = putString(key, value.toString())
            override fun putLong(key: String, value: Long): StorageEditor = putString(key, value.toString())
            override fun remove(key: String): StorageEditor = putString(key, null)
            override fun commit(): Boolean {
                pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                return true
            }
        }
    }
}
