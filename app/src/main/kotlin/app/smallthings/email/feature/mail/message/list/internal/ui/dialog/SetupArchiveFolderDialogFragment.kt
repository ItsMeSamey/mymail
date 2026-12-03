package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import app.smallthings.email.core.ui.theme.api.hasReverbActionFooter

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.Job
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import android.os.Bundle
import android.view.View
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

internal class SetupArchiveFolderDialogFragment : DialogFragment() {
    private val model: SetupArchiveFolderDialogContract.ViewModel by viewModel {
        parametersOf(AccountIdFactory.of(requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG))))
    }
    private var content: NativeArchiveFolderDialogView? = null
    private var sheet: NativeActionSheet? = null
    private var updates: Job? = null
    private var bodyInput: NativeAndroidInteropNode? = null
    private var actionInput: NativeAndroidInteropNode? = null
    private var resultDelivered = false
    private var closeRequested = false
    private var closeCommitted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resultDelivered = savedInstanceState?.getBoolean(RESULT_DELIVERED) ?: false
        closeRequested = savedInstanceState?.getBoolean(CLOSE_REQUESTED) ?: false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val anchor = requireActivity().window.decorView
        val ui = anchor.context.reverbUiEnvironment()
        val dialog = reverbActionSheet(anchor, ui.appearance.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
            "", ::requestDismissal,
        )
        sheet = dialog
        dialog.setDismissalAdmission { canDismiss() }
        val view = NativeArchiveFolderDialogView(dialog.context, dialog.contentContext.runtime.scope, { event ->
            if (dialog.acceptsContentActions) {
                if (event == SetupArchiveFolderDialogContract.Event.OnDismissClicked) dialog.requestAnimatedDismiss()
                else model.event(event)
            }
        },
            savedInstanceState?.getString(DRAFT_FOLDER_NAME).orEmpty(), dialog.contentContext.accessibility) { title -> dialog.bind(title, ::requestDismissal) }
        content = view
        val body = SheetSlot(dialog.context, view)
        val actions = SheetSlot(dialog.context, view.actions)
        val bodyNode = NativeAndroidInteropNode(body, body.nativeInteropRequests).also { bodyInput = it }
        val actionNode = NativeAndroidInteropNode(actions, actions.nativeInteropRequests).also { actionInput = it }
        val slots = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            slots.hit(body, listOf(bodyNode), minimumTouchTarget = Size.Zero),
            slots.hit(actions, listOf(actionNode), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        return dialog
    }

    private fun canDismiss(): Boolean {
        val current = model.state.value
        return content != null && !closeRequested && current !is SetupArchiveFolderDialogContract.State.Closed &&
            (current !is SetupArchiveFolderDialogContract.State.CreateArchiveFolder || current.syncingMessage.isNullOrBlank())
    }

    private fun requestDismissal() {
        if (canDismiss()) model.event(SetupArchiveFolderDialogContract.Event.OnDismissClicked)
    }

    override fun onStart() {
        super.onStart()
        content?.setStarted(true)
        updates = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.state.collect { state ->
                        if (state is SetupArchiveFolderDialogContract.State.Closed) {
                            closeDialog()
                        } else {
                            content?.render(state)
                            sheet?.refreshDismissalAdmission()
                        }
                    }
                }
                launch {
                    model.collectEffects { effect ->
                        if (effect == SetupArchiveFolderDialogContract.Effect.DismissDialog) closeDialog()
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val ui = requireContext().reverbUiEnvironment()
        sheet?.updateStyle(ui.appearance.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        content?.refreshAppearance()
    }

    override fun onStop() {
        updates?.cancel()
        updates = null
        content?.setStarted(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (closeRequested || model.state.value is SetupArchiveFolderDialogContract.State.Closed) closeDialog()
    }

    private fun closeDialog() {
        closeRequested = true
        // A completion may race Activity state saving. Keep the request until onResume instead
        // of losing the transaction or marking DialogFragment dismissed before commit is legal.
        if (closeCommitted || !isAdded || parentFragmentManager.isStateSaved) return
        closeCommitted = true
        if (!resultDelivered) {
            resultDelivered = true
            setFragmentResult(SetupArchiveFolderDialogFragmentFactory.RESULT_CODE_DISMISS_REQUEST_KEY, Bundle.EMPTY)
        }
        dismiss()
    }

    // Do not send a result from onDismiss: DialogFragment also closes its window during
    // configuration-change view teardown, which is not a user dismissal or terminal outcome.
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(DRAFT_FOLDER_NAME, content?.draftFolderName)
        outState.putBoolean(RESULT_DELIVERED, resultDelivered)
        outState.putBoolean(CLOSE_REQUESTED, closeRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        content?.close()
        content = null
        updates?.cancel()
        updates = null
        bodyInput?.close()
        actionInput?.close()
        bodyInput = null
        actionInput = null
        sheet = null
        super.onDestroyView()
    }

    companion object Factory : SetupArchiveFolderDialogFragmentFactory {
        private const val TAG = "SetupArchiveFolderDialogFragmentFactory"
        private const val ACCOUNT_UUID_ARG = "SetupArchiveFolderDialogFragmentFactory_accountUuid"
        private const val DRAFT_FOLDER_NAME = "archive_folder_draft_name"
        private const val RESULT_DELIVERED = "archive_folder_result_delivered"
        private const val CLOSE_REQUESTED = "archive_folder_close_requested"

        override fun show(accountUuid: String, fragmentManager: FragmentManager) {
            SetupArchiveFolderDialogFragment().apply {
                arguments = Bundle().apply { putString(ACCOUNT_UUID_ARG, accountUuid) }
            }.show(fragmentManager, TAG)
        }
    }
}

private class SheetSlot(context: Context, content: View) : FrameLayout(context), smallthingz.ui.components.NativeActionFooter, NativeAndroidInteropHost {
    override val isActionFooter: Boolean get() = hasReverbActionFooter()
    override val nativeInteropRequests = NativeAndroidInteropRequests()

    init { addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}
