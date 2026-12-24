package app.smallthings.email.legacy.activity.compose

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import app.smallthings.email.android.R
import androidx.annotation.IdRes
import app.smallthings.email.legacy.ui.compose.ComposerCryptoSheet
import app.smallthings.email.legacy.ui.compose.NativeCryptoPrompt
import app.smallthings.email.legacy.view.HighlightDialogFragment

/** Keep the old fragment names and typed Bundle keys for Android state restoration. */
abstract class NativeCryptoDialogFragment(private val prompt: NativeCryptoPrompt) : HighlightDialogFragment() {
    private var nativePrompt: ComposerCryptoSheet? = null

    companion object {
        private const val FIRST = "first_time"
        private const val GOT_IT = "is_gotit"
        @JvmStatic fun highlightArguments(view: Int) = Bundle().apply { putInt(HighlightDialogFragment.ARG_HIGHLIGHT_VIEW, view) }
        @JvmStatic fun specialArguments(view: Int, first: Boolean) =
            highlightArguments(view).apply { putInt(FIRST, if (first) 1 else 0) }
        @JvmStatic fun errorArguments(view: Int, gotIt: Boolean) =
            highlightArguments(view).apply { putBoolean(GOT_IT, gotIt) }

    }

    private data class Actions(val positive: Int, val negative: Int = 0, val disable: Boolean = false)

    private fun actions(): Actions {
        val first = requireArguments().getInt(FIRST) != 0
        return when (prompt) {
            NativeCryptoPrompt.ENABLED_ERROR -> Actions(
                R.string.openpgp_enabled_error_disable,
                if (requireArguments().getBoolean(GOT_IT)) R.string.openpgp_enabled_error_gotit
                else R.string.openpgp_enabled_error_back,
                disable = true,
            )
            NativeCryptoPrompt.ENCRYPTION_DESCRIPTION -> Actions(R.string.openpgp_sign_only_ok)
            NativeCryptoPrompt.INLINE -> if (first) Actions(R.string.openpgp_inline_ok)
                else Actions(R.string.openpgp_inline_disable, R.string.openpgp_inline_keep_enabled, disable = true)
            NativeCryptoPrompt.SIGN_ONLY -> if (first) Actions(R.string.openpgp_sign_only_ok)
                else Actions(R.string.openpgp_sign_only_disable, R.string.openpgp_sign_only_keep_enabled, disable = true)
        }
    }

    final override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val actions = actions()
        val positive = DialogInterface.OnClickListener { dialog, _ ->
            if (actions.disable) {
                val host = activity ?: return@OnClickListener
                when (prompt) {
                    NativeCryptoPrompt.ENABLED_ERROR -> (host as PgpEnabledErrorDialog.OnOpenPgpDisableListener).onOpenPgpClickDisable()
                    NativeCryptoPrompt.INLINE -> (host as PgpInlineDialog.OnOpenPgpInlineChangeListener).onOpenPgpInlineChange(false)
                    NativeCryptoPrompt.SIGN_ONLY -> (host as PgpSignOnlyDialog.OnOpenPgpSignOnlyChangeListener).onOpenPgpSignOnlyChange(false)
                    NativeCryptoPrompt.ENCRYPTION_DESCRIPTION -> error("Unexpected prompt action")
                }
            }
            dialog.dismiss()
        }
        val owner = ComposerCryptoSheet.crypto(
            requireActivity().window.decorView, prompt, actions.positive, positive,
            actions.negative, DialogInterface.OnClickListener { dialog, _ -> dialog.dismiss() },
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

class PgpEnabledErrorDialog : NativeCryptoDialogFragment(NativeCryptoPrompt.ENABLED_ERROR) {
    fun interface OnOpenPgpDisableListener {
        fun onOpenPgpClickDisable()
    }

    companion object {
        @JvmStatic fun newInstance(isGotItDialog: Boolean, @IdRes showcaseView: Int) =
            PgpEnabledErrorDialog().apply { arguments = NativeCryptoDialogFragment.errorArguments(showcaseView, isGotItDialog) }
    }
}

class PgpEncryptDescriptionDialog : NativeCryptoDialogFragment(NativeCryptoPrompt.ENCRYPTION_DESCRIPTION) {
    companion object {
        @JvmStatic fun newInstance(@IdRes showcaseView: Int) =
            PgpEncryptDescriptionDialog().apply { arguments = NativeCryptoDialogFragment.highlightArguments(showcaseView) }
    }
}

class PgpInlineDialog : NativeCryptoDialogFragment(NativeCryptoPrompt.INLINE) {
    fun interface OnOpenPgpInlineChangeListener {
        fun onOpenPgpInlineChange(enabled: Boolean)
    }

    companion object {
        const val ARG_FIRST_TIME = "first_time"
        @JvmStatic fun newInstance(firstTime: Boolean, @IdRes showcaseView: Int) =
            PgpInlineDialog().apply { arguments = NativeCryptoDialogFragment.specialArguments(showcaseView, firstTime) }
    }
}

class PgpSignOnlyDialog : NativeCryptoDialogFragment(NativeCryptoPrompt.SIGN_ONLY) {
    fun interface OnOpenPgpSignOnlyChangeListener {
        fun onOpenPgpSignOnlyChange(enabled: Boolean)
    }

    companion object {
        const val ARG_FIRST_TIME = "first_time"
        @JvmStatic fun newInstance(firstTime: Boolean, @IdRes showcaseView: Int) =
            PgpSignOnlyDialog().apply { arguments = NativeCryptoDialogFragment.specialArguments(showcaseView, firstTime) }
    }
}
