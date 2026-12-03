package app.smallthings.email.legacy.ui.compose

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import smallthingz.ui.components.NativeDialogEdge
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.android.R
import app.smallthings.email.android.R as BaseR

/** A restored prompt remains tied to the compose account and draft that the user saw. */
class ComposerDraftDialog : DialogFragment() {
    enum class Kind(
        internal val title: Int,
        private val message: Int,
        internal val confirm: Int,
        internal val secondary: Int,
        private val confirmDecision: Decision,
    ) {
        SAVE_OR_DISCARD(R.string.save_or_discard_draft_message_dlg_title,
            R.string.save_or_discard_draft_message_instructions_fmt, R.string.save_draft_action,
            R.string.discard_action, Decision.SAVE),
        DISCARD_WITHOUT_DRAFT_FOLDER(R.string.confirm_discard_draft_message_title,
            R.string.confirm_discard_draft_message, R.string.discard_action,
            BaseR.string.cancel_action, Decision.DISCARD_WITH_NOTICE),
        CONFIRM_DISCARD(R.string.dialog_confirm_delete_title, R.string.dialog_confirm_delete_message,
            R.string.dialog_confirm_delete_confirm_button, R.string.dialog_confirm_delete_cancel_button,
            Decision.DISCARD);

        internal fun entryEdge(navigateUp: Boolean): NativeDialogEdge =
            if (this == CONFIRM_DISCARD || navigateUp) NativeDialogEdge.TOP else NativeDialogEdge.BOTTOM

        internal fun message(draftId: Long?): Int =
            if (this == SAVE_OR_DISCARD && draftId != null) R.string.save_or_discard_draft_message_changes else message

        internal fun decision(which: Int, draftId: Long?): Decision? = when {
            which == DialogInterface.BUTTON_POSITIVE -> confirmDecision
            which != DialogInterface.BUTTON_NEGATIVE || this != SAVE_OR_DISCARD -> null
            draftId == null -> Decision.DISCARD
            else -> Decision.KEEP_SAVED_DRAFT
        }
    }
    enum class Decision { SAVE, DISCARD, KEEP_SAVED_DRAFT, DISCARD_WITH_NOTICE }

    interface Listener {
        fun onDraftDecision(decision: Decision, accountId: String, draftId: Long?, navigateUp: Boolean)
    }

    private var sheet: NativeLegacyDialogSheet? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val kind = Kind.valueOf(requireNotNull(args.getString(KIND)))
        val draftId = if (args.containsKey(DRAFT)) args.getLong(DRAFT) else null
        val owner = NativeLegacyDialogSheet.confirmation(
            requireActivity().window.decorView, getString(kind.title), getString(kind.message(draftId)),
            getString(kind.confirm),
            getString(kind.secondary), if (kind == Kind.SAVE_OR_DISCARD) DialogInterface.BUTTON_NEGATIVE
                else DialogInterface.BUTTON_POSITIVE,
            { which ->
                val decision = kind.decision(which, draftId)
                if (decision != null) {
                    (activity as? Listener)?.onDraftDecision(decision, requireNotNull(args.getString(ACCOUNT)),
                        draftId, args.getBoolean(NAVIGATE_UP))
                }
                dismissAllowingStateLoss()
            },
            { dismissAllowingStateLoss() },
            kind.entryEdge(args.getBoolean(NAVIGATE_UP)),
        )
        sheet = owner
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        sheet?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    override fun onDestroyView() {
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "composer-draft-decision"
        private const val KIND = "kind"
        private const val ACCOUNT = "account"
        private const val DRAFT = "draft"
        private const val NAVIGATE_UP = "navigateUp"

        @JvmStatic
        fun open(manager: FragmentManager, kind: Kind, accountId: String, draftId: Long?, navigateUp: Boolean) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            ComposerDraftDialog().apply {
                arguments = Bundle().apply {
                    putString(KIND, kind.name)
                    putString(ACCOUNT, accountId)
                    if (draftId != null) putLong(DRAFT, draftId)
                    putBoolean(NAVIGATE_UP, navigateUp)
                }
            }.showNow(manager, TAG)
        }
    }
}
