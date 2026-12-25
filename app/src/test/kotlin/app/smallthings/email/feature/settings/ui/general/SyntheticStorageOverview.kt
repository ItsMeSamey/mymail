package app.smallthings.email.legacy.ui.settings.general

import android.animation.ValueAnimator
import android.app.Application
import android.app.LocaleManager
import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.net.Uri
import android.os.LocaleList
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import app.cash.turbine.test
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.logging.LogcatExporter
import app.smallthings.email.core.logging.SyncDebugLogExporter
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.PriorityQueue
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsIntegerSlider
import org.smallthingz.ui.ToolbarIconAction
import org.xmlpull.v1.XmlPullParser

internal fun syntheticOverview(database: Long?, attachments: Long?, images: Long?): StorageOverview {
    val readings = StorageCategory.entries.associateWith {
        when (it) {
            StorageCategory.MAIL_DATABASES -> database
            StorageCategory.ATTACHMENTS -> attachments
            StorageCategory.REMOTE_IMAGES -> images
            else -> 0L
        }
    }
    val total = readings.values.filterNotNull().sum()
    val complete = readings.values.none { it == null }
    return StorageOverview(total, false, readings, cacheBytes = images, appBytes = 0L,
        dataBytes = total.takeIf { complete }, breakdownMatchesTotal = complete,
        nonCacheDataBytes = if (complete && images != null) total - images else null)
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], qualifiers = "en")
class AppLanguageManagerTest {
    @Test
    fun frameworkLanguageChangeUpdatesResourcesAndTheNotificationLocale() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = AppLanguageManager(app, mock<SystemLocaleManager>())
        manager.init()
        assertThat(app.getString(R.string.search_action)).isEqualTo("Search")
        val qualifiers = RuntimeEnvironment.getQualifiers()
        try {
            RuntimeEnvironment.setQualifiers("fr")
            manager.onConfigurationChanged()
            assertThat(app.getString(R.string.search_action)).isEqualTo("Chercher")
            assertThat(manager.resourceLocales.value).isEqualTo(app.resources.configuration.locales)
            assertThat(manager.resourceLocales.value[0].language).isEqualTo("fr")
        } finally {
            RuntimeEnvironment.setQualifiers(qualifiers)
        }
    }

    @Test
    @Config(sdk = [36])
    fun startupAndLiveOverrideClearOnlyTheCurrentAppsLocaleAndSkipRedundantWrites() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var appLocales = LocaleList.forLanguageTags("de")
        val writes = mutableListOf<LocaleList>()
        val service = mock<LocaleManager>()
        whenever(service.applicationLocales).thenAnswer { appLocales }
        doAnswer {
            appLocales = it.getArgument(0)
            writes += appLocales
            null
        }.whenever(service).applicationLocales = org.mockito.kotlin.any()
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.LOCALE_SERVICE) service else super.getSystemService(name)
        }
        val system = app.resources.configuration.locales
        val manager = AppLanguageManager(context, mock())
        manager.init()
        manager.onConfigurationChanged()
        assertThat(writes).isEqualTo(listOf(LocaleList.getEmptyLocaleList()))

        appLocales = LocaleList.forLanguageTags("ar")
        manager.onConfigurationChanged()
        manager.onConfigurationChanged()
        assertThat(writes).isEqualTo(List(2) { LocaleList.getEmptyLocaleList() })
        assertThat(app.resources.configuration.locales).isEqualTo(system)
    }
}

