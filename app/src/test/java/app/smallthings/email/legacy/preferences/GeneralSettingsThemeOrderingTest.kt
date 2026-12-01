package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.DefaultPreferenceChangeBroker
import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.getPreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.display.coreSettings.DefaultDisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DefaultDisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.DefaultMessageListPreferencesManager
import app.smallthings.email.core.preference.interaction.DefaultInteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertTrue
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.display.DefaultDisplaySettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class GeneralSettingsThemeOrderingTest : RobolectricTest() {
    @Test
    fun queuedAggregateSaveCannotReapplyAnOlderSelection() = runTest {
        val initial = GeneralSettings(platformConfigProvider = mock())
        val core = object : DisplayCoreSettingsPreferenceManager {
            private val state = MutableStateFlow(initial.display.coreSettings)
            override fun getConfig() = state.value
            override fun reloadImported(keys: Set<DisplayCoreSettingKey>): Unit = error("No import in this fixture")
            override fun getConfigFlow() = state
            override fun save(config: DisplayCoreSettings) { state.value = config }
        }
        val inbox: DisplayInboxSettingsPreferenceManager = section(initial.display.inboxSettings)
        val visual: DisplayVisualSettingsPreferenceManager = section(initial.display.visualSettings)
        val misc: DisplayMiscSettingsPreferenceManager = section(initial.display.miscSettings)
        val notification: NotificationPreferenceManager = section(initial.notification)
        val display = DefaultDisplaySettingsPreferenceManager(mock(), core, inbox, visual, misc)
        val editor = mock<StorageEditor>()
        val storage = mock<StorageProvider> {
            on { createStorageEditor() } doReturn editor
            on { storage } doReturn InMemoryStorage(emptyMap(), TestLogger())
        }
        val manager = DefaultGeneralSettingsManager(
            storage, backgroundScope, section(initial.privacy), notification, display, core, inbox, visual,
            section(initial.display.visualSettings.messageListSettings), misc, section(initial.network),
            section(initial.debugging), section(initial.interaction), StandardTestDispatcher(testScheduler),
            initial.platformConfigProvider, mock(), PendingPreferenceWrites(storage, TestLogger()),
        )
        val light = initial.display.coreSettings.copy(appTheme = AppTheme.LIGHT)
        manager.save(initial.copy(display = initial.display.copy(coreSettings = light)))
        assertEquals(light, core.getConfig())

        val dark = light.copy(appTheme = AppTheme.DARK)
        core.save(dark)
        // This read precedes delivery through all asynchronously combined preference streams.
        assertEquals(dark, manager.getConfig().display.coreSettings)
        testScheduler.runCurrent()
        verify(notification).save(initial.notification)
        assertEquals(dark, core.getConfig())
        assertEquals(dark, display.getConfig().coreSettings)

        val system = dark.copy(appTheme = AppTheme.FOLLOW_SYSTEM, appLanguage = "de")
        manager.save(initial.copy(display = initial.display.copy(coreSettings = system)))
        testScheduler.runCurrent()
        assertEquals(system, manager.getConfig().display.coreSettings)
        assertEquals(system, core.getConfig())
    }

    @Test
    fun globalUpdatesPreserveDistinctChangesAndLastValueBeforeDiskRuns() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.manager.getConfig().display.inboxSettings
        val senderAbove = !initial.isMessageListSenderAboveSubject
        val threadedView = !initial.isThreadedViewEnabled

        fixture.manager.update { current ->
            current.copy(display = current.display.copy(inboxSettings = current.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = senderAbove,
            )))
        }
        fixture.manager.update { current ->
            current.copy(display = current.display.copy(inboxSettings = current.display.inboxSettings.copy(
                isThreadedViewEnabled = threadedView,
            )))
        }
        assertEquals(initial.copy(isMessageListSenderAboveSubject = senderAbove, isThreadedViewEnabled = threadedView),
            fixture.manager.getConfig().display.inboxSettings)

        fixture.manager.update { current ->
            current.copy(display = current.display.copy(inboxSettings = current.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = initial.isMessageListSenderAboveSubject,
            )))
        }
        assertTrue(fixture.storage.values.isEmpty())

        testScheduler.runCurrent()

        assertEquals(initial.isMessageListSenderAboveSubject.toString(), fixture.storage.values["messageListSenderAboveSubject"])
        assertEquals(threadedView.toString(), fixture.storage.values["isThreadedViewEnabled"])
        assertEquals(initial.copy(isThreadedViewEnabled = threadedView),
            fixture.manager.getConfigFlow().first().display.inboxSettings)
    }

    @Test
    fun delayedVisualWriteDoesNotRestoreOlderListFieldsOrTheme() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.manager.getConfig().display
        val firstTheme = if (initial.coreSettings.appTheme == AppTheme.LIGHT) AppTheme.DARK else AppTheme.LIGHT
        val finalTheme = if (firstTheme == AppTheme.LIGHT) AppTheme.DARK else AppTheme.LIGHT
        val fit = !initial.visualSettings.isAutoFitWidth
        val lines = initial.visualSettings.messageListSettings.previewLines + 1

        fixture.manager.update { current ->
            current.copy(display = current.display.copy(
                coreSettings = current.display.coreSettings.copy(appTheme = firstTheme),
                visualSettings = current.display.visualSettings.copy(isAutoFitWidth = fit),
            ))
        }
        fixture.manager.update { current ->
            val visual = current.display.visualSettings
            current.copy(display = current.display.copy(visualSettings = visual.copy(
                messageListSettings = visual.messageListSettings.copy(previewLines = lines),
            )))
        }
        fixture.core.save(fixture.core.getConfig().copy(appTheme = finalTheme))

        val immediate = fixture.manager.getConfig().display
        assertEquals(finalTheme, immediate.coreSettings.appTheme)
        assertEquals(fit, immediate.visualSettings.isAutoFitWidth)
        assertEquals(lines, immediate.visualSettings.messageListSettings.previewLines)
        assertTrue(fixture.storage.values.isEmpty())

        testScheduler.runCurrent()

        assertEquals(finalTheme.name, fixture.storage.values["theme"])
        assertEquals(fit.toString(), fixture.storage.values["autofitWidth"])
        assertEquals(lines.toString(), fixture.storage.values["messageListPreviewLines"])
        assertEquals(immediate, fixture.manager.getConfigFlow().first().display)
    }

    @Test
    fun queuedGlobalUpdateLeavesKeyedImportInAnotherScopeIntact() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.manager.getConfig()
        val senderAbove = !initial.display.inboxSettings.isMessageListSenderAboveSubject
        val confirmDelete = !initial.interaction.isConfirmDelete
        fixture.manager.update { current ->
            current.copy(display = current.display.copy(inboxSettings = current.display.inboxSettings.copy(
                isMessageListSenderAboveSubject = senderAbove,
            )))
        }
        // An independent editor can announce a keyed change while a typed write is pending.
        val changes = FixedSettingsPolicy.storageValues(isDebugBuild = false) +
            ("confirmDelete" to confirmDelete.toString())
        val editor = fixture.storage.createStorageEditor()
        changes.forEach { (key, value) -> editor.putString(key, value) }
        assertTrue(editor.commit())
        changes.keys.map(::getPreferenceScope).distinct().forEach(fixture.broker::publish)

        assertEquals(senderAbove, fixture.manager.getConfig().display.inboxSettings.isMessageListSenderAboveSubject)
        assertEquals(confirmDelete, fixture.manager.getConfig().interaction.isConfirmDelete)
        testScheduler.runCurrent()

        assertEquals(senderAbove.toString(), fixture.storage.values["messageListSenderAboveSubject"])
        assertEquals(confirmDelete.toString(), fixture.storage.values["confirmDelete"])
        assertEquals(confirmDelete, fixture.manager.getConfigFlow().first().interaction.isConfirmDelete)
    }

    @Test
    fun brokerRefreshReadsIndependentEditsAndOverlaysPendingKeysFromSameSection() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()
        val senderAbove = !initial.isMessageListSenderAboveSubject
        val threadedView = !initial.isThreadedViewEnabled
        fixture.inbox.save(initial.copy(isMessageListSenderAboveSubject = senderAbove))

        assertTrue(fixture.storage.createStorageEditor().putBoolean("isThreadedViewEnabled", threadedView).commit())
        fixture.broker.publish(getPreferenceScope("isThreadedViewEnabled"))
        assertEquals(
            initial.copy(isMessageListSenderAboveSubject = senderAbove, isThreadedViewEnabled = threadedView),
            fixture.inbox.getConfig(),
        )

        testScheduler.runCurrent()
        assertEquals(senderAbove.toString(), fixture.storage.values["messageListSenderAboveSubject"])
        assertEquals(threadedView.toString(), fixture.storage.values["isThreadedViewEnabled"])
    }

    @Test
    fun directVisualSaveStillAdmitsNestedListChanges() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.visual.getConfig()
        val lines = initial.messageListSettings.previewLines + 1

        fixture.visual.save(initial.copy(messageListSettings = initial.messageListSettings.copy(previewLines = lines)))

        assertEquals(lines, fixture.manager.getConfig().display.visualSettings.messageListSettings.previewLines)
        assertTrue(fixture.storage.values.isEmpty())
        testScheduler.runCurrent()
        assertEquals(lines.toString(), fixture.storage.values["messageListPreviewLines"])
    }

    @Test
    fun visualOnlyUpdateDoesNotUndoAListWriteAdmittedAfterItsSnapshot() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.manager.getConfig().display.visualSettings
        val lines = initial.messageListSettings.previewLines + 1

        fixture.manager.update { snapshot ->
            // Another writer admits its change after the aggregate has taken its initial snapshot.
            fixture.list.save(initial.messageListSettings.copy(previewLines = lines))
            snapshot.copy(display = snapshot.display.copy(
                visualSettings = snapshot.display.visualSettings.copy(isAutoFitWidth = !initial.isAutoFitWidth),
            ))
        }

        assertEquals(lines, fixture.list.getConfig().previewLines)
        assertEquals(!initial.isAutoFitWidth, fixture.manager.getConfig().display.visualSettings.isAutoFitWidth)
        assertTrue(fixture.storage.values.isEmpty())
        testScheduler.runCurrent()
        assertEquals(lines.toString(), fixture.storage.values["messageListPreviewLines"])
        assertEquals((!initial.isAutoFitWidth).toString(), fixture.storage.values["autofitWidth"])
    }
}

