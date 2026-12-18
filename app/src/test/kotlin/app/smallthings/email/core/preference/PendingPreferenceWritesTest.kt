package app.smallthings.email.core.preference

import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.debugging.DefaultDebuggingSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DefaultDisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DefaultDisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.DefaultMessageListPreferencesManager
import app.smallthings.email.core.preference.interaction.DefaultInteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.DefaultNetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.DefaultNotificationPreferenceManager
import app.smallthings.email.core.preference.privacy.DefaultPrivacySettingsPreferenceManager
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.ToggleableLogger
import net.thunderbird.components.core.logging.testing.TestLogger

class PendingPreferenceWritesTest {
    @Test
    fun olderMatchingEditsAreRetiredAndDisjointAndNewerEditsAreRetained() {
        val storage = TestStorage(mapOf("removed" to "previous"))
        val writes = PendingPreferenceWrites(storage, TestLogger())
        writes.edit("same", "older")
        writes.edit("disjoint", "keep")
        writes.edit("newer", "earlier")
        writes.edit("removed", null)

        assertTrue(writes.commitImport(setOf("same", "newer"), {
            // This admission follows the import watermark but precedes commit completion.
            writes.edit("newer", "after watermark")
            storage.createStorageEditor()
                .putString("same", "import")
                .putString("newer", "import")
                .commit()
        }) {})

        assertEquals(
            mapOf("same" to "import", "newer" to "after watermark", "disjoint" to "keep"),
            writes.snapshot().getAll(),
        )
        assertNull(writes.snapshot().getStringOrNull("removed"))
        assertTrue(writes.flush())
        assertEquals(writes.snapshot().getAll(), storage.values)
        assertEquals(
            mapOf("newer" to "after watermark", "disjoint" to "keep", "removed" to null),
            storage.lastCommitted,
        )
    }

    @Test
    fun failedImportAndFailedFlushKeepTheOriginalEditForRetry() = runTest {
        val storage = TestStorage(mapOf("key" to "disk"))
        val writes = PendingPreferenceWrites(storage, TestLogger())
        val dispatcher = StandardTestDispatcher(testScheduler)
        writes.edit("key", "pending")

        assertFalse(writes.commitImport(setOf("key"), { false }) { error("Import failed") })
        storage.fail = true
        writes.scheduleFlush(this, dispatcher)
        testScheduler.runCurrent()
        assertEquals("disk", storage.values["key"])
        assertEquals("pending", writes.snapshot().getString("key"))

        storage.fail = false
        writes.scheduleFlush(this, dispatcher)
        testScheduler.runCurrent()
        assertEquals("pending", storage.values["key"])
    }

    @Test
    fun throwingImportAndFlushDoNotDiscardUncommittedRevisions() = runTest {
        val storage = TestStorage(mapOf("key" to "disk"))
        val writes = PendingPreferenceWrites(storage, TestLogger())
        val dispatcher = StandardTestDispatcher(testScheduler)
        writes.edit("key", "pending")

        storage.commitError = IllegalStateException("Synthetic storage exception")
        assertFailsWith<IllegalStateException> {
            writes.commitImport(setOf("key"), { storage.createStorageEditor().commit() }) { error("Import failed") }
        }
        writes.scheduleFlush(this, dispatcher)
        testScheduler.runCurrent()
        assertEquals("disk", storage.values["key"])
        assertEquals("pending", writes.snapshot().getString("key"))

        storage.commitError = null
        writes.scheduleFlush(this, dispatcher)
        testScheduler.runCurrent()
        assertEquals("pending", storage.values["key"])
    }

    @Test
    fun eachTypedManagerUsesItsExistingEncoderAndStagesOnlyChangedOrFixedKeys() = runTest {
        val logger = TestLogger()
        val storage = TestStorage(FixedSettingsPolicy.storageValues(true) + ("backgroundOperations" to "NEVER"))
        val journal = PendingPreferenceWrites(storage, logger)
        val broker = DefaultPreferenceChangeBroker()
        val io = StandardTestDispatcher(testScheduler)
        val list = DefaultMessageListPreferencesManager(logger, storage, broker, io, this, journal)
        val inbox = DefaultDisplayInboxSettingsPreferenceManager(logger, storage, io, this, broker, journal)
        val misc = DefaultDisplayMiscSettingsPreferenceManager(logger, storage, io, this, broker, journal)
        val visual = DefaultDisplayVisualSettingsPreferenceManager(logger, storage, list, io, backgroundScope, broker, journal)
        val interaction = DefaultInteractionSettingsPreferenceManager(logger, storage, io, this, broker, journal)
        val network = DefaultNetworkSettingsPreferenceManager(logger, storage, io, this, broker, journal)
        val notification = DefaultNotificationPreferenceManager(logger, storage, io, this, broker, journal)
        val privacy = DefaultPrivacySettingsPreferenceManager(logger, storage, io, this, broker, journal)
        val debug = DefaultDebuggingSettingsPreferenceManager(
            logger = logger,
            storageProvider = storage,
            loggingControl = ToggleableLogger(delegate = logger, enabled = false),
            debugLogConfigurator = object : DebugLogConfigurator {
                override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) = Unit
            },
            ioDispatcher = io,
            scope = this,
            platformConfigProvider = object : PlatformConfigProvider { override val isDebug = true },
            preferenceChangeBroker = broker,
            writes = journal,
        )

