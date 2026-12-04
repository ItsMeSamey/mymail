package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CoroutineScope
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listPalette
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listText
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import smallthingz.ui.components.NativeActionSheetAccessibility
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeChoiceColor
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeChoiceStyle
import smallthingz.ui.components.NativeMaterialButtonView
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlStyle
import kotlin.math.roundToInt

/** Native view over the existing archive state machine; motion never dispatches business events. */
internal class NativeArchiveFolderDialogView(
    context: Context,
    private val motionScope: CoroutineScope,
    private val dispatch: (Event) -> Unit,
    initialFolderName: String = "",
    private val semantics: NativeActionSheetAccessibility? = null,
    private val updateTitle: (String) -> Unit = {},
) : LinearLayout(context), AutoCloseable {
    var draftFolderName: String = initialFolderName
        private set
    private var state: State? = null
    private var started = false
    private var closed = false
    private var actionGeneration = 0L
    private var actionType: Class<*>? = null
    private var saveFallbackFocus: View? = null
    private var focusRecovery: OneShotPreDrawListener? = null
    private var ui = context.reverbUiEnvironment()
    private val description = context.listText(context.getString(R.string.setup_archive_folder_dialog_configure_archive_folder))
    private val body = ArchivePaneMotion(context, motionScope)
    val actions = app.smallthings.email.core.ui.theme.api.ReverbActionFooterFrame(context)
    private data class Action(val view: NativeMaterialButtonView, val label: String, val allowed: (State) -> Boolean, val recipe: NativeButtonRecipe)
    private val guardedButtons = mutableListOf<Action>()
    private val actionSemantics = mutableListOf<AutoCloseable>()
    private val doNotShow = SettingsToggleRow(context,
        context.listText(context.getString(R.string.setup_archive_folder_dialog_dont_show_again)),
        null, SettingsSwitchMark(context, darkTheme = ui.darkTheme),
        onChanged = { checked ->
            if (admitted() && state is State.EmailCantBeArchived) dispatch(Event.OnDoNotShowDialogAgainChanged(checked))
        })

    init {
        orientation = VERTICAL
        addView(description, fullWidth())
        addView(doNotShow, fullWidth().apply { topMargin = context.listDp(12) })
        addView(body, fullWidth())
    }

    fun refreshAppearance() {
        ui = context.reverbUiEnvironment()
        description.applyPalette(ui.colors.pageControls)
        guardedButtons.forEach(::bindActionOutline)
        state?.let(::render)
    }

    fun render(next: State) {
        if (closed) return
        val previous = state as? State.ChooseArchiveFolder
        val choosing = next as? State.ChooseArchiveFolder
        val done = if (previous != null && choosing != null) guardedButtons.lastOrNull()?.view else null
        val keyboardSave = previous?.isSaving == false && choosing?.isSaving == true &&
            done?.isFocused == true && !isInTouchMode && hasWindowFocus()
        if (choosing == null || choosing.isSaving || choosing.errorMessage.isNullOrBlank()) {
            cancelFocusRecovery()
        }
        state = next
        if (next is State.Closed) { close(); return }
        updateTitle(context.getString(when (next) {
            is State.EmailCantBeArchived -> R.string.setup_archive_folder_dialog_email_can_not_be_archived
            is State.ChooseArchiveFolder -> R.string.setup_archive_folder_dialog_set_archive_folder
            is State.CreateArchiveFolder -> R.string.setup_archive_folder_dialog_create_new_folder
            is State.Closed -> error("Closed state")
        }))
        description.visibility = if (next is State.EmailCantBeArchived) VISIBLE else GONE
        doNotShow.visibility = if (next is State.EmailCantBeArchived) VISIBLE else GONE
        bindToggle(next)
        val pane = body.show(next.javaClass, transitionState = next) {
            when (next) {
                is State.ChooseArchiveFolder -> ChoosePane().let { it to { it.close() } }
                is State.CreateArchiveFolder -> CreatePane(next).let { it to { it.close() } }
                else -> View(context) to {}
            }
        }
        when {
            pane is ChoosePane && next is State.ChooseArchiveFolder -> pane.bind(next)
            pane is CreatePane && next is State.CreateArchiveFolder -> pane.bind(next)
        }
        if (actionType != next.javaClass) rebuildActions(next)
        bindActions(next)
        if (keyboardSave) saveFallbackFocus = rootView.findFocus()
        if (previous?.isSaving == true && choosing?.isSaving == false) {
            val fallback = saveFallbackFocus
            saveFallbackFocus = null
            if (done != null && fallback != null && !choosing.errorMessage.isNullOrBlank()) {
                restoreDoneWhenLaidOut(choosing, fallback, done)
            }
        }
        if (choosing == null) saveFallbackFocus = null
    }

    private fun restoreDoneWhenLaidOut(
        owner: State.ChooseArchiveFolder,
        fallback: View,
        done: NativeMaterialButtonView,
    ) {
        focusRecovery = OneShotPreDrawListener.add(done) {
            focusRecovery = null
            if (state !== owner || !admitted() || !hasWindowFocus() || isInTouchMode ||
                !done.isEnabled || rootView.findFocus() !== fallback
            ) return@add

            // The expanding error moves the footer even after the first layout.
            if (body.isResizingContent) {
                restoreDoneWhenLaidOut(owner, fallback, done)
            } else if (done.requestFocus() && done.isFocused) {
                done.requestRectangleOnScreen(Rect(0, 0, done.width, done.height))
            }
        }
    }

    private fun cancelFocusRecovery() {
        focusRecovery?.removeListener()
        focusRecovery = null
    }

    private fun bindToggle(next: State) {
        doNotShow.bindToggle(next.isDoNotShowDialogAgainChecked, started, ui.darkTheme, ui.textDensity.density)
    }

    private fun bindActions(next: State) {
        guardedButtons.forEach { action ->
            action.view.bindTypography(ui.textDensity, ui.fontResolver)
            action.view.bind(action.label, started && action.allowed(next), ui.colors.buttonPalette)
        }
    }

    private fun rebuildActions(next: State) {
        actionGeneration++
        actionType = next.javaClass
        actions.removeAllViews()
        actionSemantics.forEach { it.close() }
        actionSemantics.clear()
        guardedButtons.forEach { it.view.close() }
        guardedButtons.clear()
        when (next) {
            is State.EmailCantBeArchived -> {
                action(R.string.setup_archive_folder_dialog_skip_for_now, { it is State.EmailCantBeArchived }) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_set_archive_folder, { it is State.EmailCantBeArchived }) { Event.MoveNext }
            }
            is State.ChooseArchiveFolder -> {
                action(R.string.setup_archive_folder_dialog_create_new_folder, { it is State.ChooseArchiveFolder && !it.isSaving }) { Event.MoveNext }
                action(R.string.setup_archive_folder_dialog_done, {
                    it is State.ChooseArchiveFolder && !it.isLoadingFolders && !it.isSaving && it.selectedFolder != null && it.selectedFolder in it.folders
                }) { Event.OnDoneClicked }
            }
            is State.CreateArchiveFolder -> {
                val allowed: (State) -> Boolean = { it is State.CreateArchiveFolder && it.syncingMessage.isNullOrBlank() }
                action(R.string.setup_archive_folder_dialog_cancel, allowed) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_create_and_set_new_folder, allowed) { Event.OnCreateFolderClicked(draftFolderName) }
            }
            is State.Closed -> Unit
        }
        if (guardedButtons.isNotEmpty()) actions.addView(
            ReverbSheetActionRow(context, guardedButtons.map { it.view }), FrameLayout.LayoutParams(-1, -2))
    }

    private fun action(label: Int, allowed: (State) -> Boolean, event: (State) -> Event) {
        val generation = actionGeneration
        val style = if (guardedButtons.isEmpty()) ui.appearance.buttons.neutralText else ui.appearance.buttons.filled
        val button = NativeMaterialButtonView(context, style, ui.textDensity, ui.fontResolver, onClick = {
            val current = state
            if (generation == actionGeneration && admitted() && current != null && allowed(current)) dispatch(event(current))
        })
        val action = Action(button, context.getString(label), allowed, style)
        guardedButtons += action
        button.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (minOf(r - l, b - t) != minOf(oldR - oldL, oldB - oldT)) bindActionOutline(action)
        }
        semantics?.let { owner ->
            actionSemantics += button.mergedRowAccessibility.bindSourceGeometry(owner.geometry,
                { view -> owner.sourceNode(view, if (view === button) button.minimumTouchTargetDp * ui.textDensity.density else 0f) }) {
                !closed && owner.sourceNode(button).present
            }
        }
    }

    private fun bindActionOutline(action: Action) {
        val button = action.view
        if (button.width <= 0 || button.height <= 0) return
        val ink = action.recipe.contentColor(ui.colors.buttonPalette, enabled = true)
        val colors = ui.colors.pageControls.copy(accent = ink, selection = Color.TRANSPARENT)
        val radiusDp = (minOf(button.width, button.height) / (2f * resources.displayMetrics.density)).roundToInt()
        // The content child's native ripple remains the only pointer indication.
        button.foreground = ControlStyle(context, colors).background(filled = false, outlined = false, radius = radiusDp).apply {
            setColor(ColorStateList.valueOf(Color.TRANSPARENT))
        }
    }

    private fun admitted() = !closed && started && isAttachedToWindow

    fun setStarted(value: Boolean) {
        if (!value) {
            saveFallbackFocus = null
            cancelFocusRecovery()
        }
        started = value
        body.setStarted(value)
        (body.currentContent() as? ChoosePane)?.setStarted(value)
        (body.currentContent() as? CreatePane)?.let { pane ->
            (state as? State.CreateArchiveFolder)?.let(pane::bind)
            if (!value) pane.settle()
        }
        state?.let { bindActions(it); bindToggle(it) }
    }

    private inner class ChoosePane : LinearLayout(context), AutoCloseable {
        private val loading = ArchivePaneMotion(context, motionScope, crossfade = true)
        private var folders: List<RemoteFolder>? = null
        private var lookupFailure: State.ChooseArchiveFolder.LookupFailure? = null
        private val selectionError = errorText("").apply { visibility = GONE }
        private var contentGeneration = 0L
        private var rows: LinearLayout? = null
        private var scroll: ScrollView? = null
        private var lastScroll = 0
        private var pendingScrollRestore: ScrollView? = null
        init {
            orientation = VERTICAL
            addView(loading, fullWidth())
            addView(selectionError, fullWidth())
            loading.setStarted(started)
        }

        fun bind(next: State.ChooseArchiveFolder) {
            scroll?.takeUnless { it === pendingScrollRestore }?.let { lastScroll = it.scrollY }
            val container = loading.show(next.isLoadingFolders) {
                val pane = LinearLayout(context).apply { orientation = VERTICAL }
                if (next.isLoadingFolders) pane.addView(NativeIndeterminateProgressView(context), LayoutParams(context.listDp(48), context.listDp(48)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; topMargin = context.listDp(24); bottomMargin = context.listDp(24)
                })
                pane to {}
            } as LinearLayout
            selectionError.text = next.errorMessage.orEmpty()
            selectionError.visibility = if (next.errorMessage.isNullOrBlank()) GONE else VISIBLE
            if (next.isLoadingFolders) return
            if (container.childCount == 0 || folders != next.folders || lookupFailure != next.lookupFailure) {
                contentGeneration++
                val generation = contentGeneration
                container.removeAllViews()
                folders = next.folders
                lookupFailure = next.lookupFailure
                closeChoices()
                rows = null
                scroll = null
                pendingScrollRestore = null
                val failure = next.lookupFailure
                if (failure != null) {
                    container.addView(errorText(context.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)), fullWidth())
                    failure.detail?.let { detail ->
                        container.addView(context.listText(context.getString(
                            R.string.setup_archive_folder_dialog_error_retrieve_folders_detailed_message, detail,
                        )), fullWidth())
                    }
                } else {
                    val group = LinearLayout(context).apply { orientation = VERTICAL }
                    next.folders.forEach { folder ->
                        val choice = NativeChip(context, ui.colors.settingsControls,
                            NativeChoiceStyle(minHeightDp = 48f, outlined = false,
                                focusedSelectedOutline = NativeChoiceColor(NativeTextRole.ON_ACCENT)),
                            NativeChoiceSemantics.RADIO).apply {
                            tag = folder
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            onActivationRequest = {
                                val current = state as? State.ChooseArchiveFolder
                                val allowed = admitted() && body.owns(this@ChoosePane) && loading.owns(container) &&
                                    generation == contentGeneration && current != null && !current.isLoadingFolders &&
                                    !current.isSaving && current.lookupFailure == null && folder in current.folders
                                if (allowed) dispatch(Event.OnFolderSelected(folder))
                                allowed
                            }
                        }
                        group.addView(choice, fullWidth())
                    }
                    rows = group
                    val restoreOffset = lastScroll
                    scroll = ScrollView(context).apply {
                        tag = "archiveFolders"; isFillViewport = false
                        addView(group, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                        pendingScrollRestore = this
                        post {
                            if (generation == contentGeneration && scroll === this) scrollTo(0, restoreOffset)
                            if (pendingScrollRestore === this) pendingScrollRestore = null
                        }
                    }.also { container.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, minOf(context.listDp(240), context.listDp(48) * next.folders.size))) }
                }
            }
            rows?.let { group -> for (index in 0 until group.childCount) {
                val choice = group.getChildAt(index) as NativeChip
                val folder = choice.tag as RemoteFolder
                choice.applyPalette(ui.colors.settingsControls)
                choice.bind(folder.name, folder == next.selectedFolder, started && !next.isSaving)
            } }
        }
        fun setStarted(value: Boolean) = loading.setStarted(value)
        private fun closeChoices() {
            rows?.let { group -> for (index in 0 until group.childCount) (group.getChildAt(index) as NativeChip).close() }
        }
        override fun close() { contentGeneration++; closeChoices(); loading.close() }
    }

    private inner class CreatePane(initial: State.CreateArchiveFolder) : LinearLayout(context), AutoCloseable {
        private var syncing: String? = initial.syncingMessage
        private val input = object : NativeTextField(context, ui.colors.pageControls) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                val message = (state as? State.CreateArchiveFolder)?.errorMessage
                if (!message.isNullOrBlank()) {
                    info.isContentInvalid = true
                    info.error = message
                }
            }
        }.apply {
            id = R.id.native_archive_folder_name
            hint = context.getString(R.string.setup_archive_folder_dialog_create_new_folder)
            setSingleLine(true)
            if (draftFolderName.isEmpty()) draftFolderName = initial.folderName
            setText(draftFolderName); setSelection(text.length)
            doAfterTextChanged { if (admitted() && body.owns(this@CreatePane)) draftFolderName = it?.toString().orEmpty() }
        }
        private val error = errorText("")
        private val syncHost = FrameLayout(context)
        private var syncLabel: NativeText? = null
        private var expansion = newExpansion(initial.syncingMessage != null)
        init {
            orientation = VERTICAL
            addView(input, fullWidth()); addView(error, fullWidth()); addView(syncHost, fullWidth())
            syncHost.addView(expansion, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        private fun newExpansion(visible: Boolean) = NativeExpansionView(context, visible, motionScope) {
            val label = context.listText(syncing.orEmpty(), 12f, 16f).apply {
                ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
            }
            syncLabel = label
            val group = LinearLayout(context).apply { orientation = VERTICAL; addView(space(12)); addView(label, fullWidth()) }
            object : NativeExpansionContent {
                override val view: View = group
                override fun close() { if (syncLabel === label) syncLabel = null }
            }
        }
        fun bind(next: State.CreateArchiveFolder) {
            // An outgoing IME may mutate its local editor after admission was revoked.
            if (input.text.toString() != draftFolderName) {
                val start = input.selectionStart.coerceAtLeast(0)
                val end = input.selectionEnd.coerceAtLeast(start)
                input.setText(draftFolderName)
                input.setSelection(start.coerceAtMost(draftFolderName.length), end.coerceAtMost(draftFolderName.length))
            }
            input.applyPalette(ui.colors.pageControls)
            input.isEnabled = started && next.syncingMessage.isNullOrBlank()
            error.text = next.errorMessage.orEmpty()
            error.visibility = if (next.errorMessage.isNullOrBlank()) GONE else VISIBLE
            syncing = next.syncingMessage
            // Retain the last nonnull text while its native visibility transition exits.
            next.syncingMessage?.let { syncLabel?.text = it }
            expansion.visible(next.syncingMessage != null)
        }
        fun settle() {
            expansion.close()
            syncHost.removeAllViews()
            expansion = newExpansion(syncing != null)
            syncHost.addView(expansion, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        override fun close() { input.cancelPendingInputEvents(); expansion.close() }
    }

    override fun onDetachedFromWindow() {
        body.settle()
        (body.currentContent() as? ChoosePane)?.setStarted(false)
        (body.currentContent() as? CreatePane)?.settle()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (body.currentContent() as? ChoosePane)?.setStarted(started)
    }

    override fun close() {
        if (closed) return
        saveFallbackFocus = null
        cancelFocusRecovery()
        closed = true; started = false; actionGeneration++
        body.close()
        actionSemantics.forEach { it.close() }
        actionSemantics.clear()
        guardedButtons.forEach { it.view.close() }
        doNotShow.close()
    }

    private fun errorText(message: String): NativeText =
        object : NativeText(context, context.listPalette(), NativeTextStyle(14f, 20f)) {
            init {
                text = message
                bindErrorInk()
                ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
            }

            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                bindErrorInk()
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                bindErrorInk()
            }

            private fun bindErrorInk() {
                setTextColor(context.nativeErrorColor())
            }
        }
    private fun fullWidth() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun space(height: Int) = View(context).apply { layoutParams = LayoutParams(1, context.listDp(height)) }
}
