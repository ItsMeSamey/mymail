package app.smallthings.email.legacy.ui.settings

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.core.view.descendants
import androidx.fragment.app.FragmentContainerView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mcp.api.McpSettingDefinition.Kind
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.api.McpSettingException.Reason
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.settings.SettingsHome.Action
import app.smallthings.email.legacy.ui.settings.account.AccountSelectionSpinner
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.smallthingz.ui.NativeRichTextView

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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsListMoveTest {
    @Test
    fun `forward drag preserves identity and notifies each neighbouring move`() {
        val fixture = fixture()

        fixture.move(1, 3)

        fixture.assertOrder(0, 2, 3, 1, 4)
        assertEquals(listOf(Triple(2, 1, 1), Triple(3, 2, 1)), fixture.moves)
    }

    @Test
    fun `backward drag preserves identity and notifies each neighbouring move`() {
        val fixture = fixture()

        fixture.move(3, 1)

        fixture.assertOrder(0, 3, 1, 2, 4)
        assertEquals(listOf(Triple(2, 3, 1), Triple(1, 2, 1)), fixture.moves)
    }

    @Test
    fun `stationary drag leaves items and notifications unchanged`() {
        val fixture = fixture()

        fixture.move(2, 2)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(emptyList<Triple<Int, Int, Int>>(), fixture.moves)
    }

    @Test
    fun `successive drag callbacks can reverse without losing neighbouring rows`() {
        val fixture = fixture()

        fixture.move(1, 2)
        fixture.move(2, 3)
        fixture.move(3, 1)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(
            listOf(Triple(2, 1, 1), Triple(3, 2, 1), Triple(2, 3, 1), Triple(1, 2, 1)),
            fixture.moves,
        )
    }

    private fun fixture(): Fixture {
        val original = List(5) { index ->
            SettingsAccount(AccountIdFactory.create(), "Row $index", "$index@example.org")
        }
        val recycler = RecyclerView(ApplicationProvider.getApplicationContext<Application>())
        val adapter = SettingsHomeAdapter(recycler, mock(), mock(), original, { _, _ -> }, { false }, { _, _, _ -> })
        recycler.adapter = adapter
        val first = (0 until adapter.itemCount).first { adapter.row(it).action == Action.Account }
        val moves = mutableListOf<Triple<Int, Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                moves += Triple(fromPosition - first, toPosition - first, itemCount)
            }
        })
        return Fixture(first, adapter, original, moves)
    }

    private class Fixture(
        val first: Int,
        val adapter: SettingsHomeAdapter,
        val original: List<SettingsAccount>,
        val moves: MutableList<Triple<Int, Int, Int>>,
    ) {
        private val stable = original.indices.map { adapter.getItemId(first + it) }

        fun move(from: Int, to: Int) {
            assertTrue(adapter.moveRow(adapter.row(first + from), first + from, first + to))
        }

        fun assertOrder(vararg indexes: Int) {
            indexes.forEachIndexed { position, originalIndex ->
                val row = adapter.row(first + position)
                assertEquals(original[originalIndex].id, adapter.accounts[row.account].id)
                assertEquals(stable[originalIndex], row.id)
            }
        }
    }
}

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class SettingsRootMeasureTest : RobolectricTest() {
    @Test
    fun settingsMeasuresContentOnceAtTheAvailableHeight() {
        verifyExactWindows(R.layout.activity_settings, R.id.nav_host_fragment)
    }

    @Test
    fun accountSettingsMeasuresContentOnceAtTheAvailableHeight() {
        verifyExactWindows(R.layout.activity_account_settings, R.id.accountSettingsContainer)
    }

    @Test
    fun aWrapContentWindowCanShrinkWithAVerticalLinearLayout() {
        // Both framework parents get the same capped size and the same small natural children.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val relativeBar = FrameLayout(context).apply {
            id = View.generateViewId()
            minimumHeight = 80
        }
        val relativeBody = RecordingFrameLayout(context).apply { minimumHeight = 30 }
        val relative = RelativeLayout(context).apply {
            addView(relativeBar, RelativeLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(relativeBody, RelativeLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                addRule(RelativeLayout.BELOW, relativeBar.id)
            })
        }
        val linearBody = RecordingFrameLayout(context).apply { minimumHeight = 30 }
        val linear = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                FrameLayout(context).apply { minimumHeight = 80 },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            addView(linearBody, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        relative.measure(exact(200), atMost(400))
        linear.measure(exact(200), atMost(400))

        assertEquals(400, relative.measuredHeight)
        assertEquals(320, relativeBody.measuredHeight)
        assertEquals(110, linear.measuredHeight)
        assertEquals(30, linearBody.measuredHeight)
    }

    private fun verifyExactWindows(layout: Int, fragmentHostId: Int) {
        val windows = listOf(
            WindowSize(560, View.LAYOUT_DIRECTION_LTR, 1f, EdgeInsets()),
            WindowSize(560, View.LAYOUT_DIRECTION_RTL, 1f, EdgeInsets(7, 24, 13, 28)),
            WindowSize(224, View.LAYOUT_DIRECTION_LTR, 2f, EdgeInsets(7, 24, 13, 124)),
            WindowSize(224, View.LAYOUT_DIRECTION_RTL, 2f, EdgeInsets(13, 24, 7, 28)),
        )
        val expected = mutableListOf<List<Specs>>()
        val actual = mutableListOf<List<Specs>>()
        val title = if (layout == R.layout.activity_settings) "Settings" else "Account settings"
        val titleSizes = mutableMapOf<Pair<Int, Float>, Float>()
        for (window in windows) {
            inflate(layout, window).use { fixture ->
                val density = fixture.root.resources.displayMetrics.density
                fun dp(value: Int) = (value * density).roundToInt()
                val width = dp(window.width)
                val height = dp(520)
                val expectedBarHeight = inflate(layout, window).use { reference ->
                    // Measure a fresh copy of the real bar under the window cap independently of either root.
                    reference.bar.layoutDirection = window.direction
                    reference.bar.measure(exact(width), atMost(height))
                    reference.bar.measuredHeight
                }
                val bodyHeight = height - expectedBarHeight
                assertTrue(window.toString(), expectedBarHeight > dp(window.insets.top))
                assertTrue(window.toString(), bodyHeight > dp(window.insets.bottom))

                assertEquals(MATCH_PARENT, fixture.root.layoutParams.width)
                assertEquals(MATCH_PARENT, fixture.root.layoutParams.height)
                fixture.host.measure(exact(width), exact(height))
                fixture.host.layout(0, 0, width, height)

                assertEquals(window.toString(), window.direction, fixture.bar.layoutDirection)
                assertEquals(window.toString(), Rect(0, 0, width, height), fixture.root.bounds())
                assertEquals(window.toString(), Rect(0, 0, width, expectedBarHeight), fixture.bar.bounds())
                assertEquals(window.toString(), Rect(0, expectedBarHeight, width, height), fixture.body.bounds())
                assertEquals(
                    window.toString(),
                    Rect(
                        dp(window.insets.left),
                        0,
                        width - dp(window.insets.right),
                        bodyHeight - dp(window.insets.bottom),
                    ),
                    fixture.body.findViewById<View>(fragmentHostId).bounds(),
                )
                expected += listOf(Specs(exact(width), exact(bodyHeight)))
                actual += fixture.body.measures.toList()

                val titleView = fixture.bar.descendants.filterIsInstance<NativeRichTextView>()
                    .single { it.text.toString() == title }
                val resourceScale = titleView.resources.configuration.fontScale
                val fontSizePx = titleView.textSize
                assertEquals("$title resource scale for $window", window.fontScale, resourceScale, 0f)
                titleSizes[window.direction to window.fontScale] = fontSizePx
            }
        }
        assertEquals("Body measure specs for $windows", expected, actual)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val regular = titleSizes.getValue(direction to 1f)
            val large = titleSizes.getValue(direction to 2f)
            assertTrue(
                "$title font size at scale 1 in direction $direction is $regular",
                regular.isFinite() && regular > 0f,
            )
            assertTrue(
                "$title font size at scale 2 in direction $direction must exceed $regular, got $large",
                large.isFinite() && large > regular,
            )
        }
    }

    private fun inflate(layout: Int, window: WindowSize): Fixture {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(application.resources.configuration).apply { fontScale = window.fontScale }
        val context = ContextThemeWrapper(application.createConfigurationContext(config), R.style.Theme_Legacy_Test)
        val inflater = LayoutInflater.from(context).cloneInContext(context)
        inflater.factory2 = object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                val id = attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", View.NO_ID)
                return when {
                    name == "FrameLayout" && id == R.id.content_container -> RecordingFrameLayout(context, attrs)
                    name == FragmentContainerView::class.java.name && id == R.id.nav_host_fragment ->
                        // Keep the XML ID and sizing while leaving fragment navigation outside this measurement test.
                        FrameLayout(context, attrs)
                    else -> null
                }
            }

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
                onCreateView(null, name, context, attrs)
        }

        val host = FrameLayout(context).apply { layoutDirection = window.direction }
        val root = inflater.inflate(layout, host, false) as ViewGroup
        val bar = root.findViewById<ViewGroup>(R.id.app_bar_layout)
        val body = root.findViewById<RecordingFrameLayout>(R.id.content_container)
        val toolbar = bar.findViewById<NativeMailToolbar>(R.id.toolbar)
        val spinner = bar.findViewById<AccountSelectionSpinner>(R.id.accountSpinner)
        if (spinner == null) {
            toolbar.setHeading("Settings", "Mail and account preferences")
        } else {
            val account = UiFakeLegacyAccount.create(name = "Regional office mail and archive account")
            spinner.setTitle("Account settings")
            spinner.selection = account
            spinner.setAccounts(listOf(account))
        }

        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val insets = window.insets
        bar.setPadding(dp(insets.left), dp(insets.top), dp(insets.right), 0)
        body.setPadding(dp(insets.left), 0, dp(insets.right), dp(insets.bottom))
        host.addView(root)
        return Fixture(host, root, bar, body, toolbar, spinner)
    }

    private class RecordingFrameLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
        val measures = mutableListOf<Specs>()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures += Specs(widthMeasureSpec, heightMeasureSpec)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private data class Specs(val width: Int, val height: Int) {
        override fun toString() = "(${MeasureSpec.toString(width)}, ${MeasureSpec.toString(height)})"
    }

    private data class WindowSize(val width: Int, val direction: Int, val fontScale: Float, val insets: EdgeInsets)
    private data class EdgeInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

    private class Fixture(
        val host: FrameLayout,
        val root: ViewGroup,
        val bar: ViewGroup,
        val body: RecordingFrameLayout,
        private val toolbar: NativeMailToolbar,
        private val spinner: AccountSelectionSpinner?,
    ) : AutoCloseable {
        override fun close() {
            toolbar.close()
            spinner?.close()
        }
    }

    private fun View.bounds() = Rect(left, top, right, bottom)
    private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)
}
