package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.descendants
import androidx.preference.Preference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.ReaderReplyForwardMode
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.mcp.api.McpSettingDefinition.Kind
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.legacy.ui.settings.LegacyMcpAppSettings
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.accessibility.AccessibilityNodeInfo
import android.view.View
import smallthingz.ui.components.NativeDropdown
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.SettingsViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeSettingsRow

@Config(sdk = [28], qualifiers = "w360dp-h320dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class GeneralSettingsSearchRevealTest : LegacyUiRobolectricTest() {
    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun languageSearchRevealsHomeChooserAndPersistsItsSelection() = withExpandedSettingsSearch { search ->
        val accounts = FakeLegacyAccountManager(listOf(UiFakeLegacyAccount.create(name = "Work")))
        loadKoinModules(module {
            viewModel { SettingsViewModel(accounts, java.util.concurrent.Executor { it.run() }) }
        })
        val result = SettingsSearchIndex(search, false, false).search(search.getString(R.string.settings_language_label))
            .single { it.key == LANGUAGE_SETTING_KEY }
        assertNull(result.screen)
        search.openSettingsSearchResult(result.key, result.screen)
        val intent = checkNotNull(shadowOf(search).nextStartedActivity)
        assertEquals(SettingsActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(SettingsActivity.REVEAL_LANGUAGE, false))
        val home = Robolectric.buildActivity(SettingsActivity::class.java, intent)
        try {
            ShadowChoreographer.setPaused(false)
            try { home.create().start().postCreate(null).resume().postResume().visible() } finally { ShadowChoreographer.setPaused(true) }
            val decor = home.get().window.decorView as ViewGroup
            val looper = shadowOf(Looper.getMainLooper())
            fun await(condition: () -> Boolean) {
                repeat(80) {
                    if (condition()) return
                    looper.idleFor(Duration.ofMillis(16))
                }
                assertTrue(condition())
            }
            await { decor.isAttachedToWindow }
            home.windowFocusChanged(true)
            val store = GlobalContext.get().get<GeneralSettingsDataStore>()
            val languages = supportedAppLanguages(search.resources)
            await { decor.findViewById<View>(R.id.settings_list_language_item)?.isShown == true }
            val field = decor.findViewById<View>(R.id.settings_list_language_item)
            System.getProperty("mail.settings.captureDir")?.let { dir ->
                val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                try {
                    decor.draw(Canvas(bitmap))
                    val path = java.io.File(dir, "settings-home-language.png")
                    path.parentFile?.mkdirs()
                    path.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    bitmap.recycle()
                }
            }
            val list = home.get().findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.settings_list)
            await {
                val bounds = Rect()
                decor.hasWindowFocus() && !list.isLayoutRequested && !field.isLayoutRequested &&
                    !list.hasPendingAdapterUpdates() && list.itemAnimator?.isRunning != true &&
                    field.getGlobalVisibleRect(bounds) && bounds.width() == field.width && bounds.height() == field.height
            }
            val current = store.getString(LANGUAGE_SETTING_KEY, "").orEmpty()
            val options = languages.keys.toList()
            val index = options.indexOf(current)
            check(index >= 0 && options.size > 1)
            val forward = index < options.lastIndex
            val chosen = options[if (forward) index + 1 else index - 1]
            assertTrue(field.performClick())
            fun wheel() = decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                it.isShown && it.width > 0 && it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker"
            }
            await { wheel() != null }
            val picker = checkNotNull(wheel())
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            assertTrue(picker.performAccessibilityAction(action, null))
            await {
                picker.descendants.filterIsInstance<NativeDropdown<*>>().any {
                    it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                        it.createAccessibilityNodeInfo()?.contentDescription == languages.getValue(chosen)
                }
            }
            home.get().onBackPressedDispatcher.onBackPressed()
            await { store.getString(LANGUAGE_SETTING_KEY, "") == chosen }
        } finally {
            home.close()
        }
    }

    @Test
    fun connectedAppsSearchOpensThePrivateActivityAndPreservesTheQueryForBack() = withExpandedSettingsSearch { activity ->
        loadKoinModules(module {
            single<app.smallthings.email.feature.mcp.api.McpSettingsNavigation> {
                app.smallthings.email.feature.mcp.ui.DefaultMcpSettingsNavigation()
            }
        })
        val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
        val looper = shadowOf(Looper.getMainLooper())
        var editor: EditText? = null
        repeat(25) {
            if (editor == null) {
                looper.idleFor(Duration.ofMillis(16))
                editor = toolbar.descendants.filterIsInstance<EditText>().singleOrNull { it.isShown && it.width > 0 }
            }
        }
        checkNotNull(editor) { "The expanded Settings search editor must be visible" }.setText("Connections")
        assertEquals("Connections", activity.settingsSearchQuery)
        val results = activity.supportFragmentManager.findFragmentByTag("settings_search") as SettingsSearchFragment
        var row: NativeSettingsRow? = null
        repeat(25) {
            if (row == null) {
                looper.idleFor(Duration.ofMillis(16))
                row = (results.requireView() as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>().singleOrNull {
                    it.isShown && it.getGlobalVisibleRect(Rect()) &&
                        it.titleView.text.toString() == activity.getString(R.string.mcp_connected_apps)
                }
            }
        }
        assertTrue(checkNotNull(row) { "The unique Connected apps result must be visible" }.performClick())
        val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(app.smallthings.email.feature.mcp.ui.McpSettingsActivity::class.java.name, intent.component?.className)
        assertEquals("Connections", activity.settingsSearchQuery)
        assertTrue(results.isVisible)
    }

    @Test
    fun submittingSettingsSearchHidesImeAndKeepsTheResultsOpen() = withExpandedSettingsSearch { activity ->
        val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        val editor = toolbar.descendants.filterIsInstance<EditText>().single { it.isShown }
        assertTrue(editor.requestFocus())
        assertTrue(editor.isAttachedToWindow && editor.hasFocus())
        assertNotNull(editor.windowToken)
        assertSame(activity.window.decorView.windowToken, editor.windowToken)
        val input = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        input.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        val keyboard = shadowOf(input)
        assertTrue(keyboard.isSoftInputVisible)
        editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertTrue("Empty submit keeps the keyboard available", keyboard.isSoftInputVisible)

        val label = activity.getString(R.string.settings_theme_label)
        editor.setText(label)
        val results = activity.supportFragmentManager.findFragmentByTag("settings_search") as SettingsSearchFragment
        val body = results.requireView() as ViewGroup
        val firstResult = body.descendants.filterIsInstance<NativeSettingsRow>().first { it.isShown }
        editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertFalse("Nonempty submit should dismiss the IME", keyboard.isSoftInputVisible)
        assertEquals(label, editor.text.toString())
        assertEquals(label, activity.settingsSearchQuery)
        assertTrue(toolbar.menu.findItem(R.id.search).isActionViewExpanded)
        assertSame(results, activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer))
        assertSame(firstResult, body.descendants.filterIsInstance<NativeSettingsRow>().first { it.isShown })
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(toolbar.menu.findItem(R.id.search).isActionViewExpanded)
        assertEquals("", activity.settingsSearchQuery)
    }

    @Test
    fun offscreenSearchResultIsHighlightedAfterItsFirstLayout() = withExpandedSettingsSearch { activity ->
        val looper = shadowOf(Looper.getMainLooper())
        val key = "notification_actions_settings"
        activity.openSettingsSearchResult(key, "interaction_preferences")
        activity.supportFragmentManager.executePendingTransactions()
        val target = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
        val list = target.listView
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
        assertTrue(position >= 0)
        assertNull("The selected row must start offscreen", list.findViewHolderForAdapterPosition(position))
        fun revealedRow(): NativeSettingsRow? {
            val holder = list.findViewHolderForAdapterPosition(position) ?: return null
            return (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>()
                .singleOrNull { it.isShown && it.getGlobalVisibleRect(Rect()) }
        }

        // Let the actual window traverse and deliver normal UI work. Sample within the
        // brief search-result highlight without prescribing a handler/layout ordering.
        var action = revealedRow()
        repeat(25) {
            if (action?.isSelected != true) {
                looper.idleFor(Duration.ofMillis(16))
                action = revealedRow()
            }
        }
        val result = checkNotNull(action) { "The exact offscreen preference must become visible" }
        assertTrue("The exact offscreen preference must receive the reveal highlight", result.isSelected)
        assertTrue("The search destination must be visible", target.isVisible)
        assertTrue("The exact result must remain keyboard-focusable", result.isFocusable)
        if (!result.isInTouchMode || result.isFocusableInTouchMode) {
            assertTrue("The exact result must receive keyboard focus", result.isFocused)
        }
    }

    @Test
    fun storageSearchOpensNativeCacheLimitAndRebindsOwnerChanges() = withExpandedSettingsSearch { activity ->
        val key = "remoteImageCacheSizeMiB"
        activity.openSettingsSearchResult(key, "storage_preferences")
        activity.supportFragmentManager.executePendingTransactions()
        val target = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
        val usage = checkNotNull(target.findPreference<StorageUsagePreference>("storage_usage"))
        assertFalse(usage.isSelectable)
        assertFalse(usage.isPersistent)
        val choice = checkNotNull(target.findPreference<ReverbDropdownPreference>(key))
        assertEquals(activity.getString(R.string.email_storage_preferences), target.preferenceScreen.title)
        assertEquals(listOf("16", "32", "64", "128", "256"), choice.entryValues.map(CharSequence::toString))
        assertEquals("64", choice.value)

        val owner = GlobalContext.get().get<NetworkSettingsPreferenceManager>()
        choice.value = "128"
        assertEquals(128, owner.getConfig().remoteImageCacheSizeMiB)

        val api = LegacyMcpAppSettings({ GlobalContext.get().get() }, mock(), mock(), activity.resources)
        assertEquals(choice.value, api.read(null, key))
        assertEquals("16", api.write(null, key, "16") { commit -> commit() })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        assertEquals("16", choice.value)
    }

    @Test
    fun readerReplyForwardChoiceSharesItsOwnerWithMcp() = withExpandedSettingsSearch { activity ->
        val key = READER_REPLY_FORWARD_MODE_PREFERENCE
        activity.openSettingsSearchResult(key, "interaction_preferences")
        activity.supportFragmentManager.executePendingTransactions()
        val target = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        val choice = checkNotNull(target.findPreference<ReverbDropdownPreference>(key))
        val owner = GlobalContext.get().get<InteractionSettingsPreferenceManager>()
        val menu = ReaderReplyForwardMode.Menu
        val direct = ReaderReplyForwardMode.TapPrimaryHoldAlternate
        val values = listOf(menu.name, direct.name)
        assertEquals(values, choice.entryValues.map(CharSequence::toString))
        assertEquals(menu.name, choice.value)

        // This is the activation callback of the bound dropdown. The owner rebinds the field
        // and suppresses a second AndroidX write.
        assertFalse(choice.callChangeListener(direct.name))
        assertEquals(direct, owner.getConfig().readerReplyForwardMode)
        assertEquals(direct.name, choice.value)

        val api = LegacyMcpAppSettings({ GlobalContext.get().get() }, mock(), mock(), activity.resources)
        assertTrue(key in api.keys(null))
        val definition = api.describe(null, key)
        assertEquals(Kind.CHOICE, definition.kind)
        assertEquals(values, definition.choices)
        assertEquals(direct.name, api.read(null, key))
        val invalid = runCatching { api.write(null, key, "invalid") { error("Unexpected commit") } }
        assertEquals(McpSettingException.Reason.INVALID_VALUE, (invalid.exceptionOrNull() as McpSettingException).reason)
        assertEquals(menu.name, api.write(null, key, menu.name) { commit -> commit() })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        assertEquals(menu.name, choice.value)
    }

    @Test
    @Config(application = ReaderTestApp::class)
    fun nativeStorageRefreshRowDispatchesToTheResumedFragment() = withExpandedSettingsSearch { activity ->
        val fragmentManager = activity.supportFragmentManager
        activity.openSettingsSearchResult("remoteImageCacheSizeMiB", "storage_preferences")
        fragmentManager.executePendingTransactions()
        val target = fragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
        val key = "refresh_storage_usage"
        val refresh = checkNotNull(target.findPreference<ReverbActionPreference>(key)) {
            "Storage must expose a native refresh action"
        }
        assertTrue(refresh.isSelectable)
        assertFalse(refresh.isPersistent)

        val list = target.listView
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
        assertTrue(position >= 0)
        list.scrollToPosition(position)
        val looper = shadowOf(Looper.getMainLooper())
        fun visibleRow(): NativeSettingsRow? {
            val holder = list.findViewHolderForAdapterPosition(position) ?: return null
            return (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>()
                .singleOrNull { it.isShown && it.getGlobalVisibleRect(Rect()) }
        }

        var row = visibleRow()
        repeat(25) {
            if (row == null || refresh.onPreferenceClickListener == null) {
                looper.idleFor(Duration.ofMillis(16))
                row = visibleRow()
            }
        }
        val action = checkNotNull(row) { "The refresh action must be visible after scrolling" }
        assertTrue(action.isEnabled && action.isFocusable)
        assertEquals(refresh.title.toString(), action.titleView.text.toString())
        assertTrue(action.contentDescription.toString().contains(refresh.title.toString()))

        val listener = checkNotNull(refresh.onPreferenceClickListener) {
            "The resumed Storage fragment must own refresh"
        }
        var admitted = false
        refresh.onPreferenceClickListener = Preference.OnPreferenceClickListener { clicked ->
            admitted = listener.onPreferenceClick(clicked)
            admitted
        }
        try {
            assertTrue(action.performClick())
            assertTrue("The native row must dispatch to the Fragment refresh owner", admitted)
        } finally {
            refresh.onPreferenceClickListener = listener
        }

        fragmentManager.beginTransaction().hide(target).commitNow()
        assertFalse("A hidden Storage fragment must reject a stale refresh action", listener.onPreferenceClick(refresh))
    }

    private fun withExpandedSettingsSearch(runTest: (GeneralSettingsActivity) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val controller = Robolectric.buildActivity(
            GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(context, "interaction_preferences"),
        )
        var primaryFailure: Throwable? = null
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            // Bootstrap the window, then let the bounded looper steps drive real frame work.
            ShadowChoreographer.setPaused(false)
            try {
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(true)
            }
            val activity = controller.get()
            val decor = activity.window.decorView
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            activity.supportFragmentManager.executePendingTransactions()
            val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
            assertTrue(toolbar.menu.findItem(R.id.search).expandActionView())
            assertNotNull(activity.supportFragmentManager.findFragmentByTag("settings_search"))
            assertTrue(decor.width > 0 && decor.height > 0)
            runTest(activity)
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                controller.close()
            } catch (cleanupFailure: Throwable) {
                val primary = primaryFailure ?: throw cleanupFailure
                if (primary !== cleanupFailure) primary.addSuppressed(cleanupFailure)
            } finally {
                ShadowChoreographer.setPaused(previousPause)
                ShadowChoreographer.setFrameDelay(previousDelay)
            }
        }
    }
}
