package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.core.ui.theme.api.hasReverbActionFooter

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.widget.doAfterTextChanged
import androidx.preference.PreferenceDialogFragmentCompat
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R as BaseR
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode

/** AccountSettingsDataStore remains the only persistence path for accepted names. */
class AccountNameDialogFragment : PreferenceDialogFragmentCompat() {
    private val accountName: AccountNamePreference get() = preference as AccountNamePreference
    private var editor: EditText? = null
    private var acceptedName: String? = null
    private var disposeContent: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val preference = accountName
        val title = (preference.dialogTitle ?: preference.title).toString()
        val acceptLabel = preference.positiveButtonText?.toString() ?: getString(BaseR.string.okay_action)
        val cancelLabel = preference.negativeButtonText?.toString() ?: getString(BaseR.string.cancel_action)
        val anchor = requireActivity().window.decorView
        var ui = anchor.context.reverbUiEnvironment()
        var ownedDialog: NativeActionSheet? = null
        fun closeOwnedDialog() {
            val current = ownedDialog ?: return
            if (current === this.dialog && current.isShowing) current.dismiss()
        }
        val dialog = reverbActionSheet(
            anchor, ui.appearance.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
            title, onDismiss = ::closeOwnedDialog,
        ).also { ownedDialog = it }
        val context = dialog.context
        val recipe = ui.appearance.joinedFields
        val field = recipe.createField(context, ui.colors, title)
        val group = recipe.createGroup(context, ui.colors, field)
        val draft = savedInstanceState?.getString(STATE_DRAFT) ?: preference.text.orEmpty()
        val input = field.editor.apply {
            id = android.R.id.edit
            setText(draft)
            preference.configureEditor(this)
            setSelection(
                (savedInstanceState?.getInt(STATE_SELECTION_START) ?: draft.length).coerceIn(0, length()),
                (savedInstanceState?.getInt(STATE_SELECTION_END) ?: draft.length).coerceIn(0, length()),
            )
        }
        editor = input
        acceptedName = null
        onClick(dialog, DialogInterface.BUTTON_NEGATIVE)

        val cancel = NativeMaterialButtonView(context, ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
            onClick = dialog::requestAnimatedDismiss)
        val accept = NativeMaterialButtonView(context, ui.appearance.buttons.filled, ui.textDensity, ui.fontResolver,
            onClick = {
                val name = input.text.toString()
                if (dialog === this.dialog && dialog.isShowing && dialog.hasCurrentWindowFocus &&
                    input === editor && acceptedName == null && preference.isEnabled &&
                    preference.validationError(name) == null
                ) {
                    acceptedName = name
                    onClick(dialog, DialogInterface.BUTTON_POSITIVE)
                    closeOwnedDialog()
                }
            })
        fun bindValidation() {
            val error = preference.validationError(input.text)
            field.setError(error)
            accept.bind(acceptLabel, preference.isEnabled && error == null, ui.colors.buttonPalette)
        }
        fun bindAppearance() {
            ui = anchor.context.reverbUiEnvironment()
            dialog.updateStyle(ui.appearance.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
            group.bindPalette(ui.colors)
            cancel.bindTypography(ui.textDensity, ui.fontResolver)
            accept.bindTypography(ui.textDensity, ui.fontResolver)
            cancel.bind(cancelLabel, true, ui.colors.buttonPalette)
            bindValidation()
        }
        val watcher = input.doAfterTextChanged { bindValidation() }
        val body = NameSheetFrame(context, ::bindAppearance).apply {
            addView(group.view, FrameLayout.LayoutParams(-1, -2))
        }
        val actions = NameSheetFrame(context).apply {
            addView(ReverbSheetActionRow(context, listOf(cancel, accept)), FrameLayout.LayoutParams(-1, -2))
        }
        val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
        val actionInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
        val content = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            content.hit(actions, listOf(actionInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        val semantics = content.accessibility
        val actionAccessibility = listOf(cancel, accept).map { button ->
            button.mergedRowAccessibility.bindSourceGeometry(semantics.geometry, { view ->
                semantics.sourceNode(view, if (view === button) {
                    button.minimumTouchTargetDp * ui.textDensity.density
                } else {
                    0f
                })
            }) { input === editor && semantics.sourceNode(button).present }
        }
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
            actionAccessibility.forEach(AutoCloseable::close)
            cancel.close()
            accept.close()
            bodyInput.close()
            actionInput.close()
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

    private class NameSheetFrame(context: Context, private val onAppearanceChanged: () -> Unit = {}) :
        FrameLayout(context), smallthingz.ui.components.NativeActionFooter, NativeAndroidInteropHost {
    override val isActionFooter: Boolean get() = hasReverbActionFooter()
        override val nativeInteropRequests = NativeAndroidInteropRequests()

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            onAppearanceChanged()
        }

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            nativeInteropRequests.request(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
    }

    private companion object {
        const val STATE_DRAFT = "accountNameDraft"
        const val STATE_SELECTION_START = "accountNameSelectionStart"
        const val STATE_SELECTION_END = "accountNameSelectionEnd"
    }
}
