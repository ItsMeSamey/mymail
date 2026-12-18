package app.smallthings.email.feature.search.sql

import app.smallthings.email.feature.account.AccountId

/** Native SQL and its bound arguments for one account and one cursor projection. */
class MessageRowsQuery private constructor(
    internal val accountId: AccountId,
    internal val grouped: Boolean,
    internal val sql: String,
    internal val arguments: Array<String>,
    internal val visibleLimit: Int? = null,
) {
    // Apply after the account cache filters transiently hidden messages, not as SQL LIMIT.
    internal fun limitVisibleRows(limit: Int): MessageRowsQuery {
        require(limit > 0)
        return MessageRowsQuery(accountId, grouped, sql, arguments, limit)
    }
    internal companion object {
        fun fromTape(
            accountId: AccountId, grouped: Boolean, order: String, tape: String, arguments: ArrayList<String>,
        ): MessageRowsQuery {
            val sql = LocalQuery.boundStatement(if (grouped) 48 else 47, tape, order, arguments)
            return MessageRowsQuery(accountId, grouped, sql, arguments.toTypedArray())
        }

        fun forThread(accountId: AccountId, root: Long, order: String): MessageRowsQuery =
            fromTape(accountId, false, order, "11threads.root\u0000", arrayListOf(root.toString()))

        /** Raw, trusted predicates used by existing direct MessageStore clients. */
        fun fromPredicate(
            accountId: AccountId, grouped: Boolean, order: String, where: String, arguments: Array<String>,
        ): MessageRowsQuery = MessageRowsQuery(
            accountId, grouped, LocalQuery.statement(if (grouped) 4 else 3, where, order), arguments,
        )
    }
}
