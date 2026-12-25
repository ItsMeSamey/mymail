package app.smallthingz.bettermail

// Standalone pure Kotlin fixture: compile this with the exact production
// MailNavigationAdmission.kt only; no Android runtime, account, data or network.
fun main() {
    val queue = LatestMailNavigation<String>()
    check(!queue.offer("folder A")); check(queue.offer("folder B"))
    check(queue.take() == "folder B" && queue.take() == null)
    val first = Any(); val refreshed = Any()
    val alice = "host.example" to "alice"
    val bob = "host.example" to "bob"
    val old = MailNavigationScope(2, alice, false, "INBOX", 1, first)
    val same = old.copy(snapshot = refreshed)
    check(old.samePage(same)) // accepted refresh can replace object, same authenticated mailbox/page
    check(old.sameMailbox(same.copy(folderKey = "Archive")))
    check(!old.sameFolder(same.copy(folderKey = "Archive")))
    check(!old.samePage(same.copy(pageNumber = 2)))
    check(!old.sameMailbox(same.copy(owner = bob)))
    check(!old.sameMailbox(same.copy(routeEpoch = 3)))
    check(!old.sameMailbox(same.copy(unified = true)))
    val missingOwner = old.copy(owner = null)
    check(missingOwner.samePage(missingOwner.copy()))
    check(!missingOwner.sameMailbox(missingOwner.copy(snapshot = refreshed)))
    val unknownPage = old.copy(pageNumber = null)
    check(!unknownPage.samePage(unknownPage.copy(snapshot = refreshed)))
    val unified = old.copy(owner = null, unified = true, folderKey = null, pageNumber = null)
    check(unified.sameFolder(unified.copy(snapshot = refreshed)))
    check(!unified.sameMailbox(unified.copy(routeEpoch = 4)))
    check(sameMailReaderEpoch(1, 1, 2, 2))
    check(!sameMailReaderEpoch(1, 2, 2, 2))
    check(!sameMailReaderEpoch(1, 1, 2, 3))
    check(exactMailCountSum(listOf(79L, 400L)) == 479L)
    check(exactMailCountSum(listOf(0L, 0L)) == 0L)
    check(exactMailCountSum(listOf(1L, null)) == null)
    check(exactMailCountSum(listOf(Long.MAX_VALUE, 1L)) == null)
    check(exactMailCountSum(emptyList()) == null)
    val freshness = MailCountFreshness<Pair<String, String>>()
    check(freshness.admit(alice, 100, true))
    check(freshness.admit(bob, 101, true))
    freshness.invalidate(alice, 100)
    check(!freshness.admit(alice, 100, false)) // mutation reply and cached inbox
    check(!freshness.admit(alice, 101, false)) // later cached snapshot not a new live check
    check(freshness.admit(bob, 102, true)) // switching to B doesn't affect B
    check(!freshness.admit(alice, 99, true))
    check(!freshness.admit(alice, 100, true)) // exact same observation cannot clear fence
    freshness.invalidate(alice, null) // another uncertain attempt preserves floor
    check(freshness.admit(alice, 103, true))
    freshness.invalidate(alice, 103)
    freshness.retainOwners(setOf(bob))
    check(freshness.admit(alice, 1, false)) // forgotten owner cannot retain stale fence
    println("MAIL_ACCOUNT_COUNT_FRESHNESS_PASS owner-specific mutation/uncertainty and exact newer live receipt")
    println("MAIL_NAVIGATION_ADMISSION_PASS latest-only, owner/folder/page/route and unknown-identity fences")
}
