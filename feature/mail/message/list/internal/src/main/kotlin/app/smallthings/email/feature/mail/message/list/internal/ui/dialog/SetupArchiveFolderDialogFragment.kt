package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.ComponentDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeModalWindowRuntime
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listPalette
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

internal class SetupArchiveFolderDialogFragment : DialogFragment() {
    private val model: SetupArchiveFolderDialogContract.ViewModel by viewModel {
        parametersOf(AccountIdFactory.of(requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG))))
    }
    private var content: NativeArchiveFolderDialogView? = null
    private var motionRuntime: NativeModalWindowRuntime? = null
    private var resultDelivered = false
    private var closeRequested = false
    private var closeCommitted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resultDelivered = savedInstanceState?.getBoolean(RESULT_DELIVERED) ?: false
        closeRequested = savedInstanceState?.getBoolean(CLOSE_REQUESTED) ?: false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        object : ComponentDialog(requireContext(), theme) {
            override fun cancel() {
                // Let the model finish persisting "do not show again" before destroying its scope.
                // Programmatic dismissal below calls dismiss(), so this does not recurse.
                if (this@SetupArchiveFolderDialogFragment.isCancelable) {
                    model.event(SetupArchiveFolderDialogContract.Event.OnDismissClicked)
                }
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        dialog?.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val runtime = NativeModalWindowRuntime(requireContext()).also { motionRuntime = it }
        return NativeArchiveFolderDialogView(
            requireContext(),
            runtime.scope,
            model::event,
            savedInstanceState?.getString(DRAFT_FOLDER_NAME).orEmpty(),
        ).also { content = it }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.state.collect { state ->
                        if (state is SetupArchiveFolderDialogContract.State.Closed) {
                            closeDialog()
                        } else {
                            isCancelable = state !is SetupArchiveFolderDialogContract.State.CreateArchiveFolder ||
                                state.syncingMessage.isNullOrBlank()
                            dialog?.setCanceledOnTouchOutside(isCancelable)
                            content?.render(state)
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

    override fun onStart() {
        super.onStart()
        content?.setStarted(true)
        motionRuntime?.setStarted(true)
        val context = requireContext()
        dialog?.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(context.listPalette().surface)
                cornerRadius = context.listDp(28).toFloat()
            })
            val available = resources.displayMetrics.widthPixels - context.listDp(48)
            setLayout(minOf(context.listDp(560), available), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    override fun onStop() {
        content?.setStarted(false)
        motionRuntime?.setStarted(false)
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
        motionRuntime?.close()
        motionRuntime = null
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
