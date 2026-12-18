package app.smallthings.email.legacy.activity.compose

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import app.smallthings.email.android.R
import app.smallthings.email.backend.ComposerFields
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

        private val labels = intArrayOf(
            0, R.string.openpgp_enabled_error_disable, R.string.openpgp_enabled_error_back,
            R.string.openpgp_enabled_error_gotit, R.string.openpgp_sign_only_ok, R.string.openpgp_inline_ok,
            R.string.openpgp_inline_disable, R.string.openpgp_inline_keep_enabled,
            R.string.openpgp_sign_only_disable, R.string.openpgp_sign_only_keep_enabled,
        )
    }

    final override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val variant = when (prompt) {
            NativeCryptoPrompt.ENABLED_ERROR -> requireArguments().getBoolean(GOT_IT)
            NativeCryptoPrompt.ENCRYPTION_DESCRIPTION -> false
            else -> requireArguments().getInt(FIRST) != 0
        }
        val plan = ComposerFields.promptV1(prompt.ordinal, variant)
        check(plan > 0)
        val positive = DialogInterface.OnClickListener { dialog, _ ->
            if (plan and 256 != 0) {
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
            requireActivity().window.decorView, prompt, labels[plan and 15], positive,
            labels[(plan ushr 4) and 15], DialogInterface.OnClickListener { dialog, _ -> dialog.dismiss() },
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
