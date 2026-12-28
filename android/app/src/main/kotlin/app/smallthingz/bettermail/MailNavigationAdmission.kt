package app.smallthingz.bettermail

/** Main-thread, one not-yet-started user navigation. Accepted network mutations are never queued here. */
internal class LatestMailNavigation<T> {
    private var pending: T? = null
    val hasPending: Boolean get() = pending != null
    fun offer(next: T): Boolean {
        val replaced = pending != null
        pending = next
        return replaced
    }
    fun take(): T? = pending.also { pending = null }
}

/** Snapshot fallback is reference equality, not an unverified account/folder guess. */
internal data class MailNavigationScope(
    val routeEpoch: Long, val owner: Pair<String, String>?, val unified: Boolean,
    val folderKey: String?, val pageNumber: Long?, val snapshot: Any,
) {
    fun sameMailbox(other: MailNavigationScope): Boolean =
        routeEpoch == other.routeEpoch && unified == other.unified &&
            (if (unified) true else if (owner != null) owner == other.owner else snapshot === other.snapshot)
    fun sameFolder(other: MailNavigationScope): Boolean = sameMailbox(other) && folderKey == other.folderKey &&
        (unified || folderKey != null || snapshot === other.snapshot)
    fun samePage(other: MailNavigationScope): Boolean = sameFolder(other) &&
        (if (pageNumber != null) pageNumber == other.pageNumber else snapshot === other.snapshot)
}

/** All participating accounts must supply a scalar count; no partial sum/overflow displayed as exact. */
internal fun exactMailCountSum(values: List<Long?>): Long? {
    if (values.isEmpty()) return null
    var sum = 0L
    for (value in values) {
        if (value == null || value < 0 || value > Long.MAX_VALUE - sum) return null
        sum += value
    }
    return sum
}

internal fun sameMailReaderEpoch(admittedRoute: Long, currentRoute: Long, admittedReader: Long, currentReader: Long): Boolean =
    admittedRoute == currentRoute && admittedReader == currentReader

/** A known local mutation invalidates exactly its owner's last server count.
 * Cached/passive receipts cannot make it authoritative again. The next
 * explicit live STATUS observation must be strictly newer than the last one.
 * A failed/uncertain operation remains invalidated to avoid guessed counts. */
internal class MailCountFreshness<K> {
    private val invalidated = mutableMapOf<K, Long>()
    fun invalidate(owner: K, observed: Long?) {
        invalidated[owner] = maxOf(invalidated[owner] ?: 0L, observed ?: 0L)
    }
    fun admit(owner: K, observed: Long, freshLive: Boolean): Boolean {
        val after = invalidated[owner] ?: return true
        if (!freshLive || observed <= after) return false
        invalidated.remove(owner)
        return true
    }
    fun retainOwners(owners: Set<K>) { invalidated.keys.retainAll(owners) }
}

/** A transient host-owned source→target receipt for explicit, successful
 * same-page refresh. Weak pointers never retain a previous mail payload.
 * Hosted projection independently verifies raw owner/folder/page and keys. */
internal class MailRefreshSelectionReceipt<T : Any> {
    private var from: java.lang.ref.WeakReference<T>? = null
    private var to: java.lang.ref.WeakReference<T>? = null
    private var route = -1L
    fun record(explicitMailboxRefresh: Boolean, live: Boolean, readerUnchanged: Boolean,
        source: T, target: T, current: T, before: MailNavigationScope, after: MailNavigationScope) {
        from = null; to = null; route = -1L
        if (!explicitMailboxRefresh || !live || !readerUnchanged || source !== current || target === source ||
            before.snapshot !== source || after.snapshot !== target || before.unified || after.unified ||
            before.owner == null || before.folderKey == null || before.pageNumber == null ||
            !before.samePage(after)) return
        from = java.lang.ref.WeakReference(source)
        to = java.lang.ref.WeakReference(target)
        route = after.routeEpoch
    }
    fun origin(target: T, current: T, currentRoute: Long): T? =
        from?.get()?.takeIf { target === current && to?.get() === target && route == currentRoute }
}

/** Only a successful flag response for the exact admitted visible original row
 * may carry forward the host-retained presentation/source receipt. Index alone
 * cannot prove a mailbox, folder or message identity. */
internal fun retainFlagReader(
    source:MailNavigationScope,target:MailNavigationScope,current:Any,readerUnchanged:Boolean,
    selectedKey:String?,requestedKey:String?,replyKey:String?,
):Boolean = readerUnchanged && source.snapshot===current && source.snapshot!==target.snapshot &&
    !source.unified && !target.unified && source.owner!=null && source.folderKey!=null &&
    source.sameFolder(target) && selectedKey!=null && selectedKey.isNotEmpty() &&
    selectedKey==requestedKey && selectedKey==replyKey

/** Native flag receipt must prove the exact original still exists in Files.
 * Never copy source/attachment handles from a merely matching row. */
internal fun sameRetainedFlagOriginal(
    oldId:Long?,oldBytes:Long?,nativeId:Long?,nativeBytes:Long?,requestKey:String?,nativeKey:String?
):Boolean = oldId!=null && oldId>0 && oldId==nativeId &&
    oldBytes!=null && oldBytes in 1L..(32L*1024*1024) && oldBytes==nativeBytes &&
    !requestKey.isNullOrEmpty() && requestKey==nativeKey
