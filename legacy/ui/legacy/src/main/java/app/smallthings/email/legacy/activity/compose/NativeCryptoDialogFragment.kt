package app.smallthings.email.legacy.activity.compose

import android.app.Dialog
import android.content.DialogInterface
import app.smallthings.email.legacy.ui.compose.NativeComposerPromptSheet
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt
import app.smallthings.email.legacy.view.HighlightDialogFragment

/** Keeps the original showcase/keyboard lifecycle while the sheet owns only presentation. */
abstract class NativeCryptoDialogFragment : HighlightDialogFragment() {
    private var nativePrompt: NativeComposerPromptSheet? = null

    protected fun createNativeCryptoDialog(
        prompt: NativeCryptoPrompt,
        positiveLabel: Int,
        positive: DialogInterface.OnClickListener?,
        negativeLabel: Int,
        negative: DialogInterface.OnClickListener?,
    ): Dialog {
        val owner = NativeComposerPromptSheet.crypto(
            requireActivity().window.decorView, prompt, positiveLabel, positive, negativeLabel, negative,
            canCancel = { isCancelable },
            onCancel = { dialog ->
                onCancel(dialog)
                dialog.dismiss()
            },
        )
        nativePrompt = owner
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        nativePrompt?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        nativePrompt?.setOwnerResumed(true)
    }

    override fun onPause() {
        nativePrompt?.setOwnerResumed(false)
        super.onPause()
    }

    override fun setCancelable(cancelable: Boolean) {
        super.setCancelable(cancelable)
        nativePrompt?.refreshCancellation()
    }

    override fun onDestroyView() {
        nativePrompt?.close()
        nativePrompt = null
        super.onDestroyView()
    }
}