@Config(sdk = [35], application = ReaderTestApp::class, qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class GeneralSettingsSearchBackTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun cancelledSearchKeepsQueryAndFreshBackRestoresInteractions() = checkBack(rtl = false)
    @Test @Config(qualifiers = "ar-rEG-ldrtl-w360dp-h640dp")
    fun cancelledRtlSearchKeepsQueryAndFreshBackRestoresInteractions() = checkBack(rtl = true)
    @Test fun searchBackCompletesWithSystemAnimationsDisabled() = checkBack(rtl = false, reducedMotion = true)

    private fun checkBack(rtl: Boolean, reducedMotion: Boolean = false) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val previousPause = ShadowChoreographer.isPaused()
        val previousFrame = ShadowChoreographer.getFrameDelay()
        val previousScale = ValueAnimator.getDurationScale()
        val scaleSetter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val controller = Robolectric.buildActivity(GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(context, "interaction_preferences"))
        try {
            if (reducedMotion) scaleSetter.invoke(null, 0f)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(true)
            controller.setup().visible()
            val activity = controller.get()
            repeat(80) { if (!activity.window.decorView.isAttachedToWindow) advancePausedFrames(16) }
            assertTrue("Interactions window must attach before gaining focus", activity.window.decorView.isAttachedToWindow)
            controller.windowFocusChanged(true)
            val manager = activity.supportFragmentManager
            val dispatcher = activity.onBackPressedDispatcher
            val container = activity.findViewById<ViewGroup>(R.id.generalSettingsContainer)
            val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
            fun View.visible() = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && getGlobalVisibleRect(Rect())
            fun state(): String = manager.fragments.joinToString { f ->
                val v = f.view
                "${f.javaClass.simpleName}=${f.lifecycle.currentState} ${v?.width}x${v?.height} " +
                    "visible=${v?.visible()} alpha=${v?.alpha} x=${v?.translationX} parent=${v?.parent === container}"
            } + " toolbar=${toolbar.width}x${toolbar.height} window=${toolbar.windowVisibility} focus=${activity.currentFocus}" +
                " stack=${manager.backStackEntryCount} query=${activity.settingsSearchQuery}" +
                " visibleNativeActions=" + toolbar.descendants.filterIsInstance<ToolbarIconAction>().count { it.visible() }
            fun await(description: String, condition: () -> Boolean) {
                repeat(80) {
                    if (condition()) return
                    advancePausedFrames(16)
                }
                fail("$description: ${state()}")
            }
            fun searchAction() = toolbar.descendants.filterIsInstance<ToolbarIconAction>()
                .singleOrNull { action ->
                    action.visible() && action.isEnabled &&
                        action.createAccessibilityNodeInfo()?.contentDescription == activity.getString(R.string.search_action)
                }
            await("Interactions and Search must be visible before opening") {
                val shown = manager.findFragmentById(container.id) as? GeneralSettingsFragment
                shown?.isResumed == true && shown.listView.visible() && searchAction() != null
            }
            val source = manager.findFragmentById(container.id) as GeneralSettingsFragment
            fun bounds(view: View) = Rect().also { assertTrue(view.getGlobalVisibleRect(it)) }
            val sourceBounds = bounds(source.requireView())
            assertEquals(0, manager.backStackEntryCount)
            assertTrue(searchAction()!!.performClick())
            val search = manager.findFragmentById(container.id) as SettingsSearchFragment
            val body = search.requireView() as ViewGroup
            val keyboard = shadowOf(requireNotNull(activity.getSystemService(InputMethodManager::class.java)))
            fun settled() = search.isResumed && body.visible() && body.parent === container &&
                body.alpha == 1f && body.translationX == 0f
            fun editor() = toolbar.descendants.filterIsInstance<EditText>().singleOrNull { it.visible() }
            await("Search must settle with the editor focused and keyboard visible") {
                settled() && editor()?.hasFocus() == true && keyboard.isSoftInputVisible
            }
            val field = requireNotNull(editor())
            val query = activity.getString(R.string.settings_theme_label)
            field.setText(query)
            field.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            fun firstResult() = body.descendants.filterIsInstance<SettingsActionRow>().firstOrNull { it.visible() }
            await("Submitting must hide the IME and keep a visible result") {
                !keyboard.isSoftInputVisible && field.isFocused && firstResult() != null
            }
            val result = requireNotNull(firstResult())
            val initialItem = toolbar.menu.findItem(R.id.search)
            val searchBounds = bounds(body)
            assertEquals(!reducedMotion, ValueAnimator.areAnimatorsEnabled())
            assertEquals(rtl, body.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            assertEquals(1, manager.backStackEntryCount)
            assertFalse("The expanded toolbar must yield Back to the IME and FragmentManager",
                toolbar.isBackInvokedCallbackEnabled)

            var commits = 0
            var cancels = 0
            val progress = mutableListOf<Float>()
            manager.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
                override fun onBackStackChanged() = Unit
                override fun onBackStackChangeProgressed(backEvent: BackEventCompat) { progress += backEvent.progress }
                override fun onBackStackChangeCancelled() { cancels++ }
                override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
                    if (fragment === search && pop) {
                        commits++
                    }
                }
            })
            fun event(p: Float) = BackEventCompat(if (rtl) container.width.toFloat() else 0f, 20f, p,
                if (rtl) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT)
            fun seek() {
                val before = progress.size
                dispatcher.dispatchOnBackStarted(event(0f))
                advancePausedFrames(32)
                dispatcher.dispatchOnBackProgressed(event(.25f))
                advancePausedFrames(16)
                val first = body.translationX
                dispatcher.dispatchOnBackProgressed(event(.65f))
                advancePausedFrames(16)
                assertEquals(listOf(.25f, .65f), progress.drop(before))
                val currentItem = toolbar.menu.findItem(R.id.search)
                if (reducedMotion) {
                    assertEquals(state(), 0f, first, 0f)
                    assertEquals(state(), 0f, body.translationX, 0f)
                    assertEquals(state(), 1f, body.alpha, 0f)
                } else {
                    assertTrue(state(), if (rtl) first < 0f else first > 0f)
                    assertTrue(state(), abs(body.translationX) > abs(first) && body.alpha > 0f && body.alpha < 1f)
                }
                assertSame(initialItem, currentItem)
                assertTrue(currentItem.isActionViewExpanded)
                assertEquals(query, activity.settingsSearchQuery)
            }
            seek()
            val releaseX = abs(body.translationX)
            val releaseAlpha = body.alpha
            dispatcher.dispatchOnBackCancelled()
            var animatedReturn = false
            await("Cancelled search must settle") {
                val distance = abs(body.translationX)
                if (distance > 0f && distance < releaseX && body.alpha > releaseAlpha && body.alpha < 1f) {
                    animatedReturn = true
                }
                settled() && cancels == 1
            }
            if (!reducedMotion) assertTrue("Cancel must animate the released Search surface back to rest", animatedReturn)
            assertEquals(searchBounds, bounds(body))
            assertEquals(0, commits)
            assertSame(search, manager.findFragmentById(container.id))
            assertSame(result, firstResult())
            assertSame(field, editor())
            assertTrue("The same mounted editor must retain its existing focus across cancellation", field.isFocused && field.hasFocus())
            assertEquals(query, field.text.toString())
            assertFalse(keyboard.isSoftInputVisible)
            assertEquals(1, manager.backStackEntryCount)
            seek()
            dispatcher.onBackPressed()
            if (!rtl && !reducedMotion) {
                await("Reopened search must be available through the visible native button") {
                    manager.backStackEntryCount == 0 && !toolbar.menu.findItem(R.id.search).isActionViewExpanded &&
                        searchAction() != null
                }
                assertEquals(1, commits)
                assertEquals("", activity.settingsSearchQuery)
                assertTrue(requireNotNull(searchAction()).performClick())
                val next = manager.findFragmentById(container.id) as SettingsSearchFragment
                assertNotSame(search, next)
                await("Fresh search must mount, focus and show the keyboard") {
                    next.isResumed && next.requireView().visible() && editor()?.isFocused == true && keyboard.isSoftInputVisible
                }
                assertEquals(1, manager.backStackEntryCount)
                val nextEditor = requireNotNull(editor())
                assertEquals("", nextEditor.text.toString())
                nextEditor.setText(query)
                nextEditor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                assertEquals(query, activity.settingsSearchQuery)
                assertFalse(keyboard.isSoftInputVisible)
                dispatcher.onBackPressed()
            }
            await("A fresh completed Back must restore the same visible subsection and toolbar") {
                source.isResumed && source.listView.visible() && manager.backStackEntryCount == 0 &&
                    !toolbar.menu.findItem(R.id.search).isActionViewExpanded && searchAction() != null
            }
            assertEquals(0f, source.requireView().translationX, 0f)
            assertEquals(1f, source.requireView().alpha, 0f)
            assertEquals(sourceBounds, bounds(source.requireView()))
            assertSame(source, manager.findFragmentById(container.id))
            assertEquals(1, commits)
            assertEquals("", activity.settingsSearchQuery)
            assertFalse(keyboard.isSoftInputVisible)
            assertFalse(activity.isFinishing)
        } finally {
            try { controller.close() } finally {
                if (reducedMotion) scaleSetter.invoke(null, previousScale)
                ShadowChoreographer.setFrameDelay(previousFrame)
                ShadowChoreographer.setPaused(previousPause)
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GeneralSettingsSimplificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `current XML indexes moved controls only in Interactions and excludes retired global controls`() {
        val index = SettingsSearchIndex(context, debugBuild = false, fontsDisabled = false)
        assertNotNull(index.find("privacy_incognito_keyboard", "interaction_preferences"))
        assertNotNull(index.find("notification_actions_settings", "interaction_preferences"))
        val removed = setOf(
            "privacy_hide_useragent", "privacy_hide_timezone", "client_id_preset_key",
            "quiet_time_enabled", "disable_notifications_during_quiet_time", "quiet_time_starts", "quiet_time_ends",
            "lock_screen_notification_visibility", "notification_summary_delete", "notification_show_contact_picture",
            "show_compose_button", "messagelist_change_contact_name_color", "messagelist_contact_name_color",
        )
        assertFalse(index.entries.any { it.key in removed })
        assertFalse(index.entries.any { it.screen in setOf("notification_preferences", "privacy_preferences") })
        assertFalse(index.entries.any { it.key in GeneralSettingsActivity.DEBUG_PREFERENCE_KEYS })
    }

    @Test
    fun `old initial and restored roots resolve to a real current settings screen`() {
        val roots = mutableSetOf<String>()
        context.resources.getXml(R.xml.general_settings).use { parser ->
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "PreferenceScreen") {
                    parser.getAttributeValue("http://schemas.android.com/apk/res/android", "key")?.let(roots::add)
                }
                parser.next()
            }
        }
        for (retired in listOf("notification_preferences", "privacy_preferences")) {
            assertFalse(retired in roots)
            val restoredRoot = requireNotNull(canonicalGeneralSettingsRoot(retired))
            assertTrue(restoredRoot in roots)
            val fragment = GeneralSettingsFragment.create(retired)
            assertEquals(restoredRoot, fragment.requireArguments().getString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT))
        }
        assertEquals("debug_preferences", canonicalGeneralSettingsRoot("debug_preferences"))
        assertEquals(null, canonicalGeneralSettingsRoot(null))
        assertEquals("unknown", canonicalGeneralSettingsRoot("unknown"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GeneralSettingsViewModelTest {
    private val logFileWriter = TestLogcatExporter()
    private val contentUri = mock<Uri>()
    private val viewModel = GeneralSettingsViewModel(
        logcatExporter = logFileWriter,
        syncDebugLogExporter = mock<SyncDebugLogExporter>(),
    )
    private val testCoroutineDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        Dispatchers.setMain(testCoroutineDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `export logs without errors`() = runTest {
        viewModel.uiState.test {
            viewModel.exportLogs(contentUri)

            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Exporting)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Success)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            testCoroutineDispatcher.scheduler.advanceUntilIdle()
            assertThat(cancelAndConsumeRemainingEvents()).isEmpty()
        }
    }

    @Test
    fun `export logs with consumer changing while LogFileWriter_writeLogTo is running`() = runTest {
        logFileWriter.shouldWait()

        val mutex = Mutex(locked = true)

        // The first consumer
        val job = launch(CoroutineName("ConsumerOne")) {
            var first = true
            val states = viewModel.uiState.onEach {
                if (first) {
                    first = false
                    mutex.unlock()
                }
            }.take(2).toList()

            assertThat(states[0]).isEqualTo(GeneralSettingsUiState.Idle)
            assertThat(states[1]).isEqualTo(GeneralSettingsUiState.Exporting)
        }

        // Wait until the "ConsumerOne" coroutine has collected the initial UI state
        mutex.lock()

        viewModel.exportLogs(contentUri)

        // Wait until the "ConsumerOne" coroutine has finished collecting items
        job.join()

        // The second consumer
        viewModel.uiState.test {
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Exporting)
            logFileWriter.resume()
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Success)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            testCoroutineDispatcher.scheduler.advanceUntilIdle()
            assertThat(cancelAndConsumeRemainingEvents()).isEmpty()
        }
    }

    @Test
    fun `export logs with IOException`() = runTest {
        logFileWriter.exception = IOException()

        viewModel.uiState.test {
            viewModel.exportLogs(contentUri)

            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Exporting)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Failure)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            testCoroutineDispatcher.scheduler.advanceUntilIdle()
            assertThat(cancelAndConsumeRemainingEvents()).isEmpty()
        }
    }

    @Test
    fun `export logs with IllegalStateException`() = runTest {
        logFileWriter.exception = IllegalStateException()

        viewModel.uiState.test {
            viewModel.exportLogs(contentUri)

            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Exporting)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Failure)
            assertThat(awaitItem()).isEqualTo(GeneralSettingsUiState.Idle)
            testCoroutineDispatcher.scheduler.advanceUntilIdle()
            assertThat(cancelAndConsumeRemainingEvents()).isEmpty()
        }
    }
}

