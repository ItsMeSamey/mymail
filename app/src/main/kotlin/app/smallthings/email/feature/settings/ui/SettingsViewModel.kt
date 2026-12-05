package app.smallthings.email.legacy.ui.settings

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import java.util.concurrent.Executor

internal class SettingsViewModel(
    private val accountManager: LegacyAccountManager,
    private val saveExecutor: Executor,
) : ViewModel() {
    private val accountList = MutableLiveData<List<SettingsAccount>>()
    val accounts: LiveData<List<SettingsAccount>> = accountList

    init {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            accountManager.observeAll().collect { accounts ->
                val rows = accounts.map { SettingsAccount(it.id, it.name, it.email) }
                if (accountList.value != rows) accountList.value = rows
            }
        }
    }

    fun moveAccount(accountId: AccountId, newPosition: Int, displayed: List<AccountId>) {
        saveExecutor.execute { accountManager.moveVisibleAccount(accountId, newPosition, displayed) }
    }
}

internal data class SettingsAccount(
    val id: AccountId,
    val name: String?,
    val email: String,
)
