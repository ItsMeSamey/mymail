package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.widget.doAfterTextChanged
import androidx.preference.PreferenceDialogFragmentCompat
import app.smallthings.email.android.R as BaseR
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import org.smallthingz.ui.MailFormEditor

/** AccountSettingsDataStore remains the only persistence path for accepted names. */
class AccountNameDialogFragment : PreferenceDialogFragmentCompat() {
    private val accountName: AccountNamePreference get() = preference as AccountNamePreference
    private var editor: EditText? = null
    private var acceptedName: String? = null
    private var owner: PortableDialogWindow? = null
    private var disposeContent: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val preference = accountName
        val title = (preference.dialogTitle ?: preference.title).toString()
        val acceptLabel = preference.positiveButtonText?.toString() ?: getString(BaseR.string.okay_action)
        val cancelLabel = preference.negativeButtonText?.toString() ?: getString(BaseR.string.cancel_action)
        val activity = requireActivity()
        val draft = savedInstanceState?.getString(STATE_DRAFT) ?: preference.text.orEmpty()
        val input = EditText(activity).apply {
            id = android.R.id.edit
            preference.configureEditor(this)
            setText(draft)
            setSelection(
                (savedInstanceState?.getInt(STATE_SELECTION_START) ?: draft.length).coerceIn(0, length()),
                (savedInstanceState?.getInt(STATE_SELECTION_END) ?: draft.length).coerceIn(0, length()),
            )
        }
        editor = input
        acceptedName = null
        val field = MailFormEditor(activity, title, input, android.R.style.TextAppearance_Material_Caption,
            android.R.style.TextAppearance_Material_Body1)
        fun valid(): Boolean {
            val error = preference.validationError(input.text)
            field.setError(error)
            return input === editor && preference.isEnabled && error == null
        }
        fun bindAppearance() {
            field.bindPalette(activity.nativeReaderPalette(), activity.nativeErrorColor())
            owner?.setPrimaryEnabled(valid())
        }
        val window = PortableDialogWindow(activity, activity.window, title, "", cancelLabel, acceptLabel, AppCompatR.attr.isLightTheme,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots.withWindowActions(field, ::bindAppearance, ::valid),
        ) { decision ->
            val current = dialog
            if (current != null && current === owner?.dialog && decision == SheetDecision.PRIMARY && valid() && acceptedName == null) {
                acceptedName = input.text.toString()
                onClick(current, DialogInterface.BUTTON_POSITIVE)
            }
        }
        owner = window
        window.useEditorBackPriority()
        window.setOwnerResumed(isResumed)
        val dialog = window.dialog
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onClick(dialog, DialogInterface.BUTTON_NEGATIVE)
        val watcher = input.doAfterTextChanged { window.setPrimaryEnabled(valid()) }
        bindAppearance()
        var focusObserver: ViewTreeObserver? = null
        val showKeyboard = object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(focused: Boolean) {
                if (!focused || input !== editor) return
                focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
                focusObserver = null
                input.requestFocus()
                ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
            }
        }
        input.doOnAttach {
            focusObserver = input.viewTreeObserver.also { it.addOnWindowFocusChangeListener(showKeyboard) }
            if (input.hasWindowFocus()) showKeyboard.onWindowFocusChanged(true) else input.requestFocus()
        }
        disposeContent = {
            focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(showKeyboard)
            input.removeTextChangedListener(watcher)
            window.close()
            owner = null
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { input ->
            outState.putString(STATE_DRAFT, input.text.toString())
            outState.putInt(STATE_SELECTION_START, input.selectionStart)
            outState.putInt(STATE_SELECTION_END, input.selectionEnd)
        }
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        val name = acceptedName.takeIf { positiveResult }
        acceptedName = null
        if (name != null && accountName.callChangeListener(name)) accountName.text = name
    }

    override fun onDestroyView() {
        disposeContent?.invoke()
        disposeContent = null
        editor = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        owner?.setOwnerResumed(true)
    }

    override fun onPause() {
        owner?.setOwnerResumed(false)
        super.onPause()
    }

    private companion object {
        const val STATE_DRAFT = "accountNameDraft"
        const val STATE_SELECTION_START = "accountNameSelectionStart"
        const val STATE_SELECTION_END = "accountNameSelectionEnd"
    }
}
