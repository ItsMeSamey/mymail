package app.smallthings.email.feature.notification.impl.ui.dialog

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentActionListener
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentFactory
import app.smallthings.email.feature.notification.api.ui.dialog.NativeErrorNotificationsSheet
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

internal class ErrorNotificationsDialogFragment : DialogFragment() {
    private val stream: InAppNotificationStream by inject()
    private var listener: ErrorNotificationsDialogFragmentActionListener? = null
    private var sheet: NativeErrorNotificationsSheet? = null
    private var updates: Job? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return NativeErrorNotificationsSheet(
            activity = requireActivity(),
            onDismiss = { dismiss() },
            onNotificationActionClick = { action -> dismiss(); listener?.onNotificationActionClick(action) },
        ).also { sheet = it }.dialog
    }

    override fun onStart() {
        super.onStart()
        sheet?.bindAppearance()
        updates?.cancel()
        updates = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                stream.notifications.collect { notifications ->
                    val visuals = notifications.mapNotNull(BannerInlineVisual::from).toPersistentSet()
                    sheet?.submit(visuals)
                    if (visuals.isEmpty()) dismiss()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    override fun onDismiss(dialog: DialogInterface) {
        updates?.cancel()
        updates = null
        sheet?.close()
        sheet = null
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        updates?.cancel()
        updates = null
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = parentFragment as? ErrorNotificationsDialogFragmentActionListener
            ?: context as? ErrorNotificationsDialogFragmentActionListener
    }

    override fun onDetach() {
        super.onDetach()
        listener = null
    }

    companion object Factory : ErrorNotificationsDialogFragmentFactory {
        private const val TAG = "ErrorNotificationsDialogFragment"
        override fun show(fragmentManager: FragmentManager) {
            ErrorNotificationsDialogFragment().show(fragmentManager, TAG)
        }
    }
}

