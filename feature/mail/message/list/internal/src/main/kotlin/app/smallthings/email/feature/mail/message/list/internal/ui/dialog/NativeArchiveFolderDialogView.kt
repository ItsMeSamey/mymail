package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listButton
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listPalette
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listText
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeTextStyle

/** Native view over the existing archive-folder state machine; folder creation stays in the view model. */
internal class NativeArchiveFolderDialogView(
    context: Context,
    private val dispatch: (Event) -> Unit,
    initialFolderName: String = "",
) : LinearLayout(context) {
    var draftFolderName: String = initialFolderName
        private set
    private var folderInput: NativeTextField? = null
    private var stateType: Class<*>? = null

    init {
        orientation = VERTICAL
        setPadding(context.listDp(24), context.listDp(24), context.listDp(24), context.listDp(16))
        minimumWidth = context.listDp(232)
    }

    fun render(state: State) {
        val retainedInput = folderInput
        (retainedInput?.parent as? ViewGroup)?.removeView(retainedInput)
        val oldScroll = findViewWithTag<ScrollView>("archiveFolders")?.scrollY ?: 0
        removeAllViews()
        if (state is State.Closed) return

        val title = when (state) {
            is State.EmailCantBeArchived -> R.string.setup_archive_folder_dialog_email_can_not_be_archived
            is State.ChooseArchiveFolder -> R.string.setup_archive_folder_dialog_set_archive_folder
            is State.CreateArchiveFolder -> R.string.setup_archive_folder_dialog_create_new_folder
            is State.Closed -> return
        }
        addView(context.listText(context.getString(title), 24f, 32f), fullWidth())
        addView(space(16))

        when (state) {
            is State.EmailCantBeArchived -> {
                addView(context.listText(context.getString(R.string.setup_archive_folder_dialog_configure_archive_folder)), fullWidth())
                addView(space(24))
                addView(buttonRow(
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_skip_for_now)) { dispatch(Event.OnDismissClicked) },
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_set_archive_folder)) { dispatch(Event.MoveNext) },
                ), fullWidth())
                addView(CheckBox(context).apply {
                    text = context.getString(R.string.setup_archive_folder_dialog_dont_show_again)
                    textSize = 11f
                    setTextColor(context.listPalette().content)
                    minHeight = context.listDp(48)
                    isChecked = state.isDoNotShowDialogAgainChecked
                    setOnCheckedChangeListener { _, checked -> dispatch(Event.OnDoNotShowDialogAgainChanged(checked)) }
                }, fullWidth())
            }

            is State.ChooseArchiveFolder -> {
                when {
                    state.isLoadingFolders -> addView(
                        ProgressBar(context), LayoutParams(context.listDp(48), context.listDp(48)).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                            topMargin = context.listDp(24)
                            bottomMargin = context.listDp(24)
                        },
                    )
                    !state.errorMessage.isNullOrBlank() -> {
                        addView(errorText(context.getString(R.string.setup_archive_folder_dialog_error_retrieve_folders)), fullWidth())
                        addView(context.listText(context.getString(
                            R.string.setup_archive_folder_dialog_error_retrieve_folders_detailed_message,
                            state.errorMessage,
                        )), fullWidth())
                    }
                    else -> {
                        val group = RadioGroup(context).apply {
                            orientation = VERTICAL
                            state.folders.forEach { folder ->
                                addView(RadioButton(context).apply {
                                    id = View.generateViewId()
                                    text = folder.name
                                    textSize = 14f
                                    setTextColor(context.listPalette().content)
                                    minHeight = context.listDp(48)
                                    isChecked = folder == state.selectedFolder
                                    setOnClickListener { dispatch(Event.OnFolderSelected(folder)) }
                                }, fullWidth())
                            }
                        }
                        addView(ScrollView(context).apply {
                            tag = "archiveFolders"
                            isFillViewport = false
                            addView(group, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                            post { scrollTo(0, oldScroll) }
                        }, LayoutParams(LayoutParams.MATCH_PARENT, minOf(context.listDp(240), context.listDp(48) * state.folders.size)))
                    }
                }
                addView(space(16))
                addView(buttonRow(
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_create_new_folder)) { dispatch(Event.MoveNext) },
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_done)) { dispatch(Event.OnDoneClicked) }.apply {
                        isEnabled = !state.isLoadingFolders && state.selectedFolder != null
                    },
                ), fullWidth())
            }

            is State.CreateArchiveFolder -> {
                if (folderInput == null) {
                    if (draftFolderName.isEmpty()) draftFolderName = state.folderName
                    folderInput = NativeTextField(
                        context,
                        context.listPalette(),
                        NativeTextFieldStyle(
                            radiusDp = 4f,
                            minHeightDp = 56f,
                            textStyle = NativeTextStyle(16f, 24f),
                        ),
                    ).apply {
                        id = R.id.native_archive_folder_name
                        hint = context.getString(R.string.setup_archive_folder_dialog_create_new_folder)
                        setSingleLine(true)
                        setText(draftFolderName)
                        setSelection(text.length)
                        doAfterTextChanged { draftFolderName = it?.toString().orEmpty() }
                    }
                }
                val input = checkNotNull(folderInput)
                val isSynchronizing = !state.syncingMessage.isNullOrBlank()
                input.isEnabled = !isSynchronizing
                input.error = state.errorMessage
                addView(input, fullWidth())
                state.errorMessage?.takeIf { it.isNotBlank() }?.let { addView(errorText(it), fullWidth()) }
                state.syncingMessage?.let {
                    addView(space(12))
                    addView(context.listText(it, 12f, 16f).apply {
                        ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
                    }, fullWidth())
                }
                addView(space(24))
                addView(buttonRow(
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_cancel)) {
                        dispatch(Event.OnDismissClicked)
                    }.apply { isEnabled = !isSynchronizing },
                    context.listButton(context.getString(R.string.setup_archive_folder_dialog_create_and_set_new_folder)) {
                        dispatch(Event.OnCreateFolderClicked(draftFolderName))
                    }.apply { isEnabled = !isSynchronizing },
                ), fullWidth())
            }
            is State.Closed -> Unit
        }
        if (stateType != null && stateType != state.javaClass && width > 0) {
            alpha = 0f
            animate().alpha(1f).setDuration(150).start()
        }
        stateType = state.javaClass
    }

    private fun errorText(message: String): NativeText = context.listText(message).apply {
        setTextColor(0xffba1a1a.toInt())
        ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
    }

    private fun buttonRow(vararg buttons: View): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        buttons.forEach { button -> addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }
    }

    private fun fullWidth() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    private fun space(height: Int) = View(context).apply { layoutParams = LayoutParams(1, context.listDp(height)) }
}
