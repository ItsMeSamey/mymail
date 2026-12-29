package app.smallthingz.bettermail

/** Elapsed time keeps a clock change from starving a mailbox. Zero means manual. */
internal class MailRefreshSchedule {
    private var periods = emptyMap<Pair<String, String>, Int>()
    private val last = mutableMapOf<Pair<String, String>, Long>()

    fun configure(minutes: Map<Pair<String, String>, Int>) {
        periods = minutes.filterValues { it > 0 }
        last.keys.retainAll(periods.keys)
    }

    fun checked(owner: Pair<String, String>, now: Long) { last[owner] = now }

    fun due(now: Long) = periods.filter { (id, interval) ->
        last[id]?.let { now - it >= interval * 60_000L } ?: true
    }.keys
}
