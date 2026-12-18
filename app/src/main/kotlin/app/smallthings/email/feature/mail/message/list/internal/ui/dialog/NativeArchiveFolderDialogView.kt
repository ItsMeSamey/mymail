package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.ButtonBarLayout
import androidx.core.view.OneShotPreDrawListener
import androidx.core.widget.doAfterTextChanged
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

/** Native view over the existing archive state machine; motion never dispatches business events. */
internal class NativeArchiveFolderDialogView(
    context: Context,
    private val clock: ArchiveFrameClock,
    private val dispatch: (Event) -> Unit,
    initialFolderName: String = "",
    private val updateTitle: (String) -> Unit = {},
) : LinearLayout(context), AutoCloseable {
    var draftFolderName: String = initialFolderName
        private set
    private var state: State? = null
    private var allowed = 0
    private var pendingOwner: State? = null
    private var pendingDismiss = false
    private var binding = false
    private var started = false
    private var closed = false
    private var actionGeneration = 0L
    private var actionType: Class<*>? = null
    private var saveFallbackFocus: View? = null
    private var focusRecovery: OneShotPreDrawListener? = null
    private var palette = context.nativeSemanticPalette()
    private val description = label(context.getString(R.string.setup_archive_folder_dialog_configure_archive_folder))
    private val body = ArchivePaneMotion(context, clock)
    val actions = FrameLayout(context)
    private data class Action(val view: MaterialActionButton, val label: String, val flag: Int)
    private val guardedButtons = mutableListOf<Action>()
    private val doNotShow = SettingsToggleRow(context,
        label(context.getString(R.string.setup_archive_folder_dialog_dont_show_again)),
        null, SettingsSwitchMark(context, darkTheme = context.nativeThemeIsDark()),
        onChanged = { checked ->
            if (admitted() && allowed and TOGGLE != 0) dispatch(Event.OnDoNotShowDialogAgainChanged(checked))
        })

    init {
        orientation = VERTICAL
        addView(description, fullWidth())
        addView(doNotShow, fullWidth().apply { topMargin = context.listDp(12) })
        addView(body, fullWidth())
    }

    // Equal snapshots can be conflated by StateFlow; attempts include their generation.
    fun represents(owner: State) = admitted() && state == owner

    // The sheet queries this on every input and accessibility event. Only cross
    // JNI here if the ViewModel has already committed a state we haven't painted.
    fun canDismiss(owner: State): Boolean {
        if (closed) return false
        if (state === owner) return allowed and DISMISS != 0
        if (pendingOwner !== owner) {
            pendingDismiss = owner.archiveActions(checkSelection = false) and DISMISS != 0
            pendingOwner = owner
        }
        return pendingDismiss
    }

    fun refreshAppearance() {
        palette = context.nativeSemanticPalette()
        description.setTextColor(palette.onSurface)
        state?.let(::render)
    }

    fun render(next: State) {
        if (closed) return
        val wasBinding = binding
        binding = true
        try { bindState(next) } finally { binding = wasBinding }
    }

    private fun bindState(next: State) {
        val previous = state as? State.ChooseArchiveFolder
        val choosing = next as? State.ChooseArchiveFolder
        val done = if (previous != null && choosing != null) guardedButtons.lastOrNull()?.view else null
        val keyboardSave = previous?.isSaving == false && choosing?.isSaving == true &&
            done?.isFocused == true && !isInTouchMode && hasWindowFocus()
        if (choosing == null || choosing.isSaving || choosing.errorMessage.isNullOrBlank()) {
            cancelFocusRecovery()
        }
        pendingOwner = null
        allowed = next.archiveActions()
        state = next
        if (next is State.Closed) { close(); return }
        updateTitle(context.getString(when (next) {
            is State.EmailCantBeArchived -> R.string.setup_archive_folder_dialog_email_can_not_be_archived
            is State.ChooseArchiveFolder -> R.string.setup_archive_folder_dialog_set_archive_folder
            is State.CreateArchiveFolder -> R.string.setup_archive_folder_dialog_create_new_folder
            is State.Closed -> error("Closed state")
        }))
        if (closed || state !== next) return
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
        bindActions()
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
        done: MaterialActionButton,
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
        doNotShow.bindToggle(next.isDoNotShowDialogAgainChecked, started, context.nativeThemeIsDark(), resources.displayMetrics.density)
    }

    private fun bindActions() {
        guardedButtons.forEach { action ->
            action.view.bind(action.label, started && allowed and action.flag != 0, context.nativeThemeIsDark())
        }
    }

    private fun rebuildActions(next: State) {
        actionGeneration++
        actionType = next.javaClass
        actions.removeAllViews()
        guardedButtons.forEach { it.view.close() }
        guardedButtons.clear()
        when (next) {
            is State.EmailCantBeArchived -> {
                action(R.string.setup_archive_folder_dialog_skip_for_now, DISMISS) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_set_archive_folder, NEXT) { Event.MoveNext }
            }
            is State.ChooseArchiveFolder -> {
                action(R.string.setup_archive_folder_dialog_create_new_folder, NEXT) { Event.MoveNext }
                action(R.string.setup_archive_folder_dialog_done, SAVE) { Event.OnDoneClicked }
            }
            is State.CreateArchiveFolder -> {
                action(R.string.setup_archive_folder_dialog_cancel, DISMISS) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_create_and_set_new_folder, CREATE) { Event.OnCreateFolderClicked(draftFolderName) }
            }
            is State.Closed -> Unit
        }
        if (guardedButtons.isNotEmpty()) {
            val buttons = ButtonBarLayout(context, null).apply {
                gravity = Gravity.END
                guardedButtons.forEach { addView(it.view, LayoutParams(-2, -2)) }
            }
            actions.addView(buttons, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun action(label: Int, flag: Int, event: () -> Event) {
        val generation = actionGeneration
        val role = if (guardedButtons.isEmpty()) MaterialActionButton.Role.NEUTRAL_TEXT else MaterialActionButton.Role.FILLED
        val button = MaterialActionButton(context, role) {
            if (generation == actionGeneration && admitted() && allowed and flag != 0) dispatch(event())
        }
        guardedButtons += Action(button, context.getString(label), flag)
    }

    private fun admitted() = !binding && !closed && started && isAttachedToWindow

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
        state?.let { bindActions(); bindToggle(it) }
    }

    private inner class ChoosePane : LinearLayout(context), AutoCloseable {
        private val loading = ArchivePaneMotion(context, clock, crossfade = true)
        private var folders: List<RemoteFolder>? = null
        private var lookupFailure: State.ChooseArchiveFolder.LookupFailure? = null
        private val selectionError = errorText("").apply { visibility = GONE }
        private var contentGeneration = 0L
        private val choices = mutableListOf<Pair<SettingsActionRow, RadioButton>>()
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
                scroll = null
                pendingScrollRestore = null
                val failure = next.lookupFailure
                if (failure != null) {
                    container.addView(errorText(context.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)), fullWidth())
                    failure.detail?.let { detail ->
                        container.addView(label(context.getString(
                            R.string.setup_archive_folder_dialog_error_retrieve_folders_detailed_message, detail,
                        )), fullWidth())
                    }
                } else {
                    val group = LinearLayout(context).apply { orientation = VERTICAL }
                    next.folders.forEachIndexed { index, folder ->
                        val mark = RadioButton(context).apply {
                            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                            isClickable = false
                            isFocusable = false
                        }
                        val choice = SettingsActionRow(context, AppCompatR.attr.isLightTheme).apply {
                            tag = folder
                            setEdges(index == 0, index == next.folders.lastIndex)
                            setAccessory(mark, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                            bind(folder.name, null, null) {
                                val current = state as? State.ChooseArchiveFolder
                                if (admitted() && body.owns(this@ChoosePane) && loading.owns(container) &&
                                    generation == contentGeneration && allowed and PICK != 0 &&
                                    current != null && folder in current.folders
                                ) dispatch(Event.OnFolderSelected(folder))
                            }
                            accessibilityDelegate = object : View.AccessibilityDelegate() {
                                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                                    super.onInitializeAccessibilityNodeInfo(host, info)
                                    info.className = RadioButton::class.java.name
                                    info.isCheckable = true
                                    info.isChecked = mark.isChecked
                                }
                            }
                        }
                        choices += choice to mark
                        group.addView(choice, fullWidth())
                    }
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
            val colors = palette
            val tint = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colors.primary, colors.onSurfaceVariant))
            choices.forEach { (choice, mark) ->
                choice.refreshMaterial()
                mark.buttonTintList = tint
                mark.isChecked = choice.tag == next.selectedFolder
                choice.isSelected = mark.isChecked
                choice.isEnabled = started && allowed and PICK != 0
            }
        }
        fun setStarted(value: Boolean) {
            loading.setStarted(value)
            choices.forEach { (choice, _) -> choice.isEnabled = value && allowed and PICK != 0 }
        }
        private fun closeChoices() {
            choices.forEach { (choice, _) -> choice.bind("", null, null) }
            choices.clear()
        }
        override fun close() { contentGeneration++; closeChoices(); loading.close() }
    }

    private inner class CreatePane(initial: State.CreateArchiveFolder) : LinearLayout(context), AutoCloseable {
        private val input = object : EditText(context) {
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
        private val expansion = ArchivePaneMotion(context, clock, slide = false)
        private var syncLabel: TextView? = null
        init {
            orientation = VERTICAL
            addView(input, fullWidth())
            addView(error, fullWidth())
            addView(expansion, fullWidth())
        }

        private fun bindSync(message: String?) {
            expansion.setStarted(started)
            expansion.show(message != null) {
                if (message == null) View(context) to {} else {
                    val status = label(message, MailParagraphRole.BODY_SMALL).apply {
                        setPaddingRelative(0, context.listDp(12), 0, 0)
                        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
                    }
                    syncLabel = status
                    status to { if (syncLabel === status) syncLabel = null }
                }
            }
            if (message != null) syncLabel?.text = message
        }
        fun bind(next: State.CreateArchiveFolder) {
            // An outgoing IME may mutate its local editor after admission was revoked.
            if (input.text.toString() != draftFolderName) {
                val start = input.selectionStart.coerceAtLeast(0)
                val end = input.selectionEnd.coerceAtLeast(start)
                input.setText(draftFolderName)
                input.setSelection(start.coerceAtMost(draftFolderName.length), end.coerceAtMost(draftFolderName.length))
            }
            input.setTextColor(palette.onSurface)
            input.setHintTextColor(palette.onSurfaceVariant)
            input.backgroundTintList = ColorStateList.valueOf(palette.primary)
            input.isEnabled = started && allowed and CREATE != 0
            error.text = next.errorMessage.orEmpty()
            error.visibility = if (next.errorMessage.isNullOrBlank()) GONE else VISIBLE
            bindSync(next.syncingMessage)
        }
        fun settle() = expansion.setStarted(false)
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
        pendingOwner = null
        body.close()
        guardedButtons.forEach { it.view.close() }
        doNotShow.close()
    }

    private fun label(message: String, role: MailParagraphRole = MailParagraphRole.BODY_MEDIUM) =
        MailParagraph(context, role, palette.onSurface).apply { text = message }

    private fun errorText(message: String): TextView =
        object : MailParagraph(context, MailParagraphRole.BODY_MEDIUM, context.nativeErrorColor()) {
            init {
                text = message
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            }
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                setTextColor(context.nativeErrorColor())
            }
        }
    private fun fullWidth() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
