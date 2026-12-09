package app.smallthings.email.legacy.activity

import android.os.Bundle
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.AdapterView.OnItemClickListener
import android.widget.ArrayAdapter
import android.widget.ListView
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSurfaceMaterial
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.android.R
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.search.legacy.SearchAccount
import org.koin.android.ext.android.inject

/**
 * Activity displaying the list of accounts.
 *
 * Classes extending this abstract class have to provide an [.onAccountSelected]
 * method to perform an action when an account is selected.
 */
abstract class AccountList : BaseActivity(), OnItemClickListener {

    private lateinit var accountsView: ListView
    private val coreResourceProvider: CoreResourceProvider by inject()

    private val accountManager: LegacyAccountManager by inject()

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        setLayout(R.layout.account_list)

        accountsView = findViewById(android.R.id.list)
        accountsView.apply {
            emptyView = this@AccountList.findViewById(android.R.id.empty)
            onItemClickListener = this@AccountList
            itemsCanFocus = false
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                loadAccounts()
            }
        }
    }

    override fun onItemClick(parent: AdapterView<*>, view: View, position: Int, id: Long) {
        val account = parent.getItemAtPosition(position) ?: return
        onAccountSelected(account)
    }

    /**
     * Load accounts in a background thread and populate the list view with the results on main thread.
     */
    private suspend fun loadAccounts() {
        val accounts = withContext(Dispatchers.IO) {
            accountManager.findAll().filter { it.isFinishedSetup }
        }

        populateListView(accounts)
    }

    /**
     * Create a new [AccountsAdapter] instance and assign it to the [android.widget.ListView].
     *
     * @param realAccounts
     * An array of accounts to display.
     */
    private fun populateListView(realAccounts: List<LegacyAccount>) {
        val accounts: MutableList<Any> = ArrayList()

        if (realAccounts.isNotEmpty()) {
            val unifiedInboxAccount = SearchAccount.createUnifiedInboxSearch(
                title = coreResourceProvider.unifiedInboxTitle(),
                detail = coreResourceProvider.unifiedInboxDetail(),
            )
            accounts.add(unifiedInboxAccount)
        }

        accounts.addAll(realAccounts)

        findViewById<View>(R.id.account_picker_progress).visibility = View.GONE
        findViewById<View>(R.id.account_picker_empty).visibility = if (accounts.isEmpty()) View.VISIBLE else View.GONE
        accountsView.apply {
            adapter = AccountsAdapter(accounts)
            invalidate()
        }
    }

    /**
     * This method will be called when an account was selected.
     *
     * @param account
     * The account the user selected.
     */
    protected abstract fun onAccountSelected(account: Any)

    internal inner class AccountsAdapter(accounts: List<Any?>) : ArrayAdapter<Any?>(
        this@AccountList,
        0,
        accounts,
    ) {
        private val dark = this@AccountList.nativeThemeIsDark()
        private val fallbackColor = this@AccountList.nativeSemanticPalette(dark).onSurfaceVariant
        private val borderColor = NativeSurfaceMaterial.color(this@AccountList, dark, NativeSurfaceMaterial.DIVIDER)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val account = getItem(position)
            val view = convertView ?: layoutInflater.inflate(R.layout.accounts_item, parent, false)

            val holder = (view.tag as? AccountViewHolder) ?: AccountViewHolder(view).apply {
                view.tag = this
            }

            if (account is SearchAccount) {
                bindSearchAccount(account, holder)
            } else if (account is LegacyAccount) {
                bindAccount(account, holder)
            } else {
                error("Unknown account type: $account")
            }

            holder.swatch.setColor(if (account is LegacyAccount) account.profile.color else fallbackColor)
            holder.swatch.setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1), borderColor)

            return view
        }

        private fun bindSearchAccount(account: SearchAccount, holder: AccountViewHolder) {
            val accountName = account.name
            if (accountName.isNotEmpty()) {
                holder.description.text = accountName
                holder.email.text = account.email
                holder.email.visibility = View.VISIBLE
            } else {
                holder.description.text = account.email
                holder.email.visibility = View.GONE
            }
        }

        private fun bindAccount(account: LegacyAccount, holder: AccountViewHolder) {
            val accountName = account.name
            if (!accountName.isNullOrEmpty()) {
                holder.description.text = accountName
                holder.email.text = account.email
                holder.email.visibility = View.VISIBLE
            } else {
                holder.description.text = account.email
                holder.email.visibility = View.GONE
            }
        }

        internal inner class AccountViewHolder(view: View) {
            var description: TextView = view.findViewById(R.id.description)
            var email: TextView = view.findViewById(R.id.email)
            val swatch = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            init { view.findViewById<View>(R.id.chip).background = swatch }
        }
    }
}
