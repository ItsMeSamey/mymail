package app.smallthings.email.legacy.ui.compose

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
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
        private val sheet: Int,
    ) {
        SAVE_OR_DISCARD(R.string.save_or_discard_draft_message_dlg_title,
            R.string.save_or_discard_draft_message_instructions_fmt, R.string.save_draft_action,
            R.string.discard_action, ComposerNavigation.SAVE_OR_DISCARD),
        DISCARD_WITHOUT_DRAFT_FOLDER(R.string.confirm_discard_draft_message_title,
            R.string.confirm_discard_draft_message, R.string.discard_action,
            BaseR.string.cancel_action, ComposerNavigation.WITHOUT_FOLDER),
        CONFIRM_DISCARD(R.string.dialog_confirm_delete_title, R.string.dialog_confirm_delete_message,
            R.string.dialog_confirm_delete_confirm_button, R.string.dialog_confirm_delete_cancel_button,
            ComposerNavigation.CONFIRM_DISCARD);

        internal fun plan(draftId: Long?, up: Boolean) = SheetPlan(ComposerNavigation.draftPanelV1(sheet, draftId != null, up))
        internal fun entryEdge(navigateUp: Boolean): NativeSheetEdge = plan(null, navigateUp).edge
        internal fun message(draftId: Long?): Int = message(plan(draftId, false))
        internal fun message(plan: SheetPlan): Int =
            if (plan.hasSavedCopy) R.string.save_or_discard_draft_message_changes else message
        internal fun decision(which: Int, draftId: Long?): Decision? = plan(draftId, false).decision(which)
    }
    enum class Decision { SAVE, DISCARD, KEEP_SAVED_DRAFT, DISCARD_WITH_NOTICE }

    @JvmInline
    internal value class SheetPlan(private val wire: Int) {
        val hasSavedCopy get() = wire and 64 != 0
        val edge get() = if (wire and 128 != 0) NativeSheetEdge.TOP else NativeSheetEdge.BOTTOM
        val focusButton get() = if (wire and 256 != 0) DialogInterface.BUTTON_NEGATIVE else DialogInterface.BUTTON_POSITIVE
        fun decision(which: Int): Decision? = when (when (which) {
            DialogInterface.BUTTON_POSITIVE -> wire and 7
            DialogInterface.BUTTON_NEGATIVE -> (wire ushr 3) and 7
            else -> 0
        }) {
            1 -> Decision.SAVE
            2 -> Decision.KEEP_SAVED_DRAFT
            3 -> Decision.DISCARD
            4 -> Decision.DISCARD_WITH_NOTICE
            else -> null
        }
    }

    interface Listener {
        fun onDraftDecision(decision: Decision, accountId: String, draftId: Long?, navigateUp: Boolean)
    }

    private var sheet: NativeLegacyDialogSheet? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val kind = Kind.valueOf(requireNotNull(args.getString(KIND)))
        val draftId = if (args.containsKey(DRAFT)) args.getLong(DRAFT) else null
        val up = args.getBoolean(NAVIGATE_UP)
        val plan = kind.plan(draftId, up)
        val owner = NativeLegacyDialogSheet.confirmation(
            requireActivity(), getString(kind.title), getString(kind.message(plan)),
            getString(kind.confirm), getString(kind.secondary), plan.focusButton,
            { which ->
                plan.decision(which)?.let { decision ->
                    (activity as? Listener)?.onDraftDecision(decision, requireNotNull(args.getString(ACCOUNT)), draftId, up)
                }
                dismissAllowingStateLoss()
            },
            { dismissAllowingStateLoss() },
            plan.edge,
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
