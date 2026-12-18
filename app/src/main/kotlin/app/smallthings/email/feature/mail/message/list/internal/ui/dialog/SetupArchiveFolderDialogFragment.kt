package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.app.Dialog
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

internal class SetupArchiveFolderDialogFragment : DialogFragment() {
    private val model: SetupArchiveFolderDialogContract.ViewModel by viewModel {
        parametersOf(AccountIdFactory.of(requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG))))
    }
    private var content: NativeArchiveFolderDialogView? = null
    private var sheet: PortableDialogWindow? = null
    private var updates: Job? = null
    private var resultDelivered = false
    private var closeRequested = false
    private var closeCommitted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resultDelivered = savedInstanceState?.getBoolean(RESULT_DELIVERED) ?: false
        closeRequested = savedInstanceState?.getBoolean(CLOSE_REQUESTED) ?: false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val activity = requireActivity()
        val owner = model
        lateinit var view: NativeArchiveFolderDialogView
        view = NativeArchiveFolderDialogView(activity, ArchiveFrameClock.Display, { event ->
            val window = sheet
            if (content === view && window != null && window.acceptsContentAction() && view.represents(owner.state.value)) {
                if (event == SetupArchiveFolderDialogContract.Event.OnDismissClicked) window.requestDismissal()
                else owner.event(event)
            }
        }, savedInstanceState?.getString(DRAFT_FOLDER_NAME).orEmpty()) { title -> if (content === view) sheet?.setContentTitle(title) }
        content = view
        val window = PortableDialogWindow(activity, activity.window,
            getString(R.string.setup_archive_folder_dialog_email_can_not_be_archived), "",
            getString(android.R.string.cancel), null, AppCompatR.attr.isLightTheme,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots(view, view.actions, view::refreshAppearance),
        ) {
            if (content === view && canDismiss()) owner.event(SetupArchiveFolderDialogContract.Event.OnDismissClicked)
        }
        sheet = window
        window.useEditorBackPriority()
        window.setDismissalAdmission { content === view && canDismiss() }
        return window.dialog
    }

    private fun canDismiss(): Boolean {
        return !closeRequested && content?.canDismiss(model.state.value) == true
    }

    override fun onStart() {
        super.onStart()
        val view = content ?: return
        val window = sheet ?: return
        view.setStarted(true)
        updates = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.state.collect { state ->
                        if (content !== view) return@collect
                        if (state is SetupArchiveFolderDialogContract.State.Closed) {
                            closeDialog()
                        } else {
                            view.render(state)
                            if (content === view) window.refreshDismissalAdmission()
                        }
                    }
                }
                launch {
                    model.collectEffects { effect ->
                        if (content === view && effect == SetupArchiveFolderDialogContract.Effect.DismissDialog) closeDialog()
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        sheet?.rebindEnvironment()
    }

    override fun onStop() {
        updates?.cancel()
        updates = null
        content?.setStarted(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
        if (closeRequested || model.state.value is SetupArchiveFolderDialogContract.State.Closed) closeDialog()
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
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
        val retiring = content
        content = null
        retiring?.close()
        updates?.cancel()
        updates = null
        sheet?.close()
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
