package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.message.controller.MessageCounts
import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import kotlin.collections.toList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream

internal class GetDisplayAccounts(
    private val accountManager: LegacyAccountManager,
    private val messageCountsProvider: MessageCountsProvider,
    private val messageListRepository: MessageListRepository,
    private val notificationStream: InAppNotificationStream,
    private val featureFlagProvider: FeatureFlagProvider,
    private val avatarMapper: AvatarDataMapper,
    private val coroutineContext: CoroutineContext = Dispatchers.IO,
) : UseCase.GetDisplayAccounts {

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun invoke(): Flow<List<DisplayAccount>> {
        return accountManager
            .observeAll()
            .flatMapLatest { accounts -> accounts.filter { it.isFinishedSetup }.associateWithAuthErrorIndication() }
            .flatMapLatest { accountsMap ->
                if (accountsMap.isEmpty()) return@flatMapLatest flowOf(emptyList())
                val accounts = accountsMap.keys.toList()
                val messageCountsFlows: List<Flow<MessageCounts>> = accounts.map { account ->
                    getMessageCountsFlow(account.id)
                }

                combine(messageCountsFlows) { messageCountsList ->
                    val badges = IntArray(Math.multiplyExact(messageCountsList.size, 3))
                    val displayAccounts = ArrayList<DisplayAccount>(messageCountsList.size + 1)
                    messageCountsList.forEachIndexed { index, messageCounts ->
                        val account = accounts[index]
                        val row = MailDisplayAccount(
                            id = account.id,
                            name = account.profile.name,
                            email = account.email,
                            color = account.profile.color,
                            avatar = avatarMapper.toDomain(account.profile.avatar),
                            unreadMessageCount = messageCounts.unread,
                            starredMessageCount = messageCounts.starred,
                            hasError = accountsMap[account] == true,
                            hasAutoExpandFolder = account.autoExpandFolderId != null,
                        )
                        displayAccounts.add(row)
                        badges[3 * index] = row.unreadMessageCount
                        badges[3 * index + 1] = row.starredMessageCount
                        badges[3 * index + 2] = if (row.hasError) 1 else 0
                    }

                    FolderRoleBackend.unifiedBadge(badges)
                    displayAccounts.add(0, UnifiedDisplayAccount(badges[0], badges[1], badges[2] != 0))
                    displayAccounts
                }
            }
    }

    private fun List<LegacyAccount>.associateWithAuthErrorIndication(): Flow<Map<LegacyAccount, Boolean>> {
        return if (
            featureFlagProvider.provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                .isDisabledOrUnavailable()
        ) {
            flowOf(associateWith { false })
        } else {
            val ids = map { it.id }
            notificationStream
                .notifications
                .map { notifications ->
                    notifications
                        .filter { it is AuthenticationErrorNotification && it.accountId in ids }
                        .associateBy { it.accountId }
                }
                .map { notifications ->
                    associateWith { account -> notifications[account.id] != null }
                }
        }
    }

    private fun getMessageCountsFlow(accountId: AccountId): Flow<MessageCounts> {
        return callbackFlow<Unit> {
            val listener = MessageListChangedListener { trySend(Unit) }
            try {
                messageListRepository.addListener(accountId, listener)
                trySend(Unit)
                awaitClose()
            } finally {
                messageListRepository.removeListener(listener)
            }
        }.conflate()
            .map { messageCountsProvider.getMessageCounts(accountId) }
            .flowOn(coroutineContext)
    }
}
