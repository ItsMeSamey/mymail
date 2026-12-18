package app.smallthings.email.legacy.ui.settings

import android.content.res.Resources
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mcp.api.McpSettingDefinition.Kind
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.api.McpSettingException.Reason
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class LegacyMcpAppSettingsTest {
    private val account = UiFakeLegacyAccount.create(name = "Synthetic")
    private val id = account.id.toString()
    private val accounts = FakeLegacyAccountManager(listOf(account))
    private val executor = mock<ExecutorService>()
    private val resources = mock<Resources>()
    private val display = DelayedDisplaySettings()
    private val settings = LegacyMcpAppSettings(
        general = { GeneralSettingsDataStore(mock(), display, mock()) },
        accounts = accounts,
        factory = AccountSettingsDataStoreFactory(
            accountManager = accounts,
            jobManager = lazy { error("Unexpected scheduler request") },
            executorService = executor,
            notificationChannelManager = mock(),
            notificationController = mock(),
            messagingController = mock(),
            logger = TestLogger(),
        ),
        resources = resources,
    )

    @Test
    fun `local routes do not confer remote exposure`() {
        val general = settings.keys(null)
        val scoped = settings.keys(id)
        assertEquals(37, general.size)
        assertEquals(35, scoped.size)
        assertTrue(general.none { it in scoped })
        for (key in listOf(
            "openpgp_key", "account_combined_vibration", "account_ringtone", "notification_light",
            "send_client_info", "auto_select_folder", "sync_debug_logging", "messageview_visible_refile_actions",
        )) {
            assertFalse(key in scoped || key in general)
        }
        assertFalse(settings.describe(id, "account_sync_remote_deletetions").writable)
        assertTrue(settings.describe(id, "account_notify").writable)
    }

    @Test
    fun `theme readback reflects admission while a delayed disk write later fails`() {
        whenever(resources.getStringArray(R.array.theme_values)).thenReturn(arrayOf("dark", "light", "follow_system"))
        val admitted = settings.write(null, "theme", "dark") { it() }
        assertEquals("dark", admitted)
        assertEquals(AppTheme.LIGHT, display.disk.appTheme)

        assertFalse(display.flush(storageAvailable = false))
        assertEquals(AppTheme.LIGHT, display.disk.appTheme)
        assertEquals("dark", settings.read(null, "theme"))

        assertTrue(display.flush(storageAvailable = true))
        assertEquals(AppTheme.DARK, display.disk.appTheme)
    }

    @Test
    fun `interaction choice compares the expected value against the snapshot admitted by the owner`() {
        val original = PostRemoveNavigation.ReturnToMessageList.name
        val external = PostRemoveNavigation.ShowNextMessage.name
        val requested = PostRemoveNavigation.ShowPreviousMessage.name
        val displayed = GeneralSettings(platformConfigProvider = mock())
        var admitted = displayed.copy(interaction = displayed.interaction.copy(messageViewPostRemoveNavigation = external))
        val owner = mock<InteractionSettingsPreferenceManager> {
            on { updateChoice(any(), any()) } doAnswer {
                val update = it.getArgument<(InteractionSettings) -> InteractionSettings>(1)
                admitted = admitted.copy(interaction = update(admitted.interaction))
            }
        }
        val store = GeneralSettingsDataStore(mock(), display, owner)

        store.commitInteractionChoice("post_remove_navigation", expected = original, value = requested)
        assertEquals(external, admitted.interaction.messageViewPostRemoveNavigation)

        store.commitInteractionChoice("post_remove_navigation", expected = external, value = requested)
        assertEquals(requested, admitted.interaction.messageViewPostRemoveNavigation)
    }

    private class DelayedDisplaySettings : DisplayCoreSettingsPreferenceManager {
        var disk = DisplayCoreSettings(appTheme = AppTheme.LIGHT)
            private set
        private val visible = MutableStateFlow(disk)

        override fun getConfig() = visible.value
        override fun getConfigFlow() = visible
        override fun save(config: DisplayCoreSettings) { visible.value = config }
        override fun reloadImported(keys: Set<DisplayCoreSettingKey>) = Unit

        fun flush(storageAvailable: Boolean): Boolean {
            if (storageAvailable) disk = visible.value
            return storageAvailable
        }
    }

    @Test
    fun `authorized write saves before returning and preserves a concurrent independent edit`() {
        accounts.replace(account.copy(isNotifySelfNewMail = true))
        assertTrue(settings.describe(id, "account_notify_self").writable)
        val result = settings.write(id, "account_description", "New name") { apply ->
            accounts.updateSync(account.id) { it.copy(isNotifySelfNewMail = false) }
            apply().also { assertEquals("New name", accounts.findById(account.id)?.profile?.name) }
        }
        assertEquals("New name", result)
        assertEquals("false", settings.read(id, "account_notify_self"))
        verifyNoInteractions(executor)
    }

    @Test
    fun `denied operation cannot queue or mutate settings`() {
        assertEquals("revoked", settings.write(id, "account_description", "Changed") { "revoked" })
        assertEquals("Synthetic", settings.read(id, "account_description"))
        verifyNoInteractions(executor)
    }

    @Test
    fun unifiedInboxIsReadableButCannotBeSwitchedOff() {
        val key = "show_unified_inbox"
        assertTrue(key in settings.keys(null))
        assertFalse(settings.describe(null, key).writable)
        assertEquals("true", settings.read(null, key))
        val error = runCatching { settings.write(null, key, "false") { error("Unexpected commit") } }
        assertEquals(Reason.FIXED_SETTING, (error.exceptionOrNull() as McpSettingException).reason)
    }

    @Test
    fun `retired layout settings are absent and rejected before commit`() {
        for (key in listOf("drawerExpandAllFolder", "splitview_mode")) {
            assertFalse(key in settings.keys(null))
            val attempts = listOf(
                runCatching { settings.describe(null, key) },
                runCatching { settings.read(null, key) },
                runCatching { settings.write(null, key, "true") { error("Unexpected commit") } },
            )
            for (attempt in attempts) {
                assertEquals(Reason.UNSUPPORTED_SETTING, (attempt.exceptionOrNull() as McpSettingException).reason)
            }
        }
    }

    @Test
    fun `input validation rejects unknown keys and invalid values before commit`() {
        whenever(resources.getStringArray(R.array.check_frequency_values)).thenReturn(arrayOf("-1", "15", "30"))
        for ((key, value) in listOf("password" to "secret", "account_check_frequency" to "-5", "account_notify" to "1")) {
            val error = runCatching { settings.write(id, key, value) { error("Unexpected commit") } }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
        assertFalse(settings.keys(id).contains("password"))
        assertFalse(settings.keys(null).contains("debug_logging"))
    }

    @Test
    fun `retired reader shortcuts resolve for old clients and reject writes before commit`() {
        val key = "messageview_visible_refile_actions"
        assertFalse(key in settings.keys(null))
        assertEquals("delete", settings.read(null, key))
        assertFalse(settings.describe(null, key).writable)
        val write = runCatching { settings.write(null, key, "move") { error("Unexpected commit") } }
        assertEquals(Reason.FIXED_SETTING, (write.exceptionOrNull() as McpSettingException).reason)
    }

    @Test
    fun `fixed account values are described as read-only and reject writes`() {
        val choices = mapOf(
            "account_display_count" to "0",
            "account_message_age" to "-1",
            "account_autodownload_size" to "131072",
            "idle_refresh_period" to "24",
            "delete_policy" to "ON_DELETE",
            "message_format" to "HTML",
            "mark_message_as_read_on_delete" to "true",
        )
        for ((key, effectiveValue) in choices) {
            assertFalse(settings.describe(id, key).writable)
            assertEquals(listOf(effectiveValue), settings.describe(id, key).choices)
            assertEquals(effectiveValue, settings.read(id, key))
            val result = runCatching { settings.write(id, key, effectiveValue) { error("Unexpected commit") } }
            assertEquals(Reason.FIXED_SETTING, (result.exceptionOrNull() as McpSettingException).reason)
        }
        whenever(resources.getStringArray(R.array.push_limit_values)).thenReturn(arrayOf("10", "1000"))
        assertFalse(settings.describe(id, "max_push_folders").writable)
        val capWrite = runCatching {
            settings.write(id, "max_push_folders", "1000") { error("Unexpected commit") }
        }
        assertEquals(Reason.FIXED_SETTING, (capWrite.exceptionOrNull() as McpSettingException).reason)
        verifyNoInteractions(executor)
    }

    @Test
    fun `language is absent and an old write cannot reach a settings owner`() {
        assertFalse("language" in settings.keys(null))
        val failure = runCatching { settings.write(null, "language", "de") { error("Unexpected commit") } }
        assertEquals(Reason.UNSUPPORTED_SETTING, (failure.exceptionOrNull() as McpSettingException).reason)
    }

    @Test
    fun `cache quota is an application choice with the UI owner's validation`() {
        val key = NetworkSettingKey.RemoteImageCacheSizeMiB.value
        val schema = settings.describe(null, key)
        assertEquals(Kind.CHOICE, schema.kind)
        assertEquals(listOf("16", "32", "64", "128", "256"), schema.choices)
        assertTrue(schema.writable)
        assertTrue(key in settings.keys(null))
        assertFalse(key in settings.keys(id))
        val invalid = runCatching { settings.write(null, key, "129") { error("Unexpected commit") } }
        assertEquals(Reason.INVALID_VALUE, (invalid.exceptionOrNull() as McpSettingException).reason)
        val wrongScope = runCatching { settings.describe(id, key) }
        assertEquals(Reason.UNSUPPORTED_SETTING, (wrongScope.exceptionOrNull() as McpSettingException).reason)
    }

    @Test
    fun `cache quota writes update the preference owner and its effective readback`() {
        var admitted = GeneralSettings(platformConfigProvider = mock())
        val general = mock<GeneralSettingsManager> {
            on { getConfig() } doAnswer { admitted }
            on { update(any()) } doAnswer {
                admitted = it.getArgument<(GeneralSettings) -> GeneralSettings>(0)(admitted)
            }
        }
        val owner = LegacyMcpAppSettings(
            general = { GeneralSettingsDataStore(general, display, mock()) },
            accounts = accounts,
            factory = mock(),
            resources = resources,
        )
        val key = NetworkSettingKey.RemoteImageCacheSizeMiB.value
        assertEquals("64", owner.read(null, key))
        assertEquals("128", owner.write(null, key, "128") { it() })
        assertEquals(128, admitted.network.remoteImageCacheSizeMiB)
        assertEquals("128", owner.read(null, key))
        for (limit in StorageLimitKey.entries) {
            assertFalse(limit.key in owner.keys(id))
            assertEquals(StorageLimits.CHOICES_MIB.map(Int::toString), owner.describe(null, limit.key).choices)
            if (limit.isMailCacheTarget) {
                assertTrue(owner.describe(null, limit.key).description.orEmpty().contains("only while the server retains them"))
            }
            assertEquals(limit.defaultMiB.toString(), owner.read(null, limit.key))
            assertEquals("512", owner.write(null, limit.key, "512") { it() })
            assertEquals(512, admitted.network.storageLimits.value(limit))
            assertEquals("512", owner.read(null, limit.key))
            if (limit == StorageLimitKey.RENDERED_MESSAGES || limit == StorageLimitKey.EXPIRED_PREVIEWS) {
                assertEquals("0", owner.write(null, limit.key, "0") { it() })
                assertEquals("0", owner.read(null, limit.key))
            }
        }
    }

    @Test
    fun `quote prefix reads its fixed default and rejects clear before commit`() {
        val key = "account_quote_prefix"
        assertEquals(">", settings.read(id, key))
        assertFalse(settings.describe(id, key).writable)
        val failure = runCatching { settings.write(id, key, "") { error("Unexpected commit") } }
        assertEquals(Reason.FIXED_SETTING, (failure.exceptionOrNull() as McpSettingException).reason)
        assertTrue(accounts.savedAccounts.isEmpty())
        verifyNoInteractions(executor)
    }

    @Test
    fun `missing account fails before the write gate`() {
        val absent = "00000000-0000-0000-0000-000000000001"
        val result = runCatching {
            settings.write(absent, "account_description", "new") { error("Unexpected commit") }
        }
        assertEquals(Reason.UNKNOWN_ACCOUNT, (result.exceptionOrNull() as McpSettingException).reason)
    }

    @Test
    fun `account disappearance during save cannot report the staged value as effective`() {
        val disappearing = object : FakeLegacyAccountManager(listOf(account)) {
            override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
                remove(accountId)
                return null
            }
        }
        val owner = LegacyMcpAppSettings(
            general = { error("Unexpected global preference access") },
            accounts = disappearing,
            factory = AccountSettingsDataStoreFactory(
                accountManager = disappearing,
                jobManager = lazy { error("Unexpected scheduler request") },
                executorService = executor,
                notificationChannelManager = mock(),
                notificationController = mock(),
                messagingController = mock(),
                logger = TestLogger(),
            ),
            resources = resources,
        )
        val failure = runCatching { owner.write(id, "account_description", "Staged") { it() } }.exceptionOrNull()
        assertEquals(Reason.UNKNOWN_ACCOUNT, (failure as McpSettingException).reason)
        assertTrue(disappearing.savedAccounts.isEmpty())
    }

    @Test
    fun `contact initial colors stay on while photo visibility remains writable`() {
        val key = "messagelist_colorize_missing_contact_pictures"
        val definition = settings.describe(null, key)
        assertFalse(definition.writable)
        assertEquals(listOf("true"), definition.choices)
        val result = runCatching { settings.write(null, key, "false") { error("Unexpected commit") } }
        assertEquals(Reason.FIXED_SETTING, (result.exceptionOrNull() as McpSettingException).reason)
        assertEquals("true", settings.read(null, key))
        assertEquals("true", settings.write(null, key, "true") { it() })
        assertTrue(settings.describe(null, "messagelist_show_contact_picture").writable)
    }

    @Test
    fun `fixed mark on open rejects false before commit and accepts its effective value`() {
        val key = "mark_message_as_read_on_view"
        val result = runCatching { settings.write(id, key, "false") { error("Unexpected commit") } }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals("true", settings.read(id, key))
        assertEquals("true", settings.write(id, key, "true") { it() })
        verifyNoInteractions(executor)
    }
}
