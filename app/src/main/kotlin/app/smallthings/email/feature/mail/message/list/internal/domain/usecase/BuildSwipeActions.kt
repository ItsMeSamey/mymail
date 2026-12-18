package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.common.action.SwipePolicy
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.domain.DomainContract

internal class BuildSwipeActions(
    generalSettingsManager: GeneralSettingsManager,
    accountManager: LegacyAccountManager,
) : DomainContract.UseCase.BuildSwipeActions {
    private val swipeActions = generalSettingsManager.getConfigFlow()
        .combine(accountManager.observeAll()) { config, accounts ->
            val defaultSwipeActions = config.interaction.swipeActions
            val shouldShowSetupArchiveFolderDialog = config.display.miscSettings.shouldShowSetupArchiveFolderDialog
            val needsFolder = defaultSwipeActions.leftAction == SwipeAction.Archive ||
                defaultSwipeActions.rightAction == SwipeAction.Archive

            accounts.associate { account ->
                val pop3 = needsFolder && account.isIncomingServerPop3()
                account.id to SwipePolicy.bind(
                    defaultSwipeActions, pop3, needsFolder && !pop3 && account.hasArchiveFolder(),
                    shouldShowSetupArchiveFolderDialog,
                )
            }
        }

    override fun invoke(scope: CoroutineScope): StateFlow<Map<AccountId, SwipeActions>> =
        swipeActions.stateIn(scope, SharingStarted.Eagerly, emptyMap())
}
