package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.compat.feature.settings.importing.R
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.ParagraphView
import app.smallthings.email.legacy.ui.base.R as BaseR

/** The sheet owns its Window; the Fragment owns draft lifetime and the original positive-only result. */
class PasswordPromptDialogFragment : DialogFragment() {
    private lateinit var accountUuid: String
    private var inputOutgoingServerPassword = false
    private var inputIncomingServerPassword = false
    private var sheet: NativeActionSheet? = null
    private var logicalSheetOwner: Any? = null
    private var disposeContent: (() -> Unit)? = null
    private var rebindContent: (() -> Unit)? = null
    private var incoming: NativeLabeledTextField? = null
    private var outgoing: NativeLabeledTextField? = null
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
        var ui = requireContext().reverbUiEnvironment()
        val appearance = ui.appearance
        val anchor = requireActivity().window.decorView
        val glyphImage = ImageView(requireContext()).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
        }
        val glyphDescription = NativeActionDescriptionView(requireContext(), getString(BaseR.string.cancel_action))
        val glyph = FrameLayout(requireContext()).apply {
            addView(glyphImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(glyphDescription, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        // User Back/scrim/close and Cancel intentionally produce no result, matching the old prompt.
        val owner = Any()
        logicalSheetOwner = owner
        lateinit var dialog: NativeActionSheet
        fun dismissOwnedSheet() {
            if (logicalSheetOwner !== owner || !dialog.isShowing) return
            logicalSheetOwner = null
            dismiss()
        }
        dialog = NativeActionSheet(anchor,
            appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
            accountName, onDismiss = ::dismissOwnedSheet,
            closeIcon = NativeActionSheetIcon(glyph,
                { cursor, node -> glyphDescription.bindAccessibility(cursor) { node(glyph) } },
                { color -> glyphImage.imageTintList = ColorStateList.valueOf(color) }),
        )
        sheet = dialog
        val context = dialog.context
        val fields = appearance.joinedFields
        val incomingField = fields.createField(context, ui.colors, getString(R.string.settings_import_incoming_server_password_hint))
        val outgoingField = fields.createField(context, ui.colors, getString(R.string.settings_import_outgoing_server_password_hint))
        incoming = incomingField
        outgoing = outgoingField
        incomingField.editor.id = R.id.incomingServerPassword
        outgoingField.editor.id = R.id.outgoingServerPassword
        incomingField.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        outgoingField.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        incomingField.editor.setSingleLine(true)
        outgoingField.editor.setSingleLine(true)
        incomingField.editor.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        outgoingField.editor.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        incomingField.editor.setText(state.incoming)
        outgoingField.editor.setText(state.outgoing)
        incomingField.editor.setSelection(state.incomingStart.coerceIn(0, state.incoming.length),
            state.incomingEnd.coerceIn(0, state.incoming.length))
        outgoingField.editor.setSelection(state.outgoingStart.coerceIn(0, state.outgoing.length),
            state.outgoingEnd.coerceIn(0, state.outgoing.length))
        incomingField.setSupportingText(args.getString(ARG_INCOMING_SERVER_NAME)?.let {
            getString(R.string.settings_import_server_name_format, it)
        })
        outgoingField.setSupportingText(args.getString(ARG_OUTGOING_SERVER_NAME)?.let {
            getString(R.string.settings_import_server_name_format, it)
        })
        val incomingWatcher = incomingField.editor.doAfterTextChanged { state.incoming = it.toString() }
        val outgoingWatcher = outgoingField.editor.doAfterTextChanged { state.outgoing = it.toString() }
        val visibilityButtons = mutableListOf<NativeMaterialButtonView>()
        val bindVisibilityActions = mutableListOf<() -> Unit>()
        fun bindVisibility(field: NativeLabeledTextField, visible: Boolean) {
            val editor = field.editor
            val start = editor.selectionStart.coerceAtLeast(0)
            val end = editor.selectionEnd.coerceAtLeast(0)
            editor.transformationMethod = if (visible) HideReturnsTransformationMethod.getInstance()
                else PasswordTransformationMethod.getInstance()
            editor.setSelection(start.coerceAtMost(editor.length()), end.coerceAtMost(editor.length()))
        }
        fun visibilityAction(field: NativeLabeledTextField, isIncoming: Boolean): NativeMaterialButtonView {
            val eye = ImageView(context).apply {
                setImageResource(com.google.android.material.R.drawable.design_password_eye)
            }
            lateinit var action: NativeMaterialButtonView
            fun bindAction() {
                val visible = if (isIncoming) state.incomingVisible else state.outgoingVisible
                action.contentDescription = getString(if (visible) R.string.settings_import_hide_password
                    else R.string.settings_import_show_password)
                action.isSelected = visible
                eye.setImageState(if (visible) intArrayOf(android.R.attr.state_checked) else intArrayOf(), true)
                action.bindTypography(ui.textDensity, ui.fontResolver)
                action.bind("", true, ui.colors.buttonPalette)
                action.setLeadingImageTint(ui.colors.ink)
            }
            action = NativeMaterialButtonView(context, appearance.buttons.raisedIcon,
                ui.textDensity, ui.fontResolver, onClick = {
                    if (isIncoming) state.incomingVisible = !state.incomingVisible
                    else state.outgoingVisible = !state.outgoingVisible
                    bindVisibility(field, if (isIncoming) state.incomingVisible else state.outgoingVisible)
                    bindAction()
                }).apply { setLeadingView(eye) }
            bindVisibilityActions += ::bindAction
            visibilityButtons += action
            bindAction()
            field.setTrailingContent(NativeButtonTouchTarget(action))
            return action
        }
        visibilityAction(incomingField, true)
        visibilityAction(outgoingField, false)
        bindVisibility(incomingField, state.incomingVisible)
        bindVisibility(outgoingField, state.outgoingVisible)
        val requiredFields = listOfNotNull(
            incomingField.takeIf { inputIncomingServerPassword },
            outgoingField.takeIf { inputOutgoingServerPassword },
        )
        val joined = fields.createGroup(context, ui.colors, *requiredFields.toTypedArray())
        val sameTitle = ParagraphView(context, appearance.typography[NativeTypographyRole.BODY_LARGE],
            ui.textDensity, ui.fontResolver, ui.colors.settingsControls.content).apply {
            setText(getString(R.string.settings_import_use_same_password_for_outgoing_server))
        }
        lateinit var same: NativeToggleRow
        fun bindSamePassword() {
            same.bindToggle(state.samePassword, true, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
            outgoingField.visibility = if (inputOutgoingServerPassword &&
                !(inputIncomingServerPassword && state.samePassword)) View.VISIBLE else View.GONE
        }
        same = NativeToggleRow(context, sameTitle, null, NativeMaterialSwitchView(context, ui.colors.switchPalette),
            onChanged = { checked -> state.samePassword = checked; bindSamePassword() }).apply {
            id = R.id.useSamePasswordCheckbox
            visibility = if (inputIncomingServerPassword && inputOutgoingServerPassword) View.VISIBLE else View.GONE
        }
        val toggleGroup = appearance.groupSurfaces.settingsGroup.create(context).apply {
            addRow(same, smallthingz.ui.components.NativeGroupLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            visibility = same.visibility
        }
        val body = PasswordInteropFrame(context).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(toggleGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(joined.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (appearance.modals.sheet.bodyGapDp * ui.textDensity.density).toInt()
                })
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val accept = NativeMaterialButtonView(context, appearance.buttons.filled,
            ui.textDensity, ui.fontResolver, onClick = {
                if (logicalSheetOwner === owner && dialog.isShowing && !delivered) {
                    delivered = true
                    logicalSheetOwner = null
                    deliverPasswordPromptResult()
                    dismiss()
                }
            })
        val cancel = NativeMaterialButtonView(context, appearance.buttons.neutralText,
            ui.textDensity, ui.fontResolver, onClick = ::dismissOwnedSheet)
        val actions = PasswordInteropFrame(context).apply {
            addView(PasswordActionsLayout(context, cancel, accept,
                appearance.modals.sheet.bodyGapDp),
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
        val actionInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
        val content = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            content.hit(actions, listOf(actionInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        fun bindContent() {
            // Repaint the same sheet and editor objects; the Editable and selection remain owned here.
            ui = requireContext().reverbUiEnvironment()
            dialog.updateStyle(appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
            joined.bindPalette(ui.colors)
            appearance.groupSurfaces.settingsGroup.bind(toggleGroup, ui.colors)
            sameTitle.setTypography(appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            sameTitle.animateTextColor(ui.colors.settingsControls.content)
            bindSamePassword()
            bindVisibilityActions.forEach { it() }
            accept.bindTypography(ui.textDensity, ui.fontResolver)
            cancel.bindTypography(ui.textDensity, ui.fontResolver)
            accept.bind(getString(BaseR.string.okay_action), true, ui.colors.buttonPalette)
            cancel.bind(getString(BaseR.string.cancel_action), true, ui.colors.buttonPalette)
        }
        disposeContent = {
            incomingField.editor.removeTextChangedListener(incomingWatcher)
            outgoingField.editor.removeTextChangedListener(outgoingWatcher)
            same.close()
            visibilityButtons.forEach { it.close() }
            accept.close()
            cancel.close()
            bodyInput.close()
            actionInput.close()
        }
        rebindContent = rebind@{
            if (logicalSheetOwner !== owner || sheet !== dialog || !dialog.isShowing) return@rebind
            bindContent()
        }
        bindContent()
        return dialog
    }

    override fun onResume() {
        super.onResume()
        rebindContent?.invoke()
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
        incoming?.editor?.let {
            state.incoming = it.text.toString()
            state.incomingStart = it.selectionStart.coerceAtLeast(0)
            state.incomingEnd = it.selectionEnd.coerceAtLeast(0)
        }
        outgoing?.editor?.let {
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

private class PasswordInteropFrame(context: Context) : FrameLayout(context), NativeAndroidInteropHost {
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}

/** Reflows the same native actions using their uncompressed label widths. */
private class PasswordActionsLayout(
    context: Context,
    private val cancel: NativeMaterialButtonView,
    private val accept: NativeMaterialButtonView,
    private val gapDp: Float,
) : ViewGroup(context) {
    private val cancelTarget = NativeButtonTouchTarget(cancel)
    private val acceptTarget = NativeButtonTouchTarget(accept)
    private var stacked = false
    private val gap get() = (gapDp * resources.displayMetrics.density + 0.5f).toInt()

    init {
        addView(cancelTarget)
        addView(acceptTarget)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cancelWidth = maxOf(cancel.preferredWidth(false),
            (cancel.minimumTouchTargetDp * resources.displayMetrics.density + 0.5f).toInt())
        val acceptWidth = maxOf(accept.preferredWidth(false),
            (accept.minimumTouchTargetDp * resources.displayMetrics.density + 0.5f).toInt())
        val preferred = cancelWidth + gap + acceptWidth
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) preferred
            else MeasureSpec.getSize(widthMeasureSpec)
        stacked = preferred > width
        val unspecifiedHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        cancelTarget.measure(MeasureSpec.makeMeasureSpec(minOf(width, cancelWidth), MeasureSpec.EXACTLY), unspecifiedHeight)
        acceptTarget.measure(MeasureSpec.makeMeasureSpec(minOf(width, acceptWidth), MeasureSpec.EXACTLY), unspecifiedHeight)
        val height = if (stacked) cancelTarget.measuredHeight + gap + acceptTarget.measuredHeight
            else maxOf(cancelTarget.measuredHeight, acceptTarget.measuredHeight)
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        fun place(child: View, start: Int, y: Int) {
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
        if (stacked) {
            place(cancelTarget, width - cancelTarget.measuredWidth, 0)
            place(acceptTarget, width - acceptTarget.measuredWidth, cancelTarget.measuredHeight + gap)
        } else {
            val start = width - cancelTarget.measuredWidth - gap - acceptTarget.measuredWidth
            place(cancelTarget, start, (height - cancelTarget.measuredHeight) / 2)
            place(acceptTarget, start + cancelTarget.measuredWidth + gap, (height - acceptTarget.measuredHeight) / 2)
        }
    }
}