        fun <T> verify(
            manager: PreferenceManager<T>,
            key: String,
            expected: String,
            transform: (T) -> T,
        ) {
            val before = storage.values.toMap()
            val previous = manager.getConfig()
            val next = transform(previous)
            manager.saveChanges(previous, next)
            assertEquals(next, manager.getConfig(), key)
            assertEquals(before, storage.values, key)
            testScheduler.runCurrent()
            assertEquals(mapOf(key to expected), storage.lastCommitted, key)
            assertEquals(expected, storage.values[key], key)
        }

        verify(debug, "enableDebugLogging", (!debug.getConfig().isDebugLoggingEnabled).toString()) {
            it.copy(isDebugLoggingEnabled = !it.isDebugLoggingEnabled)
        }
        verify(inbox, "messageListSenderAboveSubject", (!inbox.getConfig().isMessageListSenderAboveSubject).toString()) {
            it.copy(isMessageListSenderAboveSubject = !it.isMessageListSenderAboveSubject)
        }
        verify(misc, "showRecentChanges", (!misc.getConfig().showRecentChanges).toString()) {
            it.copy(showRecentChanges = !it.showRecentChanges)
        }
        verify(visual, "autofitWidth", (!visual.getConfig().isAutoFitWidth).toString()) {
            it.copy(isAutoFitWidth = !it.isAutoFitWidth)
        }
        verify(list, "messageListPreviewLines", (list.getConfig().previewLines + 1).toString()) {
            it.copy(previewLines = it.previewLines + 1)
        }
        verify(interaction, "confirmDelete", (!interaction.getConfig().isConfirmDelete).toString()) {
            it.copy(isConfirmDelete = !it.isConfirmDelete)
        }
        verify(network, "backgroundOperations", "ALWAYS") { it }
        verify(notification, "quietTimeStarts", "01:23") { it.copy(quietTimeStarts = "01:23") }
        verify(privacy, "hideTimeZone", (!privacy.getConfig().isHideTimeZone).toString()) {
            it.copy(isHideTimeZone = !it.isHideTimeZone)
        }
    }

    @Test
    fun remoteImageCacheLimitPublishesTheChoiceAndReloadsFromStorage() = runTest {
        val storage = TestStorage(mapOf("remoteImageCacheSizeMiB" to "900"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun manager() = DefaultNetworkSettingsPreferenceManager(
            TestLogger(), storage, dispatcher, this, DefaultPreferenceChangeBroker(),
        )

        val network = manager()
        assertEquals(64, network.getConfig().remoteImageCacheSizeMiB)
        network.save(network.getConfig().copy(remoteImageCacheSizeMiB = 16))
        assertEquals(16, network.getConfig().remoteImageCacheSizeMiB)
        assertEquals("900", storage.values["remoteImageCacheSizeMiB"])

        testScheduler.runCurrent()
        assertEquals("16", storage.values["remoteImageCacheSizeMiB"])
        assertEquals(16, manager().getConfig().remoteImageCacheSizeMiB)
    }

    @Test
    fun storageTargetsDefaultOffAndMergeConcurrentChangesAcrossRestart() = runTest {
        val attachments = StorageLimitKey.ATTACHMENTS
        val offline = StorageLimitKey.OFFLINE_MESSAGES
        val storage = TestStorage(mapOf(attachments.key to "999"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun manager() = DefaultNetworkSettingsPreferenceManager(
            TestLogger(), storage, dispatcher, this, DefaultPreferenceChangeBroker(),
        )
        val owner = manager()
        val original = owner.getConfig()
        assertEquals(0, original.storageLimits.value(attachments))
        owner.saveChanges(original, original.copy(storageLimits = original.storageLimits.withValue(attachments, 64)))
        owner.saveChanges(original, original.copy(storageLimits = original.storageLimits.withValue(offline, 4096)))
        testScheduler.runCurrent()
        val restored = manager().getConfig().storageLimits
        assertEquals(64, restored.value(attachments))
        assertEquals(4096, restored.value(offline))
        assertEquals(0, restored.value(StorageLimitKey.MAIL_DATABASES))
    }

    private fun PendingPreferenceWrites.edit(key: String, value: String?) {
        admit("original", value, { editor, raw -> editor.putString(key, raw) }, emptySet())
    }

    private class TestStorage(initial: Map<String, String>) : StorageProvider {
        val values = initial.toMutableMap()
        var fail = false
        var commitError: Exception? = null
        var lastCommitted: Map<String, String?> = emptyMap()
            private set

        override val storage: Storage
            get() = InMemoryStorage(values.toMap(), TestLogger())

        override fun createStorageEditor(): StorageEditor = object : StorageEditor {
            private val staged = mutableMapOf<String, String?>()

            override fun putBoolean(key: String, value: Boolean): StorageEditor = putString(key, value.toString())
            override fun putInt(key: String, value: Int): StorageEditor = putString(key, value.toString())
            override fun putLong(key: String, value: Long): StorageEditor = putString(key, value.toString())
            override fun putString(key: String, value: String?): StorageEditor = apply { staged[key] = value }
            override fun remove(key: String): StorageEditor = putString(key, null)

            override fun commit(): Boolean {
                commitError?.let { throw it }
                if (fail) return false
                staged.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
                lastCommitted = staged.toMap()
                return true
            }
        }
    }
}
