package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.ScrollView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract as Contract
import java.io.File
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.scroll.NativeVerticalViewport
import smallthingz.ui.text.view.ParagraphView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h480dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ArchiveSheetRenderHostTest {
    class Host : FragmentActivity() {
        override fun attachBaseContext(base: Context) {
            val config = Configuration(base.resources.configuration).apply { fontScale = requestedScale }
            super.attachBaseContext(base.createConfigurationContext(config))
        }
    }

    private companion object {
        var requestedScale = 1f
        val folders = listOf(
            RemoteFolder(1, "a", "Archive", FolderType.INBOX),
            RemoteFolder(2, "b", "Saved mail", FolderType.INBOX),
            RemoteFolder(3, "c", "Receipts", FolderType.INBOX),
        )
    }

    // Keep the real Fragment creation, lifecycle collection, action guards, layout, and event dispatch.
    // The state producer is controlled so no account, network or backend is necessary.
    private class Presenter : Contract.ViewModel(Contract.State.ChooseArchiveFolder(
        isLoadingFolders = false, lookupFailure = Contract.State.ChooseArchiveFolder.LookupFailure(null),
    )) {
        val events = mutableListOf<Contract.Event>()
        fun loadChoices() { updateState { Contract.State.ChooseArchiveFolder(false, folders = folders) } }
        fun failSave(message: String) {
            updateState { Contract.State.ChooseArchiveFolder(false, folders = folders, errorMessage = message) }
        }
        override fun event(event: Contract.Event) {
            events += event
            if (event is Contract.Event.OnFolderSelected) {
                updateState { (it as Contract.State.ChooseArchiveFolder).copy(selectedFolder = event.folder, errorMessage = null) }
            }
        }
    }

    @Test fun inspectAttachedArchiveSheetAtRegularAndDoubleFontScale() {
        val destination = File(checkNotNull(System.getenv("ARCHIVE_RENDER_OUTPUT")))
        check(destination.isDirectory || destination.mkdirs())
        val issues = mutableListOf<String>()
        val samples = mutableListOf<Pair<Float, Float>>()
        val snapshots = JSONArray()
        val savedPause = ShadowChoreographer.isPaused()
        val savedDelay = ShadowChoreographer.getFrameDelay()
        fun checkpoint() {
            File(destination, "geometry.json").writeText(
                JSONObject().put("frames", snapshots).put("issues", JSONArray(issues)).toString(2)
            )
        }
        try {
            for (font in listOf(1f, 2f)) {
                // Use normal Robolectric attachment and focus delivery before the render-only clock.
                ShadowChoreographer.setFrameDelay(savedDelay)
                ShadowChoreographer.setPaused(savedPause)
                requestedScale = font
                val presenter = Presenter()
                startKoin { modules(module { viewModel<Contract.ViewModel> { presenter } }) }
                val controller = Robolectric.buildActivity(Host::class.java)
                try {
                    controller.setup().visible()
                    val owner = controller.get()
                    await("activity decor and its ViewRoot attached") {
                        val activityDecor = owner.window.decorView
                        activityDecor.isAttachedToWindow &&
                            ReflectionHelpers.callInstanceMethod<Any?>(activityDecor, "getViewRootImpl") != null
                    }
                    controller.windowFocusChanged(true)
                    val fm = owner.supportFragmentManager
                    SetupArchiveFolderDialogFragment.show("1bcd2433-e095-40b2-badb-745567890123", fm)
                    fm.executePendingTransactions()
                    val fragment = fm.fragments.filterIsInstance<SetupArchiveFolderDialogFragment>().single()
                    val sheet = fragment.requireDialog() as NativeActionSheet
                    val decor = requireNotNull(sheet.window).decorView as ViewGroup
                    await("attached sheet") { decor.isAttachedToWindow }
                    val root = checkNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
                    val shadow: ShadowViewRootImpl = Shadow.extract(root)
                    shadow.callDispatchResized()
                    shadow.callWindowFocusChanged(true)
                    await("owned window focus") { sheet.hasCurrentWindowFocus }
                    // The Archive host tests apply this same policy after the Activity is attached.
                    ShadowChoreographer.setPaused(true)
                    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                    val viewport = decor.descendants.filterIsInstance<NativeVerticalViewport>().single()
                    fun settle() {
                        val width = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
                        val height = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
                        fun geometry(): List<Any> {
                            decor.measure(width, height)
                            decor.layout(0, 0, 320, 480)
                            return listOf(sheet.contentView.bounds(), viewport.bounds(), viewport.state.value,
                                decor.descendants.filter { it.isShown }.map { listOf(it.bounds(), it.alpha, it.scaleX, it.scaleY) }.toList())
                        }
                        // Size transitions begin during measurement. Interleave every frame with a
                        // real window measure/layout pass before checking that its bounds stabilize.
                        val clock = shadowOf(Looper.getMainLooper())
                        repeat(72) {
                            geometry()
                            clock.idleFor(Duration.ofMillis(16))
                        }
                        val first = geometry()
                        repeat(8) {
                            clock.idleFor(Duration.ofMillis(16))
                            geometry()
                        }
                        check(geometry() == first) { "Frame geometry or opacity still changing" }
                        check(sheet.hasCurrentWindowFocus && decor.hasWindowFocus() && sheet.contentView.isShown)
                    }
                    fun label(value: String) = decor.descendants.filterIsInstance<TextView>().single { it.isShown && it.text.toString() == value }
                    val titleText = owner.getString(R.string.setup_archive_folder_dialog_set_archive_folder)
                    val lookupError = owner.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)
                    val saveError = owner.getString(R.string.setup_archive_folder_unhandled_error, "Unable to save that folder")
                    val doneText = owner.getString(R.string.setup_archive_folder_dialog_done)
                    fun footer() = decor.descendants.filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == doneText }
                    fun capture(phase: String, focused: View? = null) {
                        settle()
                        val name = "archive-" + font.toInt() + "x-" + phase
                        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                        try {
                            decor.draw(Canvas(bitmap))
                            File(destination, name + ".png").outputStream().use {
                                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally { bitmap.recycle() }
                        val observations = JSONArray()
                        for (v in decor.descendants.filter { it.isShown && (it is TextView || it is ParagraphView) }) {
                            val text: String
                            val fits: Boolean
                            if (v is ParagraphView) {
                                text = v.getText()
                                val p = v.currentParagraph
                                fits = p != null && !p.didExceedMaxLines && p.height <= v.height - v.paddingBottom - v.paddingTop
                            } else {
                                v as TextView
                                text = v.text.toString()
                                val layout = v.layout
                                fits = layout != null && layout.lineCount > 0 &&
                                    layout.getLineEnd(layout.lineCount - 1) == text.length &&
                                    (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 } &&
                                    layout.height <= v.height - v.compoundPaddingTop - v.compoundPaddingBottom
                            }
                            if (text.isEmpty()) continue
                            val visible = v.visible()
                            observations.put(JSONObject().put("text", text).put("box", v.bounds().toShortString())
                                .put("visible", visible?.toShortString()).put("fitsOwnLabel", fits))
                            if (!fits) issues += "$name clips its own label: $text"
                        }
                        snapshots.put(JSONObject().put("frame", name).put("requestedScale", font.toDouble())
                            .put("window", decor.bounds().toShortString()).put("sheet", sheet.contentView.bounds().toShortString())
                            .put("viewport", viewport.bounds().toShortString()).put("scroll", viewport.state.value)
                            .put("maxScroll", viewport.state.maxValue).put("focused", focused?.hasFocus())
                            .put("focusVisible", focused?.let { it.visible() == it.bounds() })
                            .put("labels", observations))
                        checkpoint()
                    }
                    settle()
                    val title = decor.descendants.filterIsInstance<ParagraphView>().single { it.isShown && it.getText() == titleText }
                    val intrinsics = requireNotNull(title.currentParagraph).paragraphIntrinsics
                    val titlePx = with(intrinsics.density) { intrinsics.style.fontSize.toPx() }
                    val error = label(lookupError)
                    check(title.resources.configuration.fontScale == font && intrinsics.density.fontScale == font)
                    samples += titlePx to error.textSize
                    snapshots.put(JSONObject().put("scale", font.toDouble()).put("titlePx", titlePx.toDouble())
                        .put("lookupTextPaintPx", error.textSize.toDouble()).put("densityDpi", decor.resources.displayMetrics.densityDpi))
                    capture("lookup-error")
                    if (error.visible() != error.bounds()) issues += "${font}x lookup error isn't fully visible at the top"
                    check(!footer().isEnabled)
                    presenter.loadChoices()
                    settle()
                    check(decor.findViewWithTag<NativeChip>(folders.first()).isChecked && footer().isEnabled)
                    presenter.failSave(saveError)
                    capture("save-error")
                    val list = decor.findViewWithTag<ScrollView>("archiveFolders")
                    if (viewport.state.maxValue == 0 && !list.canScrollVertically(1) && !list.canScrollVertically(-1)) {
                        for (folder in folders) {
                            val choice = decor.findViewWithTag<NativeChip>(folder)
                            if (choice.visible() != choice.bounds()) issues += "${font}x unavailable folder with no scroll range: ${folder.name}"
                        }
                    }
                    if (label(saveError).visible() != label(saveError).bounds()) issues += "${font}x save error isn't fully visible at the top"
                    val row = decor.findViewWithTag<NativeChip>(folders[1])
                    check(row.isShown && row.isEnabled && footer().isEnabled)
                    row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height))
                    val rowFocus = row.requestFocusFromTouch()
                    settle()
                    if (!rowFocus || row.visible() != row.bounds()) issues += "${font}x selected alternative cannot receive visible focus"
                    check(row.performClick() && presenter.events.last() == Contract.Event.OnFolderSelected(folders[1]))
                    settle()
                    check(row.isChecked && decor.descendants.filterIsInstance<TextView>().none { it.isShown && it.text.toString() == saveError })
                    val done = footer()
                    val beforeScroll = viewport.state.value
                    val screenScroll = viewport.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
                    settle()
                    val afterScroll = viewport.state.value
                    done.requestRectangleOnScreen(Rect(0, 0, done.width, done.height))
                    val doneFocus = done.requestFocusFromTouch()
                    capture("retry-focus", done)
                    if (!doneFocus || done.visible() != done.bounds()) issues += "${font}x retry action cannot receive visible focus"
                    snapshots.put(JSONObject().put("scrollActionAccepted", screenScroll).put("beforeScroll", beforeScroll)
                        .put("afterScroll", afterScroll).put("rowFocused", rowFocus).put("retryFocused", doneFocus))
                    check(done.performClick() && presenter.events.last() == Contract.Event.OnDoneClicked)
                } finally {
                    try { controller.pause().stop().destroy() } finally { stopKoin() }
                }
            }
            check(samples[1].first > samples[0].first && samples[1].second > samples[0].second) { "Both measured paints must increase" }
            assertTrue(issues.joinToString("\n"), issues.isEmpty())
        } finally {
            requestedScale = 1f
            try { checkpoint() } finally {
                ShadowChoreographer.setFrameDelay(savedDelay)
                ShadowChoreographer.setPaused(savedPause)
            }
        }
    }

    private fun View.bounds(): Rect {
        val pos = IntArray(2).also(::getLocationOnScreen)
        return Rect(pos[0], pos[1], pos[0] + width, pos[1] + height)
    }
    private fun View.visible(): Rect? = Rect().takeIf { getGlobalVisibleRect(it) }
    private fun await(what: String, ready: () -> Boolean) {
        repeat(48) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        check(ready()) { what }
    }
}
