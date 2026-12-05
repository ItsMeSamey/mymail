package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.android.R
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.passwordGlyph
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import app.smallthings.email.android.R as BaseR

/** The sheet owns its Window; the Fragment owns draft lifetime and the original positive-only result. */
class PasswordPromptDialogFragment : DialogFragment() {
    private lateinit var accountUuid: String
    private var inputOutgoingServerPassword = false
    private var inputIncomingServerPassword = false
    private var sheet: PortableDialogWindow? = null
    private var logicalSheetOwner: Any? = null
    private var disposeContent: (() -> Unit)? = null
    private var rebindContent: (() -> Unit)? = null
    private var incoming: EditText? = null
    private var outgoing: EditText? = null
    private var delivered = false
    private val draft get() = ViewModelProvider(this)[PasswordPromptDraft::class.java]

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        accountUuid = requireNotNull(args.getString(ARG_ACCOUNT_UUID))
        val accountName = requireNotNull(args.getString(ARG_ACCOUNT_NAME))
        inputIncomingServerPassword = args.getBoolean(ARG_INPUT_INCOMING_SERVER_PASSWORD)
        inputOutgoingServerPassword = args.getBoolean(ARG_INPUT_OUTGOING_SERVER_PASSWORD)
        check(inputIncomingServerPassword || inputOutgoingServerPassword)
        val state = draft
        if (!state.initialized) {
            state.initialized = true
            state.samePassword = savedInstanceState?.getBoolean(STATE_SAME_PASSWORD)
                ?: (inputIncomingServerPassword && inputOutgoingServerPassword)
            state.incomingVisible = savedInstanceState?.getBoolean(STATE_INCOMING_VISIBLE) ?: false
            state.outgoingVisible = savedInstanceState?.getBoolean(STATE_OUTGOING_VISIBLE) ?: false
        }
        val context = requireContext()
        val owner = Any()
        logicalSheetOwner = owner
        lateinit var window: PortableDialogWindow
        fun ownsInput() = logicalSheetOwner === owner && window.acceptsContentAction()
        val incomingEditor = EditText(context).apply { configureImportPasswordInput(R.id.settings_import_incoming_server_password) }
        val outgoingEditor = EditText(context).apply { configureImportPasswordInput(R.id.settings_import_outgoing_server_password) }
        incoming = incomingEditor
        outgoing = outgoingEditor
        fun field(title: Int, editor: EditText) = MailFormEditor(context, getString(title), editor,
            R.style.TextAppearance_Email_LabelLarge, R.style.TextAppearance_Email_BodyLarge)
        val incomingField = field(R.string.settings_import_incoming_server_password_hint, incomingEditor)
        val outgoingField = field(R.string.settings_import_outgoing_server_password_hint, outgoingEditor)
        incomingEditor.setText(state.incoming)
        outgoingEditor.setText(state.outgoing)
        incomingEditor.setSelection(state.incomingStart.coerceIn(0, state.incoming.length),
            state.incomingEnd.coerceIn(0, state.incoming.length))
        outgoingEditor.setSelection(state.outgoingStart.coerceIn(0, state.outgoing.length),
            state.outgoingEnd.coerceIn(0, state.outgoing.length))
        incomingField.setSupportingText(args.getString(ARG_INCOMING_SERVER_NAME)?.let {
            getString(R.string.settings_import_server_name_format, it)
        })
        outgoingField.setSupportingText(args.getString(ARG_OUTGOING_SERVER_NAME)?.let {
            getString(R.string.settings_import_server_name_format, it)
        })
        val incomingWatcher = incomingEditor.doAfterTextChanged { state.incoming = it.toString() }
        val outgoingWatcher = outgoingEditor.doAfterTextChanged { state.outgoing = it.toString() }
        val visibilityButtons = mutableListOf<() -> Unit>()
        fun visibilityAction(field: MailFormEditor, editor: EditText, isIncoming: Boolean) {
            val eye = RaisedIconAction(context, context.passwordGlyph(false), "", AppCompatR.attr.isLightTheme)
            fun bind() {
                val visible = if (isIncoming) state.incomingVisible else state.outgoingVisible
                val start = editor.selectionStart
                val end = editor.selectionEnd
                editor.transformationMethod = if (visible) HideReturnsTransformationMethod.getInstance()
                    else PasswordTransformationMethod.getInstance()
                editor.setSelection(start.coerceIn(0, editor.length()), end.coerceIn(0, editor.length()))
                eye.setImageDrawable(context.passwordGlyph(visible))
                eye.contentDescription = getString(if (visible) R.string.settings_import_hide_password else R.string.settings_import_show_password)
                eye.isSelected = visible
            }
            eye.bindAction(true) {
                if (ownsInput()) {
                    if (isIncoming) state.incomingVisible = !state.incomingVisible else state.outgoingVisible = !state.outgoingVisible
                    bind()
                }
            }
            field.setTrailingContent(eye)
            visibilityButtons += eye::cancelInput
            bind()
        }
        visibilityAction(incomingField, incomingEditor, true)
        visibilityAction(outgoingField, outgoingEditor, false)
        val joined = MailFormGroup(context).apply {
            if (inputIncomingServerPassword) addView(incomingField)
            if (inputOutgoingServerPassword) addView(outgoingField)
        }
        val sameTitle = MailParagraph(
            context, MailParagraphRole.BODY_LARGE, context.mailParagraphColors().onSurface,
        ).apply {
            setText(getString(R.string.settings_import_use_same_password_for_outgoing_server))
        }
        lateinit var same: SettingsToggleRow
        fun bindSamePassword() {
            same.bindToggle(state.samePassword, true, context.importDark, resources.displayMetrics.density)
            outgoingField.visibility = if (inputOutgoingServerPassword &&
                !(inputIncomingServerPassword && state.samePassword)) View.VISIBLE else View.GONE
        }
        same = SettingsToggleRow(context, sameTitle, null, SettingsSwitchMark(context, darkTheme = context.importDark),
            onChanged = { checked -> if (ownsInput()) { state.samePassword = checked; bindSamePassword() } }).apply {
            id = R.id.settings_import_use_same_password_checkbox
            visibility = if (inputIncomingServerPassword && inputOutgoingServerPassword) View.VISIBLE else View.GONE
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(same)
            addView(joined, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * resources.displayMetrics.density).toInt() })
        }
        val accept = MaterialActionButton(context, MaterialActionButton.Role.FILLED) {
            if (ownsInput() && !delivered) {
                delivered = true
                logicalSheetOwner = null
                deliverPasswordPromptResult()
                dismiss()
            }
        }
        val cancel = MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT) {
            if (ownsInput()) window.requestDismissal()
        }
        val actions = LinearLayout(context).apply {
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            addView(cancel)
            addView(accept)
        }
        val activity = requireActivity()
        window = PortableDialogWindow(context, activity.window, accountName, "", "", null,
            AppCompatR.attr.isLightTheme, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots(body, actions),
        ) {
            if (logicalSheetOwner === owner) {
                logicalSheetOwner = null
                dismiss()
            }
        }
        window.useEditorBackPriority()
        sheet = window
        fun bindContent() {
            val dark = context.importDark
            val palette = NativeReaderPalette.resolve(context, dark)
            val error = NativeSemanticPalette.resolve(context, dark).error
            joined.bindPalette(palette, dark)
            incomingField.bindPalette(palette, error)
            outgoingField.bindPalette(palette, error)
            sameTitle.animateTextColor(palette.onSurface)
            bindSamePassword()
            accept.bind(getString(BaseR.string.okay_action), true, dark)
            cancel.bind(getString(BaseR.string.cancel_action), true, dark)
        }
        disposeContent = {
            incomingEditor.removeTextChangedListener(incomingWatcher)
            outgoingEditor.removeTextChangedListener(outgoingWatcher)
            same.close()
            visibilityButtons.forEach { it() }
            accept.close()
            cancel.close()
            window.close()
        }
        rebindContent = { if (logicalSheetOwner === owner && window.dialog.isShowing) {
            window.rebindEnvironment()
            bindContent()
        } }
        bindContent()
        return window.dialog
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
        rebindContent?.invoke()
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        captureDraft()
        outState.putBoolean(STATE_SAME_PASSWORD, draft.samePassword)
        outState.putBoolean(STATE_INCOMING_VISIBLE, draft.incomingVisible)
        outState.putBoolean(STATE_OUTGOING_VISIBLE, draft.outgoingVisible)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        // Native sheet cancellation can resume its hide callback during framework teardown.
        logicalSheetOwner = null
        captureDraft()
        disposeContent?.invoke()
        disposeContent = null
        rebindContent = null
        incoming = null
        outgoing = null
        sheet = null
        super.onDestroyView()
    }

    private fun captureDraft() {
        val state = draft
        incoming?.let {
            state.incoming = it.text.toString()
            state.incomingStart = it.selectionStart.coerceAtLeast(0)
            state.incomingEnd = it.selectionEnd.coerceAtLeast(0)
        }
        outgoing?.let {
            state.outgoing = it.text.toString()
            state.outgoingStart = it.selectionStart.coerceAtLeast(0)
            state.outgoingEnd = it.selectionEnd.coerceAtLeast(0)
        }
    }

    private fun deliverPasswordPromptResult() {
        captureDraft()
        val incomingPassword = draft.incoming.takeIf { inputIncomingServerPassword }
        val outgoingPassword = when {
            !inputOutgoingServerPassword -> null
            inputIncomingServerPassword && draft.samePassword -> incomingPassword
            else -> draft.outgoing
        }
        val result = PasswordPromptResult(accountUuid, incomingPassword, outgoingPassword).asIntent()
        checkNotNull(targetFragment) { "Missing target fragment" }
            .onActivityResult(targetRequestCode, Activity.RESULT_OK, result)
    }

    companion object {
        private const val ARG_ACCOUNT_UUID = "accountUuid"
        private const val ARG_ACCOUNT_NAME = "accountName"
        private const val ARG_INPUT_INCOMING_SERVER_PASSWORD = "inputIncomingServerPassword"
        private const val ARG_INCOMING_SERVER_NAME = "incomingServerName"
        private const val ARG_INPUT_OUTGOING_SERVER_PASSWORD = "inputOutgoingServerPassword"
        private const val ARG_OUTGOING_SERVER_NAME = "outgoingServerName"
        private const val STATE_SAME_PASSWORD = "samePassword"
        private const val STATE_INCOMING_VISIBLE = "incomingVisible"
        private const val STATE_OUTGOING_VISIBLE = "outgoingVisible"

        @Suppress("LongParameterList")
        fun create(accountUuid: String, accountName: String, inputIncomingServerPassword: Boolean,
            incomingServerName: String?, inputOutgoingServerPassword: Boolean, outgoingServerName: String?,
            targetFragment: Fragment, requestCode: Int,
        ) = PasswordPromptDialogFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_ACCOUNT_UUID, accountUuid)
                putString(ARG_ACCOUNT_NAME, accountName)
                putBoolean(ARG_INPUT_INCOMING_SERVER_PASSWORD, inputIncomingServerPassword)
                putString(ARG_INCOMING_SERVER_NAME, incomingServerName)
                putBoolean(ARG_INPUT_OUTGOING_SERVER_PASSWORD, inputOutgoingServerPassword)
                putString(ARG_OUTGOING_SERVER_NAME, outgoingServerName)
            }
            setTargetFragment(targetFragment, requestCode)
        }
    }
}

internal fun EditText.configureImportPasswordInput(viewId: Int) {
    id = viewId
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    setSingleLine(true)
    setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
    // Dialog/Window hierarchy state otherwise serializes EditText's raw password.
    isSaveEnabled = false
}

/** Transient, Fragment-scoped drafts survive configuration changes and are never written to account storage. */
internal class PasswordPromptDraft : ViewModel() {
    var initialized = false
    var incoming = ""
    var outgoing = ""
    var incomingStart = 0
    var incomingEnd = 0
    var outgoingStart = 0
    var outgoingEnd = 0
    var samePassword = false
    var incomingVisible = false
    var outgoingVisible = false
}
