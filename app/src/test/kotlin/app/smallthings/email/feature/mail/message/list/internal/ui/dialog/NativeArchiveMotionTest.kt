package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.descendants
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.domain.AccountFolderError
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.outcome.Outcome
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Effect
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.runtime.MonotonicFrameClock
import java.time.Duration

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeArchiveMotionTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun lookupFailureShowsLocalizedHeadingEvenWithoutExceptionDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            DialogHarness().use { h ->
                val heading = h.activity.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)
                for (detail in listOf(null, "   ", "Folder list unavailable")) {
                    val model = h.archiveModel({ Outcome.failure(AccountFolderError(Exception(detail))) })
                    model.event(Event.MoveNext)
                    runCurrent()
                    h.show(model.state.value)
                    assertTrue("The lookup failure must remain visible for detail '$detail'", heading in h.visibleLabels())
                    val detailLabel = h.activity.getString(
                        R.string.setup_archive_folder_dialog_error_retrieve_folders_detailed_message, detail,
                    )
                    assertEquals(!detail.isNullOrBlank(), detailLabel in h.visibleLabels())
                    assertFalse(h.action(1).isEnabled)
                }
                val empty = h.archiveModel({ Outcome.success(emptyList()) })
                empty.event(Event.MoveNext)
                runCurrent()
                h.show(empty.state.value)
                assertFalse(heading in h.visibleLabels())
                assertFalse(h.action(1).isEnabled)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun saveFailureKeepsLoadedChoicesAndAllowsSavingADifferentFolder() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            lateinit var model: SetupArchiveFolderDialogViewModel
            DialogHarness { model.event(it) }.use { h ->
                val folders = listOf(
                    RemoteFolder(1L, "a", "First", FolderType.INBOX),
                    RemoteFolder(2L, "b", "Second", FolderType.INBOX),
                )
                val attempts = mutableListOf<RemoteFolder>()
                model = h.archiveModel({ Outcome.success(folders) }, { _, folder ->
                    attempts += folder
                    if (attempts.size == 1) Outcome.failure(SetAccountFolderOutcome.Error.UnhandledError(Exception("Save failed")))
                    else Outcome.success(SetAccountFolderOutcome.Success)
                })
                model.event(Event.MoveNext)
                runCurrent()
                h.show(model.state.value)
                val originalRow = h.view.findViewWithTag<View>(folders.last())
                assertNotNull(originalRow)
                assertTrue(h.action(1).performClick())
                runCurrent()
                h.show(model.state.value)
                val heading = h.activity.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)
                val saveError = h.activity.getString(R.string.setup_archive_folder_unhandled_error, "Save failed")
                assertFalse("The folder lookup succeeded", heading in h.visibleLabels())
                assertTrue(saveError in h.visibleLabels())
                assertSame(originalRow, h.view.findViewWithTag<View>(folders.last()))
                assertTrue(originalRow.performClick())
                assertEquals(folders.last(), (model.state.value as State.ChooseArchiveFolder).selectedFolder)
                h.show(model.state.value)
                assertFalse(saveError in h.visibleLabels())
                assertTrue(h.action(1).performClick())
                runCurrent()
                assertEquals(folders, attempts)
                assertTrue(model.state.value is State.Closed)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun missingAccountDuringSaveKeepsSelectionAndShowsGenericError() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            lateinit var model: SetupArchiveFolderDialogViewModel
            DialogHarness { model.event(it) }.use { h ->
                val folders = listOf(
                    RemoteFolder(1L, "a", "First", FolderType.INBOX),
                    RemoteFolder(2L, "b", "Second", FolderType.INBOX),
                )
                val attempts = mutableListOf<RemoteFolder>()
                model = h.archiveModel({ Outcome.success(folders) }, { _, folder ->
                    attempts += folder
                    Outcome.failure(SetAccountFolderOutcome.Error.AccountNotFound)
                })
                val effects = mutableListOf<Effect>()
                backgroundScope.launch { model.collectEffects { effects += it } }
                model.event(Event.MoveNext)
                runCurrent()
                h.show(model.state.value)
                val selected = folders.last()
                assertTrue(checkNotNull(h.view.findViewWithTag<View>(selected)).performClick())
                h.show(model.state.value)
                assertTrue(h.action(1).performClick())
                assertTrue((model.state.value as State.ChooseArchiveFolder).isSaving)
                runCurrent()

                val failed = model.state.value as State.ChooseArchiveFolder
                val error = "This account is no longer available."
                assertEquals(listOf(selected), attempts)
                assertEquals(folders, failed.folders)
                assertEquals(selected, failed.selectedFolder)
                assertFalse(failed.isSaving)
                assertEquals(error, failed.errorMessage)
                assertTrue(effects.isEmpty())
                h.show(failed)
                assertTrue(error in h.visibleLabels())
                assertTrue(h.action(1).isEnabled)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun pendingSaveRunsOnceAndLateFailureCannotReopenDismissedChooser() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            DialogHarness().use { h ->
                val folder = RemoteFolder(1L, "a", "First", FolderType.INBOX)
                val release = CompletableDeferred<Unit>()
                var attempts = 0
                val model = h.archiveModel({ Outcome.success(listOf(folder)) }, { _, _ ->
                    attempts++
                    release.await()
                    Outcome.failure(SetAccountFolderOutcome.Error.UnhandledError(Exception("Late failure")))
                })
                AutoCloseable {
                    release.complete(Unit)
                    runCurrent()
                }.use {
                    model.event(Event.MoveNext)
                    runCurrent()
                    model.event(Event.OnDoneClicked)
                    model.event(Event.OnDoneClicked)
                    runCurrent()
                    h.show(model.state.value)
                    assertEquals(1, attempts)
                    assertFalse(h.action(0).isEnabled)
                    assertFalse(h.action(1).isEnabled)
                    model.event(Event.OnDismissClicked)
                    runCurrent()
                    assertTrue(model.state.value is State.Closed)
                }
                assertTrue(model.state.value is State.Closed)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun DialogHarness.visibleLabels() = view.descendants.filterIsInstance<TextView>()
        .filter { it.isShown }.map { it.text.toString() }.toList()

    private fun DialogHarness.archiveModel(
        lookup: DomainContract.UseCase.GetAccountFolders,
        save: DomainContract.UseCase.SetArchiveFolder = DomainContract.UseCase.SetArchiveFolder { _, _ -> error("Unexpected save") },
    ): SetupArchiveFolderDialogViewModel {
        val settings = GeneralSettings(platformConfigProvider = mock())
        val manager = mock<GeneralSettingsManager> { on { getConfig() } doReturn settings }
        val strings = object : StringsResourceManager {
            override fun stringResource(resourceId: Int): String = activity.getString(resourceId)
            override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String =
                activity.resources.getString(resourceId, *formatArgs)
        }
        return SetupArchiveFolderDialogViewModel(
            accountId = AccountIdFactory.create(), logger = mock(), getAccountFolders = lookup,
            createArchiveFolder = mock(), setArchiveFolder = save, resourceManager = strings,
            generalSettingsManager = manager,
        )
    }

    @Test fun `same class syncing and error updates retain attached editor and selection`() {
        DialogHarness().use { h ->
            h.show(State.CreateArchiveFolder("Archive"))
            val editor = h.view.findViewById<NativeTextField>(R.id.native_archive_folder_name)
            var detached = 0
            editor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) { detached++ }
            })
            assertTrue(editor.requestFocus())
            assertTrue(editor.isFocused)
            editor.setSelection(2)
            h.show(State.CreateArchiveFolder("Archive", errorMessage = "Try again"))
            assertEquals("Try again", editor.createAccessibilityNodeInfo().error.toString())
            assertTrue(editor.isFocused)
            assertEquals(2, editor.selectionStart)
            h.show(State.CreateArchiveFolder("Archive", syncingMessage = "Creating"))
            assertSame(editor, h.view.findViewById<NativeTextField>(R.id.native_archive_folder_name))
            assertEquals(2, editor.selectionStart)
            assertFalse(editor.isEnabled)
            h.show(State.CreateArchiveFolder("Archive", errorMessage = "Try again"))
            assertSame(editor, h.view.findViewById<NativeTextField>(R.id.native_archive_folder_name))
            assertEquals(2, editor.selectionStart)
            assertTrue(editor.isEnabled)
            assertEquals(0, detached)
        }
    }

    @Test fun `retired native actions and outgoing IME commits cannot dispatch or change draft`() {
        DialogHarness().use { h ->
            h.show(State.EmailCantBeArchived())
            val oldNext = h.action(1)
            h.show(State.CreateArchiveFolder("Archive"))
            oldNext.performClick()
            val editor = h.view.findViewById<NativeTextField>(R.id.native_archive_folder_name)
            val create = h.action(1)
            h.show(State.CreateArchiveFolder("Archive", syncingMessage = "Creating"))
            create.performClick()
            h.show(State.ChooseArchiveFolder(isLoadingFolders = true))
            editor.setText("Stale IME")
            create.performClick()
            assertEquals("Archive", h.view.draftFolderName)
            h.show(State.CreateArchiveFolder("Archive"))
            assertEquals("Archive", editor.text.toString())
            create.performClick()
            assertTrue(h.events.isEmpty())
            h.view.close()
            oldNext.performClick()
            assertTrue(h.events.isEmpty())
        }
    }

    @Test fun `loading crossfade reversal preserves both presented alpha values`() {
        PaneHarness(crossfade = true).use { h ->
            h.show("folders", 120)
            val folders = h.host.getChildAt(0)
            h.show("loading", 48)
            val loading = h.host.getChildAt(1)
            h.tick(0)
            h.tick(100_000_000)
            val oldAlpha = folders.alpha
            val newAlpha = loading.alpha
            assertTrue(oldAlpha > 0f && oldAlpha < 1f)
            assertTrue(newAlpha > 0f && newAlpha < 1f)
            h.show("folders", 120)
            assertEquals(oldAlpha, folders.alpha, 0f)
            assertEquals(newAlpha, loading.alpha, 0f)
            h.tick(2_000_000_000)
            assertEquals(1, h.host.childCount)
            assertSame(folders, h.host.getChildAt(0))
            assertEquals(1f, folders.alpha, 0f)
        }
    }

    @Test fun `body reversal keeps presented position and height before continuing`() {
        PaneHarness().use { h ->
            h.show("choose", 120)
            val choose = h.host.getChildAt(0)
            h.show("create", 220)
            h.tick(0)
            h.tick(40_000_000)
            assertTrue(choose.translationX < 0f)
            val x = choose.translationX
            val height = h.host.measuredHeight
            h.show("choose", 120)
            assertEquals(x, choose.translationX, 0f)
            assertEquals(height, h.host.measuredHeight)
            h.tick(2_000_000_000)
            assertEquals(1, h.host.childCount)
            assertEquals(0f, choose.translationX, 0f)
            assertEquals(120, h.host.measuredHeight)
        }
    }

    @Test fun `stop and detach retire old panes and reject queued frames`() {
        PaneHarness().use { h ->
            h.show("choose", 120)
            h.show("create", 220)
            h.tick(0)
            h.tick(40_000_000)
            val current = h.host.getChildAt(1)
            h.host.setStarted(false)
            h.layout()
            assertEquals(1, h.host.childCount)
            assertSame(current, h.host.getChildAt(0))
            assertEquals(0f, current.translationX, 0f)
            h.host.setStarted(true)
            h.show("choose", 120)
            h.tick(600_000_000)
            h.tick(640_000_000)
            assertEquals(2, h.host.childCount)
            val detachedCurrent = h.host.getChildAt(1)
            assertTrue(detachedCurrent.translationX > 0f)
            (h.host.parent as ViewGroup).removeView(h.host)
            h.tick(1_000_000_000)
            assertEquals(1, h.host.childCount)
            assertSame(detachedCurrent, h.host.getChildAt(0))
            assertEquals(0f, detachedCurrent.translationX, 0f)
            assertEquals(1f, detachedCurrent.alpha, 0f)
        }
    }

    @Test fun `zero duration scale commits target immediately`() {
        PaneHarness(scale = 0f).use { h ->
            h.show("choose", 120)
            h.show("create", 220)
            assertEquals(1, h.host.childCount)
            assertEquals(0f, h.host.getChildAt(0).translationX, 0f)
            assertEquals(220, h.host.measuredHeight)
            assertEquals(0, h.clock.pendingCount)
        }
    }

    @Test fun `half duration scale advances native spring exactly once`() {
        fun position(scale: Float, elapsed: Long): Float = PaneHarness(scale = scale).use { h ->
            h.show("choose", 120)
            h.show("create", 220)
            h.tick(0)
            h.tick(elapsed)
            h.host.getChildAt(1).translationX
        }
        val normal = position(1f, 40_000_000)
        val half = position(.5f, 20_000_000)
        assertTrue(normal > 0f && normal < 400f)
        assertEquals(normal, half, 0f)
    }

    @Test fun `outgoing folder rows reject fresh performClick while still attached`() {
        DialogHarness().use { h ->
            val folder = RemoteFolder(1L, "archive", "Archive", FolderType.INBOX)
            h.show(State.ChooseArchiveFolder(false, folders = listOf(folder)))
            val scroll = h.view.findViewWithTag<android.widget.ScrollView>("archiveFolders")
            val row = (scroll.getChildAt(0) as ViewGroup).getChildAt(0)
            h.show(State.ChooseArchiveFolder(true, folders = listOf(folder)))
            assertTrue(row.isAttachedToWindow)
            row.performClick()
            assertTrue(h.events.isEmpty())
            h.show(State.ChooseArchiveFolder(false, folders = emptyList()))
            row.performClick()
            assertTrue(h.events.isEmpty())
        }
    }

    @Test fun `same class bind before posted folder scroll restore preserves saved offset`() {
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        try {
            DialogHarness().use { h ->
                // Allow posted scroll restores to run without replaying button indication
                // frames at the same uptime. The harness advances pane motion explicitly.
                ShadowChoreographer.setPaused(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                val folders = (1L..20L).map { RemoteFolder(it, "folder$it", "Folder $it", FolderType.INBOX) }
                val ready = State.ChooseArchiveFolder(false, folders = folders)
                h.show(ready)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                val old = h.view.findViewWithTag<android.widget.ScrollView>("archiveFolders")
                old.scrollTo(0, 240)
                assertEquals(240, old.scrollY)
                h.show(ready.copy(isLoadingFolders = true))
                h.tick(0)
                h.tick(400_000_000)
                h.show(ready)
                val restored = h.view.findViewWithTag<android.widget.ScrollView>("archiveFolders")
                assertNotSame(old, restored)
                h.show(ready.copy(selectedFolder = folders.last()))
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                assertEquals(240, restored.scrollY)
            }
        } finally {
            ShadowChoreographer.setFrameDelay(previousDelay)
            ShadowChoreographer.setPaused(previousPause)
        }
    }

    @Test fun `live scale changes preserve elapsed progress and apply only future deltas`() {
        fun constantPosition(): Float = PaneHarness().use { h ->
            h.show("choose", 120); h.show("create", 220)
            h.tick(0); h.tick(60_000_000)
            h.host.getChildAt(1).translationX
        }
        val expected = constantPosition()
        listOf(.5f to 1f, 1f to .5f).forEach { (initial, changed) ->
            PaneHarness(scale = initial).use { h ->
                h.show("choose", 120); h.show("create", 220)
                val beforeTime = if (initial == .5f) 20_000_000L else 40_000_000L
                val afterTime = beforeTime + if (changed == .5f) 10_000_000L else 20_000_000L
                h.tick(0); h.tick(beforeTime)
                val before = h.host.getChildAt(1).translationX
                h.motionScale.value = changed
                h.tick(beforeTime)
                assertEquals(before, h.host.getChildAt(1).translationX, 0f)
                h.tick(afterTime)
                assertEquals(expected, h.host.getChildAt(1).translationX, 0f)
            }
        }
    }

    @Test fun `same class state change animates measured height without replacing or sliding pane`() {
        PaneHarness().use { h ->
            h.show("create", 120)
            val pane = h.host.getChildAt(0)
            val content = h.host.currentContent()!!
            content.minimumHeight = 220
            content.requestLayout()
            h.host.show("create", transitionState = "error") { error("same class must retain content") }
            h.layout()
            assertSame(pane, h.host.getChildAt(0))
            assertEquals(120, h.host.measuredHeight)
            assertEquals(0f, pane.translationX, 0f)
            h.tick(0)
            h.tick(40_000_000)
            assertTrue(h.host.measuredHeight > 120 && h.host.measuredHeight < 220)
            h.tick(2_000_000_000)
            assertEquals(220, h.host.measuredHeight)
            assertEquals(0f, pane.translationX, 0f)
            h.host.show("create", transitionState = "selection only") { error("retained pane") }
            h.layout()
            content.minimumHeight = 260
            content.requestLayout()
            h.layout()
            assertEquals(260, h.host.measuredHeight)
        }
    }

    private class FrameClock : MonotonicFrameClock {
        private val pending = mutableListOf<(Long) -> Unit>()
        val pendingCount get() = pending.size
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
            suspendCancellableCoroutine { continuation ->
                pending += { time -> if (continuation.isActive) continuation.resumeWith(runCatching { onFrame(time) }) }
            }
        fun send(time: Long) { val callbacks = pending.toList(); pending.clear(); callbacks.forEach { it(time) } }
    }

    private class TestScale(var value: Float) : MotionDurationScale {
        override val scaleFactor get() = value
    }

    private abstract class Harness(scale: Float) : AutoCloseable {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val clock = FrameClock()
        val motionScale = TestScale(scale)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock + motionScale)
        override fun close() { scope.cancel(); controller.pause().stop().destroy() }
        fun measure(view: View) {
            view.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
    }

    private class DialogHarness(onEvent: (Event) -> Unit = {}) : Harness(1f) {
        val events = mutableListOf<Event>()
        val view = NativeArchiveFolderDialogView(activity, scope, { event ->
            events += event
            onEvent(event)
        })
        init {
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(view)
                addView(view.actions)
            })
            view.setStarted(true)
        }
        fun action(index: Int): smallthingz.ui.components.NativeMaterialButtonView {
            fun buttons(parent: ViewGroup): List<smallthingz.ui.components.NativeMaterialButtonView> =
                (0 until parent.childCount).flatMap { childIndex ->
                    when (val child = parent.getChildAt(childIndex)) {
                        is smallthingz.ui.components.NativeMaterialButtonView -> listOf(child)
                        is ViewGroup -> buttons(child)
                        else -> emptyList()
                    }
                }
            return buttons(view.actions)[index]
        }
        fun show(state: State) { view.render(state); measure(view) }
        fun tick(time: Long) { clock.send(time); measure(view) }
        override fun close() { view.close(); super.close() }
    }

    private class PaneHarness(crossfade: Boolean = false, scale: Float = 1f) : Harness(scale) {
        val host = ArchivePaneMotion(activity, scope, crossfade)
        init { activity.setContentView(host); host.setStarted(true) }
        fun show(key: String, height: Int) {
            host.show(key) { View(activity).apply { minimumHeight = height } to {} }
            layout()
        }
        fun layout() = measure(host)
        fun tick(time: Long) { clock.send(time); layout() }
        override fun close() { host.close(); super.close() }
    }
}
