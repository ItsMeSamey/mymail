package app.smallthingz.bettermail

import kotlinx.coroutines.CompletableDeferred

/** One native Pending owner per process. No OAuth URL, account or token is stored here. */
internal class OAuthLeaseRegistry(private val clock: () -> Long, private val newId: () -> String) {
    class Lease internal constructor(val id: String, val deadline: Long) {
        internal val promoted = CompletableDeferred<Boolean>()
        internal var serviceRequested = false
        internal var foregroundPromoted = false
        internal var browserClaimed = false
        internal var cancelled = false
        internal var resultCommitted = false
    }
    private var current: Lease? = null
    @Synchronized fun admit(): Lease? {
        if (current != null) return null // previous native listener cleanup must finish
        return Lease(newId(), clock() + 180_000L).also { current = it }
    }
    @Synchronized fun active(lease: Lease): Boolean =
        current === lease && !lease.cancelled && clock() < lease.deadline
    @Synchronized fun owns(lease: Lease): Boolean = current === lease
    @Synchronized fun remaining(lease: Lease): Long =
        if (active(lease)) (lease.deadline - clock()).coerceAtLeast(0L) else 0L
    @Synchronized fun find(id: String): Lease? = current?.takeIf { it.id == id && active(it) }
    @Synchronized fun requestService(lease: Lease): Boolean {
        if (!active(lease) || lease.serviceRequested) return false
        lease.serviceRequested = true
        return true
    }
    @Synchronized fun promote(lease: Lease): Boolean {
        if (!active(lease) || !lease.serviceRequested) return false
        lease.foregroundPromoted = true
        return lease.promoted.complete(true)
    }
    @Synchronized fun claimBrowser(lease: Lease): Boolean {
        if (!active(lease) || !lease.foregroundPromoted || lease.browserClaimed) return false
        lease.browserClaimed = true
        return true
    }
    @Synchronized fun wasPromoted(lease: Lease): Boolean = current === lease && lease.foregroundPromoted
    /** Called immediately before authorized local credential commit. A late
     * user cancellation cannot undo credentials already admitted to storage. */
    @Synchronized fun commitResult(lease: Lease): Boolean {
        if (!active(lease) || lease.resultCommitted) return false
        lease.resultCommitted = true
        return true
    }
    @Synchronized fun isCommitted(lease: Lease): Boolean = current === lease && lease.resultCommitted
    @Synchronized fun cancel(lease: Lease): Boolean {
        if (current !== lease || lease.resultCommitted) return false
        lease.cancelled = true
        lease.promoted.complete(false)
        return true
    }
    @Synchronized fun release(lease: Lease): Boolean {
        if (current !== lease) return false
        current = null
        lease.promoted.complete(false)
        return true
    }
}

/** MailEngine.worker-only: remember an uncertain native poll before the
 * suspend boundary, until its response is consumed or context is replaced. */
internal class OAuthNativeReceipt {
    private var lease: OAuthLeaseRegistry.Lease? = null
    fun begin(owner: OAuthLeaseRegistry.Lease) { lease = owner }
    fun completed(owner: OAuthLeaseRegistry.Lease, installed: Boolean) {
        if (!installed && lease === owner) lease = null
    }
    fun owns(owner: OAuthLeaseRegistry.Lease) = lease === owner
    fun confirm(owner: OAuthLeaseRegistry.Lease) {
        if (lease === owner) lease = null
    }
    /** Called on the serialized worker in a non-cancellable boundary. A
     * failed persistence must leave the marker for exact native rollback. */
    fun persistAndConfirm(owner: OAuthLeaseRegistry.Lease, persist: () -> Unit) {
        check(lease === owner)
        persist()
        confirm(owner)
    }
    fun superseded() { lease = null }
}

/** Every onStartCommand delivery advances Android's stopSelf(startId)
 * contract, even an ignored stale intent. The lease owner stays separate. */
internal class OAuthServiceStarts {
    var latest: Int = -1
        private set
    private var firstOwned: Int = -1
    fun observe(startId: Int) { latest = startId }
    fun acquire(startId: Int) { observe(startId); firstOwned = startId }
    fun isLatest(startId: Int) = latest == startId
    fun timeoutStopId(startId: Int): Int? =
        latest.takeIf { firstOwned >= 0 && startId in firstOwned..latest }
    fun reset() { latest = -1; firstOwned = -1 }
}
