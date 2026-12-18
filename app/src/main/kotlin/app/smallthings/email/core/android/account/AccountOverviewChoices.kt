package app.smallthings.email.core.android.account

/** Identity changes only when this field changes or the account is replaced. */
class AccountOverviewChoice internal constructor(val value: String)

enum class AccountOverviewChoiceField {
    SHOW_PICTURES,
    REMOTE_SEARCH_LIMIT,
    ;

    private fun read(account: LegacyAccount): String = when (this) {
        SHOW_PICTURES -> account.showPictures.name
        REMOTE_SEARCH_LIMIT -> account.remoteSearchNumResults.toString()
    }

    fun update(account: LegacyAccount, value: String): LegacyAccount = when (this) {
        SHOW_PICTURES -> account.copy(showPictures = ShowPictures.valueOf(value))
        REMOTE_SEARCH_LIMIT -> account.copy(remoteSearchNumResults = value.toInt())
    }

    internal fun bind(account: LegacyAccount, previous: AccountOverviewChoice?): AccountOverviewChoice {
        val value = read(account)
        return previous?.takeIf { it.value == value } ?: AccountOverviewChoice(value)
    }
}

data class AccountOverviewChoices(
    val showPictures: AccountOverviewChoice,
    val remoteSearchLimit: AccountOverviewChoice,
) {
    operator fun get(field: AccountOverviewChoiceField): AccountOverviewChoice = when (field) {
        AccountOverviewChoiceField.SHOW_PICTURES -> showPictures
        AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT -> remoteSearchLimit
    }

    companion object {
        fun bind(account: LegacyAccount, previous: AccountOverviewChoices? = null) = AccountOverviewChoices(
            showPictures = AccountOverviewChoiceField.SHOW_PICTURES.bind(account, previous?.showPictures),
            remoteSearchLimit = AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT.bind(account, previous?.remoteSearchLimit),
        )
    }
}