private inline fun <T : Any, reified M : PreferenceManager<T>> section(value: T): M =
    mock {
        on { getConfig() } doReturn value
        on { getConfigFlow() } doReturn flowOf(value)
    }

internal fun TestScope.admissionFixture(): AdmissionFixture {
    val storage = RecordingStorageProvider()
    val broker = DefaultPreferenceChangeBroker()
    val io = StandardTestDispatcher(testScheduler)
    val scope = backgroundScope
    val logger = TestLogger()
    val journal = PendingPreferenceWrites(storage, logger)
    val initial = GeneralSettings(platformConfigProvider = mock())
    val core = DefaultDisplayCoreSettingsPreferenceManager(logger, storage, io, scope, broker)
    val inbox = DefaultDisplayInboxSettingsPreferenceManager(logger, storage, io, scope, broker, journal)
    val list = DefaultMessageListPreferencesManager(logger, storage, broker, io, scope, journal)
    val visual = DefaultDisplayVisualSettingsPreferenceManager(logger, storage, list, io, scope, broker, journal)
    val misc: DisplayMiscSettingsPreferenceManager = section(initial.display.miscSettings)
    val interaction = DefaultInteractionSettingsPreferenceManager(logger, storage, io, scope, broker, journal)
    val display = DefaultDisplaySettingsPreferenceManager(logger, core, inbox, visual, misc)
    val manager = DefaultGeneralSettingsManager(
        storageProvider = storage,
        coroutineScope = scope,
        privacySettingsPreferenceManager = section(initial.privacy),
        notificationPreferenceManager = section(initial.notification),
        displaySettingsSettingsPreferenceManager = display,
        displayCoreSettingsPreferenceManager = core,
        displayInboxSettingsPreferenceManager = inbox,
        displayVisualSettingsPreferenceManager = visual,
        messageListPreferencesManager = list,
        displayMiscSettingsPreferenceManager = misc,
        networkSettingsPreferenceManager = section(initial.network),
        debuggingSettingsPreferenceManager = section(initial.debugging),
        interactionSettingsPreferenceManager = interaction,
        backgroundDispatcher = io,
        platformConfigProvider = initial.platformConfigProvider,
        logger = logger,
        pendingWrites = journal,
    )
    return AdmissionFixture(manager, core, visual, list, inbox, broker, storage, journal, interaction)
}

internal data class AdmissionFixture(
    val manager: DefaultGeneralSettingsManager,
    val core: DisplayCoreSettingsPreferenceManager,
    val visual: DisplayVisualSettingsPreferenceManager,
    val list: DefaultMessageListPreferencesManager,
    val inbox: DefaultDisplayInboxSettingsPreferenceManager,
    val broker: DefaultPreferenceChangeBroker,
    val storage: RecordingStorageProvider,
    val journal: PendingPreferenceWrites,
    val interaction: DefaultInteractionSettingsPreferenceManager,
)

internal class RecordingStorageProvider : StorageProvider {
    val values = mutableMapOf<String, String>()
    var beforeCommit: (() -> Unit)? = null
    var commitSucceeds = true
    val committedBatches = mutableListOf<Map<String, String?>>()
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
            beforeCommit?.invoke()
            if (!commitSucceeds) return false
            pending.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
            }
            committedBatches += pending.toMap()
            return true
        }
    }
}
