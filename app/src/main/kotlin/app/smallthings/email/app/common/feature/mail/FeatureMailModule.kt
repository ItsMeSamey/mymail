package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.app.common.feature.mail.message.mailMessageModule
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.backend.imap.DefaultImapRemoteFolderCreatorFactory
import app.smallthings.email.backend.imap.ImapRemoteFolderCreatorFactory
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.legacy.backends.ImapBackendFactory
import app.smallthings.email.legacy.mailstore.DefaultSpecialFolderUpdater
import kotlinx.coroutines.flow.firstOrNull
import net.thunderbird.components.core.outcome.Outcome
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal val appCommonFeatureMailModule = module {

    includes(mailMessageModule)

    factory<SpecialFolderUpdater.Factory> {
        DefaultSpecialFolderUpdater.Factory(
            accountManager = get(),
            remoteFolderQueryRepository = get(),
            folderDetailsRepository = get(),
            coroutineScope = get(named("AppCoroutineScope")),
            logger = get(),
        )
    }

    single<ImapRemoteFolderCreatorFactory> {
        DefaultImapRemoteFolderCreatorFactory(
            logger = get(),
            backendFactory = get<ImapBackendFactory>(),
        )
    }

    single<RemoteFolderCreator.Factory> {
        RemoteFolderCreatorResolver(
            accountManager = get(),
            imapFactory = get(),
        )
    }
}

/**
 * A [RemoteFolderCreator] that does nothing and always returns [RemoteFolderCreationOutcome.Success.AlreadyExists].
 */
object NoOpRemoteFolderCreator : RemoteFolderCreator {
    override suspend fun create(
        folderServerId: FolderServerId,
        mustCreate: Boolean,
        folderType: FolderType,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> {
        return Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
    }
}

/**
 * Resolves the correct [RemoteFolderCreator] implementation based on the account's incoming server type.
 */
class RemoteFolderCreatorResolver(
    private val accountManager: LegacyAccountManager,
    private val imapFactory: ImapRemoteFolderCreatorFactory,
) : RemoteFolderCreator.Factory {
    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        val account = accountManager.observeById(accountId).firstOrNull()
            ?: error("Account not found: $accountId")

        return when (account.incomingServerSettings.type) {
            Protocols.IMAP -> imapFactory.create(accountId)
            else -> NoOpRemoteFolderCreator
        }
    }
}