class TestLogcatExporter : LogcatExporter {
    var exception: Throwable? = null
    private var mutex: Mutex? = null

    override suspend fun export(destination: Uri) {
        exception?.let { throw it }

        mutex?.lock()
    }

    fun shouldWait() {
        mutex = Mutex(locked = true)
    }

    fun resume() {
        mutex!!.unlock()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class InstallVolumeStorageTest {
    @Test fun missingSecondaryDirectoryPreservesAndroidInstallVolume() {
        val packageName = "example.synthetic.mail"
        val context = mock<Context>()
        val manager = mock<StorageStatsManager>()
        val storage = mock<StorageManager>()
        val stats = mock<StorageStats>()
        whenever(context.applicationInfo).thenReturn(ApplicationInfo())
        whenever(context.packageName).thenReturn(packageName)
        whenever(context.getSystemService(StorageStatsManager::class.java)).thenReturn(manager)
        whenever(context.getSystemService(StorageManager::class.java)).thenReturn(storage)
        whenever(context.getExternalFilesDirs(null)).thenReturn(arrayOfNulls<File>(1))
        whenever(context.externalCacheDirs).thenReturn(emptyArray())
        whenever(context.obbDirs).thenReturn(emptyArray())
        whenever(stats.appBytes).thenReturn(400L shl 20)
        whenever(stats.dataBytes).thenReturn(400L shl 20)
        whenever(stats.cacheBytes).thenReturn(90L shl 20)
        whenever(manager.queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle()))
            .thenReturn(stats)

        val report = PackageStorageUsage(context).read()
        assertThat(report.allVolumes).isNull()
        assertThat(report.installVolume).isEqualTo(PackageBytes(400L shl 20, 400L shl 20, 90L shl 20))
        verify(manager).queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle())
    }
}

