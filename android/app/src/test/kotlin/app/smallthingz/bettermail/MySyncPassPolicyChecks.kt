package app.smallthingz.bettermail

import app.smallthingz.bettermail.MySyncPassPolicy.SavedBinding
import app.smallthingz.bettermail.MySyncPassPolicy.Admission
import app.smallthingz.bettermail.MySyncPassPolicy.Pending
import app.smallthingz.bettermail.MySyncPassPolicy.Outcome
import app.smallthingz.bettermail.MySyncPassPolicy.Next
import app.smallthingz.bettermail.MySyncPassPolicy.Disposition

/** Synthetic policy only; no Android provider, account, login or credentials. */
internal object MySyncPassPolicyChecks {
    private val signer = "a".repeat(64)
    private val account = "b".repeat(64)
    private val local = "c".repeat(64)
    private val epoch = "d".repeat(64)
    private val replacement = "e".repeat(64)
    private val live = MySyncPassPolicy.Identity(signer, account, local, epoch)
    private val bound = MySyncPassPolicy.SavedBinding(signer, account, local)

    @JvmStatic fun main(args: Array<String>) {
        check(args.isEmpty())
        admission()
        explicitReview()
        acknowledgements()
        failures()
        preferenceReceipts()
        println("MYMAIL_DIRECT_PASS_POLICY_SYNTHETIC_PASS (5 groups)")
    }

    private fun admission() = with(MySyncPassPolicy) {
        check(admit(SavedBinding(null, null, null), live) == Admission.ReviewRequired)
        check(admit(SavedBinding(signer, account, null), live) == Admission.ReviewRequired)
        check(admit(SavedBinding(signer, null, null), live) == Admission.ReviewRequired)
        check(admit(SavedBinding(null, account, local), live) == Admission.Invalid)
        check(admit(SavedBinding(signer, null, local), live) == Admission.Invalid)
        check(admit(SavedBinding(signer, "bad", null), live) == Admission.Invalid)
        check(admit(bound, live.copy(epoch = "bad")) == Admission.Invalid)
        check(admit(bound, live) == Admission.Ready)
        check(admit(bound, live.copy(epoch = replacement)) == Admission.Ready)
        check(admit(bound, live.copy(signer = replacement)) == Admission.ReviewRequired)
        check(admit(bound, live.copy(account = replacement)) == Admission.ReviewRequired)
        check(admit(bound, live.copy(local = replacement)) == Admission.ReviewRequired)
    }

    private fun explicitReview() = with(MySyncPassPolicy) {
        check(confirmReview(live, live) == bound)
        for (other in listOf(live.copy(signer = replacement), live.copy(account = replacement),
            live.copy(local = replacement), live.copy(epoch = replacement))) {
            check(confirmReview(live, other) == null)
        }
        // An approved new identity does not erase original uncertain state.
        check(!canStartWrite(Admission.Ready, Pending.Uncertain))
        check(!canStartWrite(Admission.Ready, Pending.ReviewRequired))
        check(!canStartWrite(Admission.ReviewRequired, Pending.Ready))
        check(canStartWrite(Admission.Ready, Pending.Ready))
    }

    private fun acknowledgements() = with(MySyncPassPolicy) {
        check(resolveWrite(Outcome.Applied, live, live) == Disposition(null, Next.CommitAcknowledged))
        for (other in listOf(null, live.copy(signer = replacement), live.copy(account = replacement),
            live.copy(local = replacement), live.copy(epoch = replacement))) {
            check(resolveWrite(Outcome.Applied, live, other) ==
                Disposition(Pending.Uncertain, Next.ReconcileExact))
        }
    }

    private fun failures() = with(MySyncPassPolicy) {
        for (status in listOf(Outcome.Unknown, Outcome.Internal)) {
            check(resolveWrite(status, live, live) == Disposition(Pending.Uncertain, Next.ReconcileExact))
            check(resolveWrite(status, live, null).pending == Pending.Uncertain)
        }
        for (status in listOf(Outcome.AccountChanged, Outcome.OwnerChanged)) {
            check(resolveWrite(status, live, live) == Disposition(Pending.ReviewRequired, Next.ReviewOwner))
        }
        for (status in listOf(Outcome.Unavailable, Outcome.TimedOutBeforeEffect)) {
            check(resolveWrite(status, live, live) == Disposition(Pending.Ready, Next.RetryAfterBackoff))
            check(resolveWrite(status, live, null).next == Next.ReviewOwner)
        }
        for (status in listOf(Outcome.Rejected, Outcome.CancelledBeforeEffect)) {
            check(resolveWrite(status, live, live) == Disposition(Pending.Ready, Next.Stop))
        }
    }
    private fun preferenceReceipts()=with(MySyncPassPolicy){
        val receipt="f".repeat(64)
        check(reconcilesPreference(bound,live,receipt,receipt))
        check(reconcilesPreference(bound,live.copy(epoch=replacement),receipt,receipt))
        check(!reconcilesPreference(bound,live,receipt,null))
        check(!reconcilesPreference(bound,live,receipt,replacement))
        check(!reconcilesPreference(bound,live,"invalid","invalid"))
        for(other in listOf(live.copy(signer=replacement),live.copy(account=replacement),live.copy(local=replacement)))
            check(!reconcilesPreference(bound,other,receipt,receipt))
    }

}
