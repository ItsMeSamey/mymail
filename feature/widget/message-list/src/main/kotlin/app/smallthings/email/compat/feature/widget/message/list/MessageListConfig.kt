package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

internal data class MessageListConfig(
    val search: LocalMessageSearch,
    val showingThreadedList: Boolean,
    val sortType: SortType,
    val sortAscending: Boolean,
    val sortDateAscending: Boolean,
)
