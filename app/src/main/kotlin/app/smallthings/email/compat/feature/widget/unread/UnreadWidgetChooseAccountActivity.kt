package app.smallthings.email.compat.feature.widget.unread

import app.smallthings.email.android.R

import android.content.Intent
import android.os.Bundle
import app.smallthings.email.legacy.activity.AccountList
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.search.legacy.SearchAccount

class UnreadWidgetChooseAccountActivity : AccountList() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.unread_widget_choose_account_title)
    }

    override fun onAccountSelected(account: Any) {
        val accountUuid = when (account) {
            is SearchAccount -> account.id.toString()
            is LegacyAccount -> account.id.toString()
            else -> error("Unknown account type: $account")
        }

        val intent = Intent().apply {
            putExtra(EXTRA_ACCOUNT_UUID, accountUuid)
        }
        setResult(RESULT_OK, intent)
        finish()
    }

    companion object {
        const val EXTRA_ACCOUNT_UUID: String = "app.smallthings.email.legacy.ChooseAccount_account_uuid"
    }
}
