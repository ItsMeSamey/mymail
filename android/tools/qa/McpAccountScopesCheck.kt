package app.smallthingz.bettermail.mcp

/** Synthetic enrollment identities only: no Android account vault, tokens or real mailbox. */
internal object McpAccountScopesCheck {
    private val first = checkNotNull(McpAccountScopes.owner("imap.ONE.invalid", "first@example.invalid"))
    private val second = checkNotNull(McpAccountScopes.owner("imap.two.invalid", "second@example.invalid"))
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString(16).padStart(12, '0')
    private fun row(owner: McpAccountScopes.Owner?, scope: String? = null, pending: Boolean = false) =
        McpAccountScopes.Entry(owner, pending, scope)
    private fun assigned(previous: List<McpAccountScopes.Entry>, next: List<McpAccountScopes.Entry>,
                         rotate: McpAccountScopes.Owner? = null, startAt: Int = 10): List<String?> {
        var n = startAt
        return McpAccountScopes.assign(previous, next, rotate) { id(n++) }
    }
    @JvmStatic fun main(args: Array<String>) {
        check(args.isEmpty())
        val initial = listOf(row(first), row(second), row(null), row(second, pending = true))
        check(assigned(initial, initial) == listOf(id(10), id(11), null, null))
        val saved = listOf(row(first, id(10)), row(second, id(11)))
        // Two accounts have independent, stable IDs; token refresh/reorder can
        // replace native JSON and supply no scope metadata.
        check(assigned(saved, listOf(row(second), row(first))) == listOf(id(11), id(10)))
        // Peer/native-supplied account ID cannot adopt another account's grant.
        check(assigned(saved, listOf(row(first, id(11)), row(second, id(10)))) == listOf(id(10), id(11)))
        // Explicit successful sign-in or local forget invalidates only the affected account.
        check(assigned(saved, listOf(row(first), row(second)), first, 20) == listOf(id(20), id(11)))
        val afterForget = listOf(row(second, id(11)))
        check(assigned(saved, afterForget, startAt = 20) == listOf(id(11)))
        check(assigned(afterForget, listOf(row(first, id(10)), row(second)), startAt = 21) == listOf(id(21), id(11)))
        // Pending aliases and duplicate normalized owners are not selectable.
        check(assigned(saved, listOf(row(first, pending = true), row(second)), startAt = 20) == listOf(null, id(11)))
        val equivalent = checkNotNull(McpAccountScopes.owner("IMAP.ONE.INVALID", "first@example.invalid"))
        check(equivalent == first)
        check(assigned(saved, listOf(row(first), row(equivalent), row(second)), startAt = 20) == listOf(null, null, id(11)))
        // Malformed legacy metadata, repeated existing IDs or a generated collision fail closed.
        check(assigned(listOf(row(first, "bad"), row(second, id(11))), listOf(row(first), row(second)), startAt = 20) ==
            listOf(id(20), id(11)))
        check(assigned(listOf(row(first, id(10)), row(second, id(10))), listOf(row(first), row(second)), startAt = 20) ==
            listOf(id(20), id(21)))
        check(runCatching { assigned(saved, listOf(row(first), row(second)), first, 10) }.isFailure)
        check(runCatching { McpAccountScopes.assign(emptyList(), listOf(row(first), row(second))) { id(20) } }.isFailure)
        // Existing account grant is an exact subset, not a wildcard for future accounts.
        val approved = setOf(id(10))
        val third = checkNotNull(McpAccountScopes.owner("imap.three.invalid", "third@example.invalid"))
        val later = listOf(row(first), row(second), row(third))
        val current = assigned(saved, later, startAt = 30).filterNotNull()
        check(current == listOf(id(10), id(11), id(30)))
        check(McpAccountScopes.selected(current, { it }, approved::contains) == listOf(id(10)))
        val replacement = assigned(saved, later, first, 31).filterNotNull()
        check(McpAccountScopes.selected(replacement, { it }, approved::contains).isEmpty())
        // Actual durable ledger transition: blocked remains blocked even if
        // old credentials are still present, or cold consent resumes mid-forget.
        fun key(owner: McpAccountScopes.Owner) = owner.host + "/" + owner.user
        fun ledger(previous: Map<String, String>, current: List<McpAccountScopes.Entry>,
                   rotate: McpAccountScopes.Owner? = null, startAt: Int = 40): McpAccountScopes.Ledger {
            var n = startAt
            return McpAccountScopes.reconcile(previous, current, rotate, ::key) { id(n++) }
        }
        val both = ledger(emptyMap(), listOf(row(first), row(second)))
        check(both.ids == listOf(id(40), id(41)))
        val blocked = McpAccountScopes.retire(both.slots, key(first))
        val duringForget = ledger(blocked, listOf(row(first), row(second)), startAt = 42)
        check(duringForget.ids == listOf(null, id(41)) && duringForget.slots == blocked)
        val coldAgain = ledger(duringForget.slots, listOf(row(first), row(second)), startAt = 43)
        check(coldAgain.ids == duringForget.ids && coldAgain.slots == blocked)
        val removed = ledger(coldAgain.slots, listOf(row(second)), startAt = 44)
        check(removed.ids == listOf(id(41)) && !removed.slots.containsKey(key(first)))
        val readded = ledger(removed.slots, listOf(row(first), row(second), row(third)), startAt = 45)
        check(readded.ids == listOf(id(45), id(41), id(46)))
        check(McpAccountScopes.selected(readded.ids.filterNotNull(), { it }) { it == id(40) }.isEmpty())
        val relogin = ledger(blocked, listOf(row(first), row(second)), first, 47)
        check(relogin.ids == listOf(id(47), id(41)))
        val pending = ledger(both.slots, listOf(row(first, pending = true), row(second)), startAt = 48)
        check(pending.ids == listOf(null, id(41)))
        check(ledger(pending.slots, listOf(row(first), row(second)), startAt = 49).ids == listOf(null, id(41)))
        check(runCatching { ledger(both.slots, listOf(row(first), row(second)), first, 40) }.isFailure)
        check(McpAccountScopes.owner("imap.invalid\u0000bad", "name") == null)
        val corrupted = mapOf(key(first) to id(40), key(second) to id(40))
        check(ledger(corrupted, listOf(row(first)), startAt = 50).ids == listOf(id(50)))
        println("MCP account enrollment: legacy migration, two independent scopes, reorder, rotation, removal and collision checks passed")
    }
}
