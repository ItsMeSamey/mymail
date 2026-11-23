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

    override fun initState(state: AccountOAuthContract.State) = Unit
    override fun event(event: AccountOAuthContract.Event) = Unit
}
