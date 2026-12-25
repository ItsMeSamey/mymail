package app.smallthingz.bettermail

// Focused pure-JVM synthetic fixture: compile this file with the production
// OAuthLeaseRegistry and existing coroutine API only. No Android service,
// account, token, listener, browser, network or device is invoked.
fun main() {
    var now = 100L
    var sequence = 0
    val leases = OAuthLeaseRegistry({ now }) { "fixture-${++sequence}" }
    val first = checkNotNull(leases.admit())
    check(leases.admit() == null)
    check(!leases.claimBrowser(first)) // must wait for actual promotion
    check(leases.requestService(first) && !leases.requestService(first))
    check(leases.promote(first))
    check(leases.claimBrowser(first) && !leases.claimBrowser(first))
    // A new Activity observing this same model/lease can neither request
    // another service nor relaunch browser after configuration recreation.
    check(leases.find(first.id) === first)
    check(!leases.requestService(first) && !leases.claimBrowser(first))
    check(leases.active(first) && leases.wasPromoted(first))
    check(leases.cancel(first) && !leases.active(first))
    check(leases.admit() == null && leases.find(first.id) == null) // native cleanup still owns slot
    check(leases.release(first))
    val second = checkNotNull(leases.admit())
    check(!leases.cancel(first) && !leases.release(first) && leases.active(second))
    check(leases.requestService(second))
    // Cancel while framework promotion is pending: late receipt cannot
    // launch browser or claim a subsequent lease.
    check(leases.cancel(second) && !leases.promote(second) && !leases.claimBrowser(second))
    check(leases.wasPromoted(second).not())
    check(leases.release(second))
    val third = checkNotNull(leases.admit())
    check(leases.requestService(third) && leases.promote(third))
    now = third.deadline
    check(!leases.active(third) && leases.remaining(third) == 0L)
    check(!leases.claimBrowser(third) && leases.admit() == null)
    check(leases.cancel(third) && leases.release(third))
    val fourth = checkNotNull(leases.admit())
    // A fresh process has no outstanding lease, without durable OAuth secrets.
    val restarted = OAuthLeaseRegistry({ now }) { "new-process" }
    check(restarted.find(fourth.id) == null)
    check(!restarted.promote(fourth) && !restarted.claimBrowser(fourth))
    println("OAUTH_FOREGROUND_LEASE_LIFECYCLE PASS")
    val native = OAuthNativeReceipt()
    native.begin(fourth) // worker enters native poll
    native.completed(fourth, installed = true) // Rust succeeds, Kotlin continuation canceled
    check(native.owns(fourth))
    check(leases.cancel(fourth) && leases.admit() == null)
    native.superseded() // exact serialized previous cache restore
    check(!native.owns(fourth) && leases.release(fourth))
    val fifth = checkNotNull(leases.admit())
    native.begin(fifth)
    native.completed(fifth, installed = false) // waiting or provider refusal
    check(!native.owns(fifth))
    native.begin(fifth)
    native.completed(fifth, installed = true)
    check(leases.requestService(fifth) && leases.promote(fifth) && leases.commitResult(fifth))
    check(!leases.cancel(fifth) && leases.isCommitted(fifth))
    // Failure after user admission but before vault commit must retain the
    // worker marker. A completed vault commit confirms in the same worker
    // turn before a canceled UI continuation can enter finally/rollback.
    var persisted = false
    check(runCatching { native.persistAndConfirm(fifth) { error("synthetic vault failure") } }.isFailure)
    check(native.owns(fifth) && !persisted)
    native.persistAndConfirm(fifth) { persisted = true }
    check(persisted && !native.owns(fifth) && leases.release(fifth))
    val sixth = checkNotNull(leases.admit())
    native.begin(sixth)
    native.confirm(fifth) // stale receipt not allowed to clear newer native owner
    check(native.owns(sixth))
    val starts = OAuthServiceStarts()
    starts.acquire(11)
    check(starts.isLatest(11))
    starts.observe(12) // ignored stale Intent still advances Android start ID
    check(starts.latest == 12 && !starts.isLatest(11) && starts.isLatest(12))
    check(starts.timeoutStopId(11) == 12) // timeout of same lease stops latest start
    starts.acquire(13)
    check(starts.timeoutStopId(11) == null) // old independent lease cannot retire replacement
    starts.reset()
    check(!starts.isLatest(12))
    println("OAUTH_CANCELED_NATIVE_RECEIPT_AND_STALE_START PASS")
}
