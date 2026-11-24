package app.smallthings.email.legacy.ui.settings

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId

internal class SettingsViewModel(
    private val accountManager: LegacyAccountManager,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val accountList = MutableLiveData<List<SettingsAccount>>()
    val accounts: LiveData<List<SettingsAccount>> = accountList

    init {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            accountManager.observeAll().collect { accounts ->
                val rows = accounts.map { SettingsAccount(it.id, it.accountNumber, it.name, it.email) }
                if (accountList.value != rows) accountList.value = rows
            }
        }
    }

    fun moveAccount(accountId: AccountId, newPosition: Int) {
        viewModelScope.launch(coroutineDispatcher) {
            // Delay saving the account so the animation is not disturbed
            delay(500)

            withContext(NonCancellable) {
                accountManager.moveAccount(accountId, newPosition)
            }
        }
    }
}

internal data class SettingsAccount(
    val id: AccountId,
    val accountNumber: Int,
    val name: String?,
    val email: String,
)
