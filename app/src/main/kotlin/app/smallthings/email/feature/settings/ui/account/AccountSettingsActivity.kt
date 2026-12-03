package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.legacy.ui.managefolders.ManageFoldersFragment
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback
import androidx.preference.PreferenceScreen
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransaction
import app.smallthings.email.legacy.ui.base.extensions.fragmentTransactionWithBackStack
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.logging.Log
import org.koin.androidx.viewmodel.ext.android.viewModel

private const val TAG = "AccountSettingsActivity"

class AccountSettingsActivity : BaseActivity(), OnPreferenceStartScreenCallback {
    private val accountViewModel: AccountSettingsViewModel by viewModel()
    private lateinit var accountId: AccountId
    private var startScreenKey: String? = null
    private var fragmentAdded = false
    private var sectionPushPending = false

    private lateinit var accountSpinner: AccountSelectionSpinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_account_settings)

        accountSpinner = findViewById(R.id.accountSpinner)

        if (!decodeArguments()) {
            Log.d(TAG, "Invalid arguments")
            finish()
            return
        }

        supportFragmentManager.addOnBackStackChangedListener { sectionPushPending = false }
        initializeActionBar()
        accountSpinner.setTitle(title)
        loadAccount()
    }

    override fun onStart() {
        super.onStart()
        if (::accountSpinner.isInitialized) accountSpinner.setHostStarted(true)
    }

    override fun onStop() {
        if (::accountSpinner.isInitialized) accountSpinner.setHostStarted(false)
        super.onStop()
    }

    override fun onDestroy() {
        if (::accountSpinner.isInitialized) accountSpinner.close()
        super.onDestroy()
    }

    private fun initializeActionBar() {
        val actionBar = supportActionBar ?: throw RuntimeException("getSupportActionBar() == null")
        actionBar.setDisplayHomeAsUpEnabled(true)
        actionBar.setDisplayShowTitleEnabled(false)

        findViewById<NativeMailToolbar>(R.id.toolbar).setHeadingView(accountSpinner)
        accountSpinner.onAccountSelected = { selectedId ->
            onAccountSelected(selectedAccountUuid = selectedId.toString())
        }

        accountViewModel.accounts.observeNotNull(this) { accounts ->
            accountSpinner.setAccounts(accounts)
        }
    }

    private fun onAccountSelected(selectedAccountUuid: String) {
        if (selectedAccountUuid != accountId.toString() && !isFinishing) {
            start(this, selectedAccountUuid)
            finish()
        }
    }

    private fun decodeArguments(): Boolean {
        accountId = intent.getStringExtra(ARG_ACCOUNT_UUID)
            ?.let { AccountIdFactory.of(it) } ?: return false
        startScreenKey = intent.getStringExtra(ARG_START_SCREEN_KEY)
        return true
    }

    private fun loadAccount() {
        val accountData = accountViewModel.getAccount(accountId)
        accountData.value?.let { account ->
            accountSpinner.selection = account
            addAccountSettingsFragment()
        }
        accountData.observe(this) { account ->
            if (account == null) {
                Log.w(TAG, "Account with ID %s not found", accountId)
                finish()
                return@observe
            }

            accountSpinner.selection = account
            addAccountSettingsFragment()
        }
    }

    private fun addAccountSettingsFragment() {
        val needToAddFragment = supportFragmentManager.findFragmentById(R.id.accountSettingsContainer) == null
        if (needToAddFragment && !fragmentAdded) {
            fragmentAdded = true
            fragmentTransaction {
                add(
                    R.id.accountSettingsContainer,
                    createSettingsScreen(startScreenKey),
                )
            }
        }
    }

    private fun createSettingsScreen(key: String?): AccountSettingsFragment =
        if (key == AccountSettingsFragment.PREFERENCE_FOLDERS) {
            ManageFoldersFragment().apply {
                arguments = Bundle().apply { putString(ManageFoldersFragment.EXTRA_ACCOUNT, accountId.toString()) }
            }
        } else {
            AccountSettingsFragment.create(accountId.toString(), key)
        }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    override fun onPreferenceStartScreen(
        caller: PreferenceFragmentCompat,
        preferenceScreen: PreferenceScreen,
    ): Boolean {
        showSettingsScreen(caller, preferenceScreen.key)
        return true
    }

    internal fun showSettingsScreen(caller: PreferenceFragmentCompat, key: String) {
        val manager = supportFragmentManager
        if (sectionPushPending || manager.isStateSaved || !caller.isResumed || caller.isHidden ||
            manager.findFragmentById(R.id.accountSettingsContainer) !== caller
        ) return

        sectionPushPending = true
        fragmentTransactionWithBackStack {
            setReorderingAllowed(true)
            if (caller.preferenceScreen.key == AccountSettingsFragment.PREFERENCE_MAIN) {
                // Keep the actual overview holders and scroll position for Back. Only the foreground
                // section may own its menu, open an editor or handle input.
                hide(caller)
                setMaxLifecycle(caller, Lifecycle.State.STARTED)
            } else {
                remove(caller)
            }
            add(R.id.accountSettingsContainer, createSettingsScreen(key))
        }
    }

    override fun setTitle(title: CharSequence) {
        super.setTitle(title)
        if (::accountSpinner.isInitialized) accountSpinner.setTitle(title)
    }

    companion object {
        private const val ARG_ACCOUNT_UUID = "accountUuid"
        private const val ARG_START_SCREEN_KEY = "startScreen"

        @JvmStatic
        @JvmOverloads
        fun start(context: Context, accountUuid: String, startScreenKey: String? = null) {
            context.startActivity(getIntent(context, accountUuid, startScreenKey))
        }

        internal fun getIntent(context: Context, accountUuid: String, startScreenKey: String? = null): Intent {
            return Intent(context, AccountSettingsActivity::class.java).apply {
                putExtra(ARG_ACCOUNT_UUID, accountUuid)
                startScreenKey?.let { putExtra(ARG_START_SCREEN_KEY, it) }
            }
        }

        @JvmStatic
        fun startCryptoSettings(context: Context, accountUuid: String) {
            start(context, accountUuid, AccountSettingsFragment.PREFERENCE_OPENPGP)
        }
    }
}
