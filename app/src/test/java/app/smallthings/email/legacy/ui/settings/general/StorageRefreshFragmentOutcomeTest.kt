package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.android.R
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import smallthingz.ui.components.NativeSettingsRow

/** Real Fragment, scanner, native preference and I/O dispatcher; only account files are synthetic. */
@Config(application = ReaderTestApp::class, sdk = [28], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class StorageRefreshFragmentOutcomeTest : LegacyUiRobolectricTest() {
    @get:Rule val temp = TemporaryFolder()

    @Test
    // Only the clock read in the real refresh coordinator needs Robolectric substitution.
    @Config(instrumentedPackages = ["app.smallthings.email.legacy.ui.settings.general.StorageUsageRefresh"])
    fun visibleRefreshUpdatesMeasurementAndTimeAndRetainsThemOnFailureUntilRetry() = withStorage { screen ->
        screen.awaitBytes(100)
        val before = screen.refresh.summary.toString()
        assertTrue(before.startsWith(screen.updatedPrefix))
        screen.assertVisibleDatabaseBytes(100)

        val beforeRefresh = android.os.SystemClock.uptimeMillis()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        assertEquals(Duration.ofMinutes(2).toMillis(), android.os.SystemClock.uptimeMillis() - beforeRefresh)
        screen.database.writeBytes(ByteArray(250))
        screen.clickRefresh()
        screen.awaitBytes(250)
        val updated = screen.refresh.summary.toString()
        assertNotEquals(before, updated)
        screen.assertVisibleDatabaseBytes(250)
        screen.assertVisibleRefreshDetail(updated)

        screen.fail.set(true)
        screen.database.writeBytes(ByteArray(500))
        screen.clickRefresh()
        val failure = screen.activity.getString(R.string.email_storage_refresh_failed)
        screen.await { screen.refresh.summary.toString().startsWith(failure) }
        assertEquals(250L, screen.usage.usage?.categories?.get(StorageCategory.MAIL_DATABASES))
        assertEquals("$failure\n$updated", screen.refresh.summary.toString())
        screen.assertVisibleDatabaseBytes(250)
        screen.assertVisibleRefreshDetail("$failure\n$updated")

        screen.fail.set(false)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        screen.clickRefresh()
        screen.awaitBytes(500)
        assertFalse(screen.refresh.summary.toString().contains(failure))
        assertNotEquals(updated, screen.refresh.summary.toString())
        screen.assertVisibleDatabaseBytes(500)
    }

    @Test
    fun stoppedAndDestroyedFragmentRejectsOldActionsAndCannotPublishAnInFlightScan() = withStorage { screen ->
        screen.awaitBytes(100)
        val previous = screen.usage.usage
        val gate = ScanGate()
        screen.nextGate.set(gate)
        screen.database.writeBytes(ByteArray(350))
        val staleListener = checkNotNull(screen.refresh.onPreferenceClickListener)
        screen.clickRefresh()
        screen.await { gate.entered.count == 0L }
        val stoppedWork = try {
            screen.controller.pause().stop()
            assertFalse(staleListener.onPreferenceClick(screen.refresh))
            screen.awaitCancelledViewWork()
        } finally {
            gate.release.countDown()
        }
        screen.await {
            stoppedWork.all { it.isCompleted } && screen.refresh.onPreferenceClickListener == null
        }
        assertEquals(previous, screen.usage.usage)

        screen.controller.start().resume().visible().windowFocusChanged(true)
        screen.awaitBytes(350)
        val resumed = screen.usage.usage
        val destroyGate = ScanGate()
        screen.nextGate.set(destroyGate)
        screen.database.writeBytes(ByteArray(700))
        val retiredListener = checkNotNull(screen.refresh.onPreferenceClickListener)
        screen.clickRefresh()
        screen.await { destroyGate.entered.count == 0L }
        try {
            screen.controller.pause().stop().destroy()
            screen.destroyed = true
            assertFalse(retiredListener.onPreferenceClick(screen.refresh))
            assertTrue(screen.viewJob.isCancelled)
        } finally {
            destroyGate.release.countDown()
        }
        screen.await {
            screen.viewJob.isCompleted && screen.refresh.onPreferenceClickListener == null
        }
        assertEquals(resumed, screen.usage.usage)
    }

    private class ScanGate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    private inner class Screen(
        val controller: ActivityController<GeneralSettingsActivity>,
        val database: File,
        val fail: AtomicBoolean,
        val nextGate: AtomicReference<ScanGate?>,
    ) {
        val activity = controller.get()
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
        val viewJob = checkNotNull(fragment.viewLifecycleOwner.lifecycleScope.coroutineContext[Job])
        val usage = checkNotNull(fragment.findPreference<StorageUsagePreference>("storage_usage"))
        val refresh = checkNotNull(fragment.findPreference<ReverbActionPreference>("refresh_storage_usage"))
        val updatedPrefix = activity.getString(R.string.email_storage_updated).substringBefore("%1\$s")
        var destroyed = false

        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                Thread.yield()
            }
            assertTrue("Fragment/scanner did not reach the expected outcome", condition())
        }

        fun awaitCancelledViewWork(): List<Job> {
            var cancelled = emptyList<Job>()
            await {
                cancelled = viewJob.descendants().filter { it.isCancelled && !it.isCompleted }.toList()
                cancelled.isNotEmpty()
            }
            return cancelled
        }

        private fun Job.descendants(): Sequence<Job> = children.flatMap { child ->
            sequenceOf(child) + child.descendants()
        }

        fun awaitBytes(bytes: Long) = await {
            usage.usage?.categories?.get(StorageCategory.MAIL_DATABASES) == bytes && refresh.summary?.toString()?.startsWith(updatedPrefix) == true
        }

        private fun row(key: String, title: String): NativeSettingsRow {
            val list = fragment.listView
            val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            assertTrue(position >= 0)
            list.scrollToPosition(position)
            var result: NativeSettingsRow? = null
            await {
                val holder = list.findViewHolderForAdapterPosition(position)
                result = (holder?.itemView as? ViewGroup)?.descendants?.filterIsInstance<NativeSettingsRow>()
                    ?.singleOrNull { it.titleView.text.toString() == title && it.isShown && it.getGlobalVisibleRect(Rect()) }
                result != null
            }
            return checkNotNull(result)
        }

        fun clickRefresh() {
            await { refresh.onPreferenceClickListener != null }
            val action = row("refresh_storage_usage", refresh.title.toString())
            assertTrue(action.isEnabled && action.isFocusable)
            assertTrue(action.performClick())
        }

        fun assertVisibleDatabaseBytes(bytes: Long) {
            val category = row("storage_MAIL_DATABASES", activity.getString(R.string.email_storage_mail_database))
            val expected = activity.storageSize(bytes)
            assertTrue(category.detailView.text.toString().startsWith(expected))
            assertTrue(category.detailView.createAccessibilityNodeInfo().text.toString().startsWith(expected))
        }

        fun assertVisibleRefreshDetail(expected: String) {
            val action = row("refresh_storage_usage", refresh.title.toString())
            await { action.detailView.text.toString() == expected }
            assertTrue(action.contentDescription.toString().contains(expected))
        }
    }

    private fun withStorage(test: (Screen) -> Unit) {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = temp.newFile("synthetic.db").apply { writeBytes(ByteArray(100)) }
        val attachments = temp.newFolder("attachments")
        val fail = AtomicBoolean(false)
        val gate = AtomicReference<ScanGate?>(null)
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount> { on { id } doReturn accountId }
        val accounts = mock<LegacyAccountManager> {
            on { findAll() } doReturn listOf(account)
            on { observeAll() } doReturn flowOf(listOf(account))
        }
        val files = object : StorageFilesProvider {
            override fun getDatabaseFile(): File {
                gate.getAndSet(null)?.let { current ->
                    current.entered.countDown()
                    check(current.release.await(5, TimeUnit.SECONDS)) { "Synthetic scanner gate timed out" }
                }
                if (fail.get()) throw IOException("Synthetic storage unavailable")
                return database
            }
            override fun getAttachmentDirectory(): File = attachments
        }
        val factory = mock<StorageFilesProviderFactory>()
        whenever(factory.createStorageFilesProvider(accountId)).thenReturn(files)
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<StorageFilesProviderFactory> { factory }
            single<LocalStorageManager> {
                object : LocalStorageManager {
                    override suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview = error("Unexpected protocol read in UI test")
        override suspend fun overview(): StorageOverview {
                        val usage = StorageUsageReader(accounts, factory) { attachments }.readLocal()
                        return syntheticOverview(usage.mailDatabases, usage.attachments, usage.remoteImages)
                    }
                    override suspend fun list(category: StorageCategory, after: String?) = StoragePage(emptyList(), null)
                    override suspend fun remove(category: StorageCategory, id: String) = false
                }
            }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val controller = Robolectric.buildActivity(GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(application, "storage_preferences"))
        var screen: Screen? = null
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(false)
            try {
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(true)
            }
            controller.get().supportFragmentManager.executePendingTransactions()
            screen = Screen(controller, database, fail, gate)
            test(screen)
        } finally {
            gate.getAndSet(null)?.release?.countDown()
            if (screen?.destroyed != true) controller.close()
            ShadowChoreographer.setFrameDelay(previousDelay)
            ShadowChoreographer.setPaused(previousPause)
        }
    }
}
