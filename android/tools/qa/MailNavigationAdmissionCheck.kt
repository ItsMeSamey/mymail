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
    println("MAIL_NAVIGATION_ADMISSION_PASS latest-only, owner/folder/page/route and unknown-identity fences")
}