class QuotaCandidateWindowTest : RobolectricTest() {
    private data class Key(val date: Long, val account: Long, val id: Long)

    @Test
    fun nativeBoundedWindowsMatchPriorHeapAcrossPageBoundaries() {
        val order = compareBy<Key> { it.date }.thenBy { it.account }.thenBy { it.id }
        val rows = List(681) { i ->
            val date = if (i == 128) Long.MIN_VALUE else ((i * 7) % 11).toLong()
            Key(date, (i % 5).toLong(), Long.MAX_VALUE - i)
        }
        for (visit in listOf(rows, rows.reversed(), rows.sortedWith(order))) {
            for (limit in listOf(1, 8, 59, 100)) {
                val baseline = PriorityQueue(order.reversed())
                val window = QuotaCandidateWindow<Key>(limit)
                for (row in visit) {
                    baseline.add(row)
                    if (baseline.size > limit) baseline.remove()
                    window.add(row.date, row.account, row.id, row)
                }
                assertEquals(baseline.sortedWith(order), window.finish())
            }
        }
    }

    @Test
    fun shortAndEmptyWindowsDoNotEmitUninitializedSlots() {
        assertEquals(emptyList<Key>(), QuotaCandidateWindow<Key>(100).finish())
        val window = QuotaCandidateWindow<String>(5)
        window.add(1, 2, Long.MAX_VALUE, "later")
        window.add(1, 2, 2, "earlier")
        window.add(1, 1, Long.MAX_VALUE, "other account")
        assertEquals(listOf("other account", "earlier", "later"), window.finish())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SettingsIntegerPreferenceTest {
    @get:Rule val windows = RobolectricVisibleWindowRule()

    @Test fun androidXRetainsTheRangeIncrementAndValueAcrossHolderRebinds() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val preference = ReverbSeekBarPreference(activity).apply {
                title = "Interval"
                min = 10
                max = 50
                seekBarIncrement = 5
                value = 20
                showSeekBarValue = true
            }
            val root = LayoutInflater.from(activity).inflate(preference.layoutResource, FrameLayout(activity), false)
            val holder = PreferenceViewHolder.createInstanceForTests(root)
            preference.onBindViewHolder(holder)
            activity.setContentView(root)
            host.visible().windowFocusChanged(true)
            val slider = root.findViewById<SettingsIntegerSlider>(androidx.preference.R.id.seekbar)
            assertEquals(10, slider.progress)
            assertEquals(40, slider.max)
            assertEquals(5, slider.keyProgressIncrement)
            assertTrue(slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            assertEquals(25, preference.value)
            preference.onBindViewHolder(holder)
            assertSame(slider, root.findViewById(androidx.preference.R.id.seekbar))
            assertEquals("25", root.findViewById<TextView>(androidx.preference.R.id.seekbar_value).text.toString())
        }
    }

    @Test fun cancelledDragsKeepTheStoredValueButACompletedDragCommits() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val preference = ReverbSeekBarPreference(activity).apply {
                min = 1
                max = 10
                value = 1
                updatesContinuously = false
            }
            val root = LayoutInflater.from(activity).inflate(preference.layoutResource, FrameLayout(activity), false)
            preference.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(root))
            activity.setContentView(root)
            host.visible().windowFocusChanged(true)
            val slider = root.findViewById<SettingsIntegerSlider>(androidx.preference.R.id.seekbar)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, fraction: Float) {
                val x = slider.paddingLeft + (slider.width - slider.paddingLeft - slider.paddingRight) * fraction
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, slider.height / 2f, 0)
                try { slider.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            fun drag() {
                touch(MotionEvent.ACTION_DOWN, 0.1f)
                touch(MotionEvent.ACTION_MOVE, 0.8f)
                assertTrue(slider.isUserInteractionActive && slider.progress > 0)
                assertEquals(1, preference.value)
            }
            drag()
            touch(MotionEvent.ACTION_CANCEL, 0.8f)
            assertEquals(0, slider.progress)
            assertEquals(1, preference.value)
            drag()
            slider.onWindowFocusChanged(false)
            assertEquals(0, slider.progress)
            assertEquals(1, preference.value)
            slider.onWindowFocusChanged(true)
            drag()
            touch(MotionEvent.ACTION_UP, 0.8f)
            assertTrue(preference.value > 1)
            assertEquals(slider.progress + preference.min, preference.value)
            val committed = preference.value
            touch(MotionEvent.ACTION_DOWN, 0.8f)
            touch(MotionEvent.ACTION_MOVE, 0.2f)
            assertTrue(slider.isUserInteractionActive && slider.progress + preference.min != committed)
            activity.setContentView(FrameLayout(activity))
            assertTrue(!slider.isAttachedToWindow && !slider.isUserInteractionActive)
            assertEquals(committed, preference.value)
        }
    }
}

