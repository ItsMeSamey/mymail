package app.smallthings.email.compat.feature.account.server.validation.ui.fake

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

/**
 * Only for previewing the UI.
 */
class FakeAccountOAuthViewModel :
    BaseViewModel<AccountOAuthContract.State, AccountOAuthContract.Event, AccountOAuthContract.Effect>(
        AccountOAuthContract.State(),
    ),
    AccountOAuthContract.ViewModel {

    override var attemptId: String = java.util.UUID.randomUUID().toString()
        private set

    override fun invalidate() { attemptId = java.util.UUID.randomUUID().toString() }

    override fun initState(state: AccountOAuthContract.State) = invalidate()
    override fun event(event: AccountOAuthContract.Event) = Unit
}
