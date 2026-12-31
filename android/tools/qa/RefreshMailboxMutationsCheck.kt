package app.smallthingz.bettermail

fun main() {
    val a = "mail.example.invalid" to "a@example.invalid"
    val b = "mail.example.invalid" to "b@example.invalid"
    val before = Any(); val after = Any(); val later = Any()
    val source = MailNavigationScope(10, a, false, "inbox", 1, before)
    val refreshed = source.copy(snapshot = after)
    val current = refreshed.copy(snapshot = later)
    val queue = RefreshMailboxMutations(limit = 2)
    val flag = QueuedMailboxMutation(RefreshMutation.STAR, listOf("uidvalidity-10:7"), null)
    val delete = QueuedMailboxMutation(RefreshMutation.TRASH, listOf("uidvalidity-10:8"), null)
    val move = QueuedMailboxMutation(RefreshMutation.MOVE, listOf("uidvalidity-10:7"), "archive")
    check(queue.offer(source, 4, flag))
    check(queue.offer(source, 4, delete))
    check(!queue.offer(source, 4, move))
    check(queue.take() == null)
    check(!queue.mayDrain(refreshed, 4, true))
    check(queue.authorize(refreshed, before, 4, true))
    check(queue.mayDrain(refreshed, 4, true))
    check(queue.take() == flag)
    check(queue.mayDrain(current, 4, true))
    check(queue.take() == delete && queue.isEmpty)
    check(!queue.mayDrain(current, 4, true))
    check(flag.resolve(listOf("uidvalidity-10:7"), emptyList()) == QueuedMailboxMutation.NO_TARGET)
    check(flag.resolve(listOf("uidvalidity-11:7"), emptyList()) == null) // UIDVALIDITY changed
    check(flag.resolve(listOf("uidvalidity-10:7","uidvalidity-10:7"), emptyList()) == null)
    check(delete.resolve(listOf("uidvalidity-10:7"), emptyList()) == null) // message disappeared
    check(delete.resolve(listOf("uidvalidity-10:8"), emptyList(), trashAvailable=false) == null)
    check(delete.resolve(listOf("uidvalidity-10:8"), emptyList(), trashAvailable=true) == QueuedMailboxMutation.NO_TARGET)
    check(move.resolve(listOf("uidvalidity-10:7"), listOf("inbox","archive")) == 1)
    check(move.resolve(listOf("uidvalidity-10:7"), listOf("archive","inbox")) == 0)
    check(move.resolve(listOf("uidvalidity-10:7"), listOf("inbox","other")) == null)
    check(move.resolve(listOf("uidvalidity-10:7"), listOf("archive","archive")) == null)
    check(move.copy(keys=listOf("uidvalidity-10:7","uidvalidity-10:7")).resolve(listOf("uidvalidity-10:7"), listOf("archive")) == null)
    check(flag.copy(targetKey="archive").resolve(listOf("uidvalidity-10:7"), listOf("archive")) == null)
    val batch = move.copy(keys = List(500) { "key:$it" })
    val rows = object : AbstractList<String?>() {
        var reads = 0
        override val size = 3000
        override fun get(index: Int): String {
            reads++
            return "key:${size - index - 1}"
        }
    }
    check(batch.resolve(rows, listOf(null, "archive")) == 1 && rows.reads == rows.size)
    check(batch.resolve(batch.keys + "key:0", listOf("archive")) == null)
    check(batch.resolve(batch.keys.drop(1) + "unrelated", listOf("archive")) == null)
    check(batch.resolve(batch.keys + listOf(null, "other", "other"), listOf("archive")) == 0)
    check(batch.copy(keys = listOf("a", "a")).resolve(listOf("a", "b"), listOf("archive")) == null)
    check(RefreshMutation.parse("connect") == null && RefreshMutation.parse("submit") == null)
    fun refused(target: MailNavigationScope, origin: Any?, readerEpoch: Long, live: Boolean) {
        check(queue.offer(source, 4, move))
        check(!queue.authorize(target, origin, readerEpoch, live))
        check(queue.isEmpty && queue.take() == null)
    }
    refused(refreshed, null, 4, true) // failed refresh/no exact published receipt
    refused(refreshed, Any(), 4, true) // unrelated prior receipt
    refused(refreshed, before, 4, false) // cached/unknown native
    refused(refreshed.copy(owner=b), before, 4, true)
    refused(refreshed.copy(folderKey="sent"), before, 4, true)
    refused(refreshed.copy(pageNumber=2), before, 4, true)
    refused(refreshed.copy(routeEpoch=11), before, 4, true)
    refused(refreshed, before, 5, true)
    check(!queue.offer(source.copy(unified=true),4,flag))
    check(!queue.offer(source.copy(owner=null),4,flag))
    check(queue.offer(source,4,flag))
    check(!queue.offer(source.copy(snapshot=Any()),4,delete))
    check(!queue.offer(source.copy(owner=b),4,delete))
    check(queue.authorize(refreshed,before,4,true))
    check(!queue.mayDrain(current.copy(owner=b),4,true))
    queue.clear()
    check(queue.isEmpty)
    // Later selection changes cannot expand or replace a confirmed intent.
    val selected = mutableListOf("uidvalidity-10:7")
    check(queue.offer(source,4,flag.copy(keys=selected)))
    selected.clear(); selected.add("uidvalidity-10:8")
    check(queue.authorize(refreshed,before,4,true))
    check(queue.take()?.keys == listOf("uidvalidity-10:7"))
    // Existing latest-nav state is explicit, allowing admission to refuse
    // an obsolete outgoing mailbox while its newer navigation waits.
    val nav = LatestMailNavigation<String>()
    check(!nav.hasPending)
    check(!nav.offer("other account") && nav.hasPending)
    check(nav.take()=="other account" && !nav.hasPending)
    check(queue.offer(source,4,delete))
    queue.clear() // new navigation supersedes not-yet-dispatched intent
    check(queue.isEmpty && !queue.authorize(refreshed,before,4,true))
    println("REFRESH_MAILBOX_MUTATIONS_PASS bounded FIFO, explicit stable keys and target rebinding, live exact refresh/owner/UIDVALIDITY fences")
}
