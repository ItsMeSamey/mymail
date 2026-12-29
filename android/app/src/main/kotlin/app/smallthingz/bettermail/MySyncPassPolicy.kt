package app.smallthingz.bettermail

/** Pure policy only. The real shared MySync client must supply the verified
 * installed signer and actual ORE2 identity. Never populate these from a
 * request, intent or an unverified provider response. */
internal object MySyncPassPolicy {
    data class Identity(val signer: String, val account: String, val local: String, val epoch: String) {
        override fun toString() = "MySyncIdentity(<redacted>)"
    }

    /** Existing encrypted settings retain signer/account and pending edits.
     * Local identity is missing in older settings and requires explicit
     * review. No transport epoch is saved. */
    data class SavedBinding(val signer: String?, val account: String?, val local: String?) {
        override fun toString() = "MySyncBinding(<redacted>)"
    }

    enum class Admission { Ready, ReviewRequired, Invalid }
    private fun canonical(value: String) = value.length == 64 &&
        value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun Identity.valid() = canonical(signer) && canonical(account) &&
        canonical(local) && canonical(epoch)

    fun admit(saved: SavedBinding, live: Identity): Admission {
        if (!live.valid() || listOfNotNull(saved.signer, saved.account, saved.local).any { !canonical(it) } ||
            (saved.signer == null && (saved.account != null || saved.local != null)) ||
            (saved.account == null && saved.local != null)) return Admission.Invalid
        return if (saved.signer == live.signer && saved.account == live.account &&
            saved.local == live.local) Admission.Ready else Admission.ReviewRequired
    }

    /** Only an explicit review of the exact authenticated pass can create
     * the binding. The caller commits it together with existing pending
     * state, never replacing the vault or discarding original edits. */
    fun confirmReview(reviewed: Identity, live: Identity): SavedBinding? =
        if (reviewed.valid() && live.valid() && reviewed == live)
            SavedBinding(live.signer, live.account, live.local) else null

    /** Reconcile an uncertain preference only by exact observed bytes from
     * the same saved owner. A changed pass epoch is acceptable after restart,
     * but an altered signer/account/local identity or different value is not. */
    fun reconcilesPreference(saved:SavedBinding,live:Identity,receiptDigest:String,observedDigest:String?):Boolean =
        admit(saved,live)==Admission.Ready && canonical(receiptDigest) && receiptDigest==observedDigest

    enum class Pending { Ready, ReviewRequired, Uncertain }
    enum class Outcome {
        Applied, Rejected, Unavailable, TimedOutBeforeEffect, CancelledBeforeEffect,
        AccountChanged, OwnerChanged, Unknown, Internal
    }
    enum class Next { CommitAcknowledged, RetryAfterBackoff, Stop, ReviewOwner, ReconcileExact }

    /** Null means clear just the exact acknowledged pending item. A rebind
     * or successful unrelated operation must not clear uncertain writes. */
    data class Disposition(val pending: Pending?, val next: Next)

    fun canStartWrite(binding: Admission, pending: Pending) =
        binding == Admission.Ready && pending == Pending.Ready

    fun resolveWrite(outcome: Outcome, admitted: Identity, current: Identity?): Disposition {
        val same = admitted.valid() && current?.valid() == true && admitted == current
        fun retain(pending: Pending, next: Next) = Disposition(pending, next)
        return when {
            outcome == Outcome.Unknown || outcome == Outcome.Internal ->
                retain(Pending.Uncertain, Next.ReconcileExact)
            outcome == Outcome.Applied && !same ->
                retain(Pending.Uncertain, Next.ReconcileExact)
            outcome == Outcome.AccountChanged || outcome == Outcome.OwnerChanged || !same ->
                retain(Pending.ReviewRequired, Next.ReviewOwner)
            outcome == Outcome.Applied -> Disposition(null, Next.CommitAcknowledged)
            outcome == Outcome.Unavailable || outcome == Outcome.TimedOutBeforeEffect ->
                retain(Pending.Ready, Next.RetryAfterBackoff)
            else -> retain(Pending.Ready, Next.Stop)
        }
    }
}
