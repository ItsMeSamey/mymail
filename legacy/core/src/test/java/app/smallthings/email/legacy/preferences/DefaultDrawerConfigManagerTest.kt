package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultDrawerConfigManagerTest {
    @Test
    fun activeDrawerTracksPreferencesAndReopenedDrawerReadsCurrentValues() = runTest {
        val inbox = MutableStateFlow(DisplayInboxSettings(
            isShowStarredCount = true,
            isShowUnifiedInbox = false,
            isMessageListSenderAboveSubject = false,
        ))
        val visual = MutableStateFlow(DisplayVisualSettings(drawerExpandAllFolder = false))
        val manager = DefaultDrawerConfigManager(
            object : DisplayInboxSettingsPreferenceManager {
                override fun getConfig() = inbox.value
                override fun getConfigFlow() = inbox
                override fun save(config: DisplayInboxSettings) { inbox.value = config }
            },
            object : DisplayVisualSettingsPreferenceManager {
                override fun getConfig() = visual.value
                override fun getConfigFlow() = visual
                override fun save(config: DisplayVisualSettings) { visual.value = config }
                override fun saveVisualSettings(config: DisplayVisualSettings) = save(config)
            },
        )
        val initial = DrawerConfig(showStarredCount = false, showUnifiedFolders = false, expandAllFolder = false)
        val starred = initial.copy(showStarredCount = true)
        assertEquals(starred, manager.getConfig())
        inbox.value = inbox.value.copy(isShowStarredCount = false)
        val observed = mutableListOf<DrawerConfig>()
        val collection = backgroundScope.launch { manager.getConfigFlow().toList(observed) }
        testScheduler.runCurrent()
        val unified = starred.copy(showUnifiedFolders = true)
        val expanded = unified.copy(expandAllFolder = true)
        inbox.value = inbox.value.copy(isShowStarredCount = true)
        testScheduler.runCurrent()
        inbox.value = inbox.value.copy(isShowUnifiedInbox = true)
        testScheduler.runCurrent()
        visual.value = visual.value.copy(drawerExpandAllFolder = true)
        testScheduler.runCurrent()
        inbox.value = inbox.value.copy(isMessageListSenderAboveSubject = true)
        testScheduler.runCurrent()
        assertEquals(listOf(initial, starred, unified, expanded), observed)

        collection.cancelAndJoin()
        assertEquals(0, inbox.subscriptionCount.value)
        assertEquals(0, visual.subscriptionCount.value)
        inbox.value = inbox.value.copy(isShowStarredCount = false)
        val reopened = expanded.copy(showStarredCount = false)
        assertEquals(reopened, manager.getConfig())
        assertEquals(reopened, manager.getConfigFlow().first())
    }
}