class StorageDetailRowsTest {
    @Test
    fun warningStartsAboveTheLimitAndRetainedUnknownSurvivesRefresh() {
        fun usage(bytes: Long?, hasReading: Boolean = true) = StorageDetailRows.usage(
            group = false, hasReading = hasReading, measuring = true, failed = false, bytes = bytes,
            hasEligible = true, warning = true, target = false, limitMiB = 1,
        )
        assertFalse(usage(1L shl 20).aboveWarning)
        assertTrue(usage((1L shl 20) + 1).aboveWarning)
        assertEquals(StorageDetailRows.Size.Unknown, usage(null).size)
        assertEquals(StorageDetailRows.Size.Calculating, usage(null, hasReading = false).size)
    }

    @Test
    fun failedPageKeepsSelectionAndRemovalBlocksConcurrentActions() {
        fun rows(removing: Boolean) = StorageDetailRows.rows(
            group = false, warning = false, hasItems = true, hasRemovable = true, selecting = true,
            hasSelection = true, removing = removing, loading = false, listFailed = true, failedMore = true,
            hasNext = true, usageFailed = true,
        )
        val failed = rows(false)
        assertEquals(StorageDetailRows.Page.RetryMore, failed.page)
        assertTrue(failed.cancelSelection && failed.remove && failed.retryUsage)
        val busy = rows(true)
        assertEquals(StorageDetailRows.Status.Removing, busy.status)
        assertEquals(StorageDetailRows.Page.Hidden, busy.page)
        assertFalse(busy.itemsEnabled || busy.remove || busy.retryUsage || busy.refresh || busy.editPolicy)
        assertEquals(StorageDetailRows.Item.Disabled, StorageDetailRows.item(
            group = false, selecting = true, removing = true, removable = true, browsable = true,
        ))
    }

