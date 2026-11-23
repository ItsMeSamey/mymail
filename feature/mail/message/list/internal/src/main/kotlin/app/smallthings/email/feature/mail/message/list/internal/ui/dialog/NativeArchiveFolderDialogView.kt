package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CoroutineScope
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listButton
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listPalette
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listText
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeTextStyle

/** Native view over the existing archive state machine; motion never dispatches business events. */
internal class NativeArchiveFolderDialogView(
    context: Context,
    private val motionScope: CoroutineScope,
    private val dispatch: (Event) -> Unit,
    initialFolderName: String = "",
) : LinearLayout(context), AutoCloseable {
    var draftFolderName: String = initialFolderName
        private set
    private var state: State? = null
    private var started = false
    private var closed = false
    private var actionGeneration = 0L
    private var actionType: Class<*>? = null
    private var binding = false
    private val title = context.listText("", 24f, 32f)
    private val description = context.listText(context.getString(R.string.setup_archive_folder_dialog_configure_archive_folder))
    private val body = ArchivePaneMotion(context, motionScope)
    private val actions = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private val actionGap = space(16)
    private val guardedButtons = mutableListOf<Pair<View, (State) -> Boolean>>()
    private val doNotShow = CheckBox(context).apply {
        text = context.getString(R.string.setup_archive_folder_dialog_dont_show_again)
        textSize = 11f
        setTextColor(context.listPalette().content)
        minHeight = context.listDp(48)
        setOnCheckedChangeListener { _, checked ->
            if (!binding && admitted() && state is State.EmailCantBeArchived) dispatch(Event.OnDoNotShowDialogAgainChanged(checked))
        }
    }

    init {
        orientation = VERTICAL
        setPadding(context.listDp(24), context.listDp(24), context.listDp(24), context.listDp(16))
        minimumWidth = context.listDp(232)
        addView(title, fullWidth())
        addView(space(16))
        addView(description, fullWidth())
        addView(body, fullWidth())
        addView(actionGap)
        addView(actions, fullWidth())
        addView(doNotShow, fullWidth())
    }

    fun render(next: State) {
        if (closed) return
        state = next
        if (next is State.Closed) { close(); return }
        title.text = context.getString(when (next) {
            is State.EmailCantBeArchived -> R.string.setup_archive_folder_dialog_email_can_not_be_archived
            is State.ChooseArchiveFolder -> R.string.setup_archive_folder_dialog_set_archive_folder
            is State.CreateArchiveFolder -> R.string.setup_archive_folder_dialog_create_new_folder
            is State.Closed -> error("Closed state")
        })
        description.visibility = if (next is State.EmailCantBeArchived) VISIBLE else GONE
        doNotShow.visibility = if (next is State.EmailCantBeArchived) VISIBLE else GONE
        binding = true
        try { doNotShow.isChecked = next.isDoNotShowDialogAgainChecked } finally { binding = false }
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
        guardedButtons.forEach { (button, allowed) -> button.isEnabled = started && allowed(next) }
        actionGap.layoutParams = LayoutParams(1, context.listDp(if (next is State.ChooseArchiveFolder) 16 else 24))
    }

    private fun rebuildActions(next: State) {
        actionGeneration++
        actionType = next.javaClass
        actions.removeAllViews()
        guardedButtons.clear()
        when (next) {
            is State.EmailCantBeArchived -> {
                action(R.string.setup_archive_folder_dialog_skip_for_now, { it is State.EmailCantBeArchived }) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_set_archive_folder, { it is State.EmailCantBeArchived }) { Event.MoveNext }
            }
            is State.ChooseArchiveFolder -> {
                action(R.string.setup_archive_folder_dialog_create_new_folder, { it is State.ChooseArchiveFolder }) { Event.MoveNext }
                action(R.string.setup_archive_folder_dialog_done, {
                    it is State.ChooseArchiveFolder && !it.isLoadingFolders && it.selectedFolder != null && it.selectedFolder in it.folders
                }) { Event.OnDoneClicked }
            }
            is State.CreateArchiveFolder -> {
                val allowed: (State) -> Boolean = { it is State.CreateArchiveFolder && it.syncingMessage.isNullOrBlank() }
                action(R.string.setup_archive_folder_dialog_cancel, allowed) { Event.OnDismissClicked }
                action(R.string.setup_archive_folder_dialog_create_and_set_new_folder, allowed) { Event.OnCreateFolderClicked(draftFolderName) }
            }
            is State.Closed -> Unit
        }
    }

    private fun action(label: Int, allowed: (State) -> Boolean, event: (State) -> Event) {
        val generation = actionGeneration
        val button = context.listButton(context.getString(label)) {
            val current = state
            if (generation == actionGeneration && admitted() && current != null && allowed(current)) dispatch(event(current))
        }
        guardedButtons += button to allowed
        actions.addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun admitted() = !closed && started && isAttachedToWindow

    fun setStarted(value: Boolean) {
        started = value
        body.setStarted(value)
        (body.currentContent() as? ChoosePane)?.setStarted(value)
        (body.currentContent() as? CreatePane)?.let { pane ->
            (state as? State.CreateArchiveFolder)?.let(pane::bind)
            if (!value) pane.settle()
        }
        state?.let { current -> guardedButtons.forEach { (button, allowed) -> button.isEnabled = value && allowed(current) } }
        doNotShow.isEnabled = value
    }

    private inner class ChoosePane : LinearLayout(context), AutoCloseable {
        private val loading = ArchivePaneMotion(context, motionScope, crossfade = true)
        private var folders: List<RemoteFolder>? = null
        private var error: String? = null
        private var contentGeneration = 0L
        private var rows: RadioGroup? = null
        private var scroll: ScrollView? = null
        private var lastScroll = 0
        private var pendingScrollRestore: ScrollView? = null
        init { orientation = VERTICAL; addView(loading, fullWidth()); loading.setStarted(started) }

        fun bind(next: State.ChooseArchiveFolder) {
            scroll?.takeUnless { it === pendingScrollRestore }?.let { lastScroll = it.scrollY }
            val container = loading.show(next.isLoadingFolders) {
                val pane = LinearLayout(context).apply { orientation = VERTICAL }
                if (next.isLoadingFolders) pane.addView(ProgressBar(context), LayoutParams(context.listDp(48), context.listDp(48)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; topMargin = context.listDp(24); bottomMargin = context.listDp(24)
                })
                pane to {}
            } as LinearLayout
            if (next.isLoadingFolders) return
            val message = next.errorMessage?.takeIf(String::isNotBlank)
            if (container.childCount == 0 || folders != next.folders || error != message) {
                contentGeneration++
                val generation = contentGeneration
                container.removeAllViews()
                folders = next.folders
                error = message
                rows = null
                scroll = null
                pendingScrollRestore = null
                if (message != null) {
                    container.addView(errorText(context.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)), fullWidth())
                    container.addView(context.listText(context.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders_detailed_message, message)), fullWidth())
                } else {
                    val group = RadioGroup(context).apply { orientation = VERTICAL }
                    next.folders.forEach { folder ->
                        group.addView(RadioButton(context).apply {
                            tag = folder; id = View.generateViewId(); text = folder.name; textSize = 14f
                            setTextColor(context.listPalette().content); minHeight = context.listDp(48)
                            setOnClickListener {
                                val current = state as? State.ChooseArchiveFolder
                                if (admitted() && body.owns(this@ChoosePane) && loading.owns(container) &&
                                    generation == contentGeneration && current != null && !current.isLoadingFolders &&
                                    current.errorMessage.isNullOrBlank() && folder in current.folders
                                ) dispatch(Event.OnFolderSelected(folder))
                            }
                        }, fullWidth())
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
                (group.getChildAt(index) as RadioButton).isChecked = group.getChildAt(index).tag == next.selectedFolder
            } }
        }
        fun setStarted(value: Boolean) = loading.setStarted(value)
        override fun close() { contentGeneration++; loading.close() }
    }

    private inner class CreatePane(initial: State.CreateArchiveFolder) : LinearLayout(context), AutoCloseable {
        private var syncing: String? = initial.syncingMessage
        private val input = NativeTextField(context, context.listPalette(), NativeTextFieldStyle(
            radiusDp = 4f, minHeightDp = 56f, textStyle = NativeTextStyle(16f, 24f),
        )).apply {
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
            input.isEnabled = started && next.syncingMessage.isNullOrBlank()
            input.error = next.errorMessage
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
        closed = true; started = false; actionGeneration++
        body.close()
        guardedButtons.forEach { it.first.isEnabled = false }
        doNotShow.isEnabled = false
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
                setTextColor(context.reverbUiEnvironment().colors.error)
            }
        }
    private fun fullWidth() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun space(height: Int) = View(context).apply { layoutParams = LayoutParams(1, context.listDp(height)) }
}
