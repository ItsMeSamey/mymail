package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.settings.SettingsHome.Action.*

/** Each publication owns fresh rows. Dragging moves those same rows until the account store republishes. */
internal class SettingsHome(debug: Boolean, accounts: List<AccountId>, previous: SettingsHome? = null) {
    enum class Action {
        Theme, MessageList, Interactions, Storage, Debug, ConnectedApps, Accounts, Account, AddAccount,
        Backup, Export, Import, Search,
    }

    class Row(
        val action: Action,
        val account: Int = -1,
        val id: Long = action.ordinal.toLong(),
    ) {
        var first = false
            private set
        var last = false
            private set
        var up = false
            private set
        var down = false
            private set

        private val panel get() = action != Theme && action != Accounts && action != Backup && action != Search

        fun bindNeighbours(before: Row?, after: Row?) {
            first = panel && before?.panel != true
            last = panel && after?.panel != true
            up = action == Account && before?.action == Account
            down = action == Account && after?.action == Account
        }
    }

    val toolbarAction = Search
    private val stableIds: Map<AccountId, Long> = accountKeys(accounts, previous?.stableIds.orEmpty())
    private val rows = mutableListOf(Row(Theme), Row(MessageList), Row(Interactions), Row(Storage))
    private val firstAccount: Int
    val size get() = rows.size

    init {
        if (debug) rows.add(Row(Debug))
        rows.add(Row(ConnectedApps))
        rows.add(Row(Accounts))
        firstAccount = rows.size
        accounts.forEachIndexed { index, account ->
            rows.add(Row(Account, index, stableIds.getValue(account)))
        }
        rows.addAll(listOf(Row(AddAccount), Row(Backup), Row(Export), Row(Import)))
        rows.indices.forEach(::bindNeighbours)
    }

    private fun bindNeighbours(at: Int) = rows[at].bindNeighbours(rows.getOrNull(at - 1), rows.getOrNull(at + 1))

    fun row(position: Int) = rows[position]

    fun current(row: Row?, position: Int) = row != null && rows.getOrNull(position) === row

    fun move(row: Row, from: Int, to: Int): Boolean {
        if (!current(row, from) || row.action != Account || rows.getOrNull(to)?.action != Account) return false
        if (from != to) {
            rows.add(to, rows.removeAt(from))
            (minOf(from, to)..maxOf(from, to)).forEach(::bindNeighbours)
        }
        return true
    }

    fun destination(row: Row, at: Int, delta: Int): Int {
        if (!current(row, at) || row.action != Account) return -1
        val target = at + delta
        return if (rows.getOrNull(target)?.action == Account) target - firstAccount else -1
    }

    // Preserve surviving RecyclerView keys before resolving new collisions in signed UUID order.
    private fun accountKeys(accounts: List<AccountId>, previous: Map<AccountId, Long>): Map<AccountId, Long> {
        val keys = mutableMapOf<AccountId, Long>()
        val used = mutableSetOf<Long>()
        require(accounts.distinct().size == accounts.size) { "Duplicate account in settings" }
        accounts.forEach { account ->
            previous[account]?.let { key ->
                keys[account] = key
                used.add(key)
            }
        }
        val order = compareBy<AccountId> { it.value.toLongs { high, _ -> high } }
            .thenBy { it.value.toLongs { _, low -> low } }
        for (account in accounts.sortedWith(order)) {
            if (account in keys) continue
            var seed = account.value.toLongs { high, low -> high.rotateLeft(23) xor low }
            while (true) {
                val key = (seed and 0x3fff_ffff_ffff_ffffL) or 0x4000_0000_0000_0000L
                if (used.add(key)) {
                    keys[account] = key
                    break
                }
                seed++
            }
        }
        return keys
    }
}