    @Test
    fun overflowingCategorySumCannotProduceShares() {
        val reading = syntheticOverview(Long.MAX_VALUE, Long.MAX_VALUE, 3L).copy(totalBytes = 1L)
        assertNull(reading.categorySlices())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StorageQuotaMaintenanceTest {
    private val attachments = StorageCategory.ATTACHMENTS

    @Test fun onlyCommittedStorageChangesInvalidateUsage() = runTest {
        val initial = StorageQuotaMaintenance.revisions.value
        StorageQuotaMaintenance.whileOpeningAttachment {
            assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial)
            assertThat(StorageQuotaMaintenance.removeWhileIdle { true }).isFalse()
        }
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial)
        StorageQuotaMaintenance.downloaded()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 1)
        assertThat(StorageQuotaMaintenance.removeWhileIdle { false }).isFalse()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 1)
        assertThat(StorageQuotaMaintenance.removeWhileIdle { true }).isTrue()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 2)
    }

    @Test fun disabledTargetsDoNoAccountingAndAFailedOwnerRetriesOnWrite() = runTest {
        val config = MutableStateFlow(NetworkSettings())
        val prefs = object : NetworkSettingsPreferenceManager {
            override fun getConfig() = config.value
            override fun getConfigFlow() = config
            override fun save(config: NetworkSettings): Unit = error("unused")
        }
        val visited = mutableListOf<StorageCategory>()
        var resolutions = 0
        val owner = object : MailPartQuotaStore {
            override suspend fun plan(category: StorageCategory, limit: Int, targetBytes: Long): MailQuotaPlan {
                assertThat(targetBytes).isEqualTo(64 * StorageLimits.BYTES_PER_MIB)
                visited += category
                return MailQuotaPlan(0, emptyList())
            }

            override suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean): Boolean =
                error("No candidate was offered")
        }
        val job = StorageQuotaMaintenance.start(backgroundScope, { prefs }, StandardTestDispatcher(testScheduler)) {
            resolutions++
            if (resolutions == 1) error("Synthetic unavailable store")
            owner
        }
        runCurrent()
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(0)
        config.value = NetworkSettings(storageLimits = StorageLimits().withValue(StorageLimitKey.ATTACHMENTS, 64))
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(1)
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(visited).isEqualTo(listOf(attachments))
        config.value = NetworkSettings()
        runCurrent()
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(2)
        job.cancel()
    }

    @Test fun targetUsesEligibleBytesOnlyAndStopsWhenChangedDuringEviction() = runTest {
        var allowed = true
        val removed = mutableListOf<String>()
        val candidates = listOf("one", "two", "three").map { StorageItem(it, it, null, 6, true) }
        val subject = StorageQuotaReconciler(
            plan = { _, _, _ -> MailQuotaPlan(18, candidates) },
            remove = { _, id, gate ->
                if (id == "two") allowed = false
                gate().also { if (it) removed += id }
            },
        )
        subject.trim(attachments, 6) { allowed }
        assertThat(removed).isEqualTo(listOf("one"))
        assertThat(allowed).isFalse()
    }

    @Test fun quotaCommitAndConsumerAdmissionAreOrdered() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var reading = false
        val eviction = launch {
            StorageQuotaMaintenance.removeWhileIdle {
                started.complete(Unit)
                finish.await()
                true
            }
        }
        started.await()
        val consumer = launch {
            StorageQuotaMaintenance.whileOpeningAttachment {
                reading = true
                assertThat(StorageQuotaMaintenance.removeWhileIdle { error("Reader owns source") }).isFalse()
            }
        }
        runCurrent()
        assertThat(reading).isFalse()
        finish.complete(Unit)
        eviction.join()
        consumer.join()
        assertThat(reading).isTrue()
    }

    @Test fun oneOversizeEntryCanMeetTargetWithoutEvictingOthers() = runTest {
        val candidates = listOf(StorageItem("old", "", null, 100, true), StorageItem("recent", "", null, 12, true))
        val removed = mutableListOf<String>()
        val subject = StorageQuotaReconciler(
            plan = { _, _, _ -> MailQuotaPlan(112, candidates) },
            remove = { _, id, _ -> removed.add(id) },
        )
        subject.trim(attachments, 64) { true }
        assertThat(removed).isEqualTo(listOf("old"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class SyncDebugLoggingAdmissionTest {
    private val destination = Uri.parse("content://synthetic.example.invalid/log")

    @Test
    fun `canceling picker does not enable capture or schedule a timer`() = runTest {
        val work = admitSyncDebugLogging(
            destination = null,
            grantAccess = { error("No destination") },
            schedule = { error("Capture was canceled") },
            enable = { error("Capture was canceled") },
        )

        assertThat(work).isNull()
    }

    @Test
    fun `capture stays off until the exact selected destination has an acknowledged timer`() = runTest {
        val acknowledged = CompletableDeferred<Unit>()
        val work = emptyFlow<WorkInfo?>()
        var granted = false
        var enabled = false
        val request = async {
            admitSyncDebugLogging(
                destination = destination,
                grantAccess = {
                    assertThat(it).isEqualTo(destination)
                    granted = true
                    val release: () -> Unit = { error("Successful work owns the grant") }
                    release
                },
                schedule = {
                    assertThat(granted).isTrue()
                    assertThat(it).isEqualTo(destination.toString())
                    acknowledged.await()
                    work
                },
                enable = { enabled = true },
            )
        }

        runCurrent()
        assertThat(granted).isTrue()
        assertThat(enabled).isFalse()
        acknowledged.complete(Unit)
        assertThat(request.await()).isEqualTo(work)
        assertThat(enabled).isTrue()
    }

    @Test
    fun `enqueue failure releases new grant without enabling capture`() = runTest {
        var released = false
        val failingEnqueue = IllegalStateException("Synthetic enqueue failure")
        val result = runCatching {
            admitSyncDebugLogging(
                destination = destination,
                grantAccess = { { released = true } },
                schedule = { throw failingEnqueue },
                enable = { error("Failed enqueue must not enable capture") },
            )
        }
        assertThat(result.exceptionOrNull()).isSameInstanceAs(failingEnqueue)
        assertThat(released).isTrue()
    }
}
