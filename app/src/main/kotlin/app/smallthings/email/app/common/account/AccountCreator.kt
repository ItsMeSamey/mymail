package app.smallthings.email.app.common.account

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.smallthings.email.compat.feature.account.common.domain.entity.Account
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.compat.legacy.mailstore.domain.GetFolderIdsForTypeUseCase
import app.smallthings.email.compat.legacy.mailstore.domain.SetPushForFolderUseCase
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.account.DeletePolicyProvider
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.createExtra
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isSendClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isUseCompression
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import app.smallthings.email.legacy.preferences.UnifiedInboxConfigurator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.logging.Log

private const val TAG = "AccountCreator"

// TODO Move to feature/account/setup
@Suppress("LongParameterList")
internal class AccountCreator(
    private val accountColorPicker: AccountColorPicker,
    private val localFoldersCreator: SpecialLocalFoldersCreator,
    private val accountManager: LegacyAccountManager,
    private val context: Context,
    private val messagingController: MessagingController,
    private val backendManager: BackendManager,
    private val deletePolicyProvider: DeletePolicyProvider,
    private val avatarMonogramCreator: AvatarMonogramCreator,
    private val unifiedInboxConfigurator: UnifiedInboxConfigurator,
    private val accountDefaultsProvider: AccountDefaultsProvider,
    private val featureFlagProvider: FeatureFlagProvider,
    private val getFolderIdsForTypeUseCase: GetFolderIdsForTypeUseCase,
    private val setPushForFolderUseCase: SetPushForFolderUseCase,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val enableServices: (Context) -> Unit = Core::setServicesEnabled,
) : AccountSetupExternalContract.AccountCreator {

    @Suppress("TooGenericExceptionCaught")
    override suspend fun createAccount(account: Account): AccountCreatorResult {
        return try {
            withContext(coroutineDispatcher) { AccountCreatorResult.Success(create(account)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.e(TAG, "Could not create account")
            AccountCreatorResult.Error("Could not create account")
        }
    }

    internal suspend fun createLegacyAccount(account: Account): LegacyAccount {
        val accountId = account.id
        val profile = ProfileDto(
            id = accountId,
            name = account.options.accountName,
            color = accountColorPicker.pickColor(),
            avatar = AvatarDto(
                accountId = accountId,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = avatarMonogramCreator.create(
                    name = account.options.accountName,
                    email = account.emailAddress,
                ),
                avatarImageUri = null,
                avatarIconName = null,
            ),
        )
        val defaultAccount = accountDefaultsProvider.applyDefaults(
            LegacyAccount(
                id = accountId,
                name = account.options.accountName.takeIf { it.isNotEmpty() },
                email = account.emailAddress,
                profile = profile,
                incomingServerSettings = account.incomingServerSettings,
                outgoingServerSettings = account.outgoingServerSettings,
                identities = emptyList(),
            ),
        )
        val identity = defaultAccount.identities.first().copy(
            name = account.options.displayName,
            email = account.emailAddress,
            signatureUse = account.options.emailSignature != null,
            signature = account.options.emailSignature,
        )
        return defaultAccount.copy(
            identities = listOf(identity),
            senderName = identity.name,
            signatureUse = identity.signatureUse,
            signature = identity.signature,
            oAuthState = account.authorizationState,
            isNotifyNewMail = account.options.showNotification,
            automaticCheckIntervalMinutes = account.options.checkFrequencyInMinutes,
            displayCount = account.options.messageDisplayCount,
        ).setIncomingServerSettings(account.incomingServerSettings)
    }

    private suspend fun create(account: Account): AccountId {
        val newAccount = createLegacyAccount(account)
        val accountWithDeletePolicy = newAccount.copy(
            deletePolicy = deletePolicyProvider.getDeletePolicy(newAccount.incomingServerSettings.type),
        )
        val preparedAccount = localFoldersCreator.prepareNewAccount(accountWithDeletePolicy)
        val configuredAccount = account.specialFolderSettings?.let { preparedAccount.setSpecialFolders(it) }
            ?: preparedAccount
        accountManager.createSync(configuredAccount.copy(isFinishedSetup = true))

        // The account is already durable. Startup tasks may fail without making setup retry creation.
        runPostCreateTask("configure the unified inbox") { unifiedInboxConfigurator.configureUnifiedInbox() }
        runPostCreateTask("enable services") { enableServices(context) }
        runPostCreateTask("refresh initial folders") { refreshInitialFolderList(account.id) }
        runPostCreateTask("configure Inbox push") {
            featureFlagProvider.provide(GeneratedFeatureFlagKey.PUSH_ENABLED_ON_INBOX_BY_DEFAULT)
                .onEnabled {
                    getFolderIdsForTypeUseCase(account.id, FolderType.INBOX).firstOrNull()?.let { inboxFolderId ->
                        setPushForFolderUseCase(accountUuid = account.id, folderId = inboxFolderId, enabled = true)
                    }
                }
        }
        if (account.options.checkFrequencyInMinutes == -1) {
            runPostCreateTask("schedule initial mail check") {
                messagingController.checkMail(account.id, false, true, false, null)
            }
        }

        return account.id
    }

    @Suppress("TooGenericExceptionCaught")
    private inline fun runPostCreateTask(description: String, task: () -> Unit) {
        try {
            task()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.w(TAG, "Could not $description after creating account")
        }
    }

    /**
     * Refreshes folders during setup without saving the account snapshot taken before the refresh.
     */
    @VisibleForTesting
    internal fun refreshInitialFolderList(accountId: AccountId) {
        val folderPathDelimiter = backendManager.getBackend(accountId).refreshFolderList()
        val now = System.currentTimeMillis()
        accountManager.updateSync(accountId) { account ->
            val updatedAccount = if (
                !folderPathDelimiter.isNullOrEmpty() && folderPathDelimiter != account.folderPathDelimiter
            ) {
                account.updateFolderDelimiter(folderPathDelimiter)
            } else {
                account
            }
            updatedAccount.updateLastFolderListRefreshTime(now)
        } ?: error("Account not found after refreshing folder list")
    }

    /**
     * Set special folders by name.
     *
     * Since the folder list hasn't been synced yet, we don't have database IDs for the folders. So we use the same
     * mechanism that is used when importing settings. See [app.smallthings.email.legacy.mailstore.SpecialFolderUpdater] for details.
     */
    private fun LegacyAccount.setSpecialFolders(specialFolders: SpecialFolderSettings): LegacyAccount {
        return copy(
            importedArchiveFolder = specialFolders.archiveSpecialFolderOption.toFolderServerId(),
            archiveFolderSelection = specialFolders.archiveSpecialFolderOption.toFolderSelection(),

            importedDraftsFolder = specialFolders.draftsSpecialFolderOption.toFolderServerId(),
            draftsFolderSelection = specialFolders.draftsSpecialFolderOption.toFolderSelection(),

            importedSentFolder = specialFolders.sentSpecialFolderOption.toFolderServerId(),
            sentFolderSelection = specialFolders.sentSpecialFolderOption.toFolderSelection(),

            importedSpamFolder = specialFolders.spamSpecialFolderOption.toFolderServerId(),
            spamFolderSelection = specialFolders.spamSpecialFolderOption.toFolderSelection(),

            importedTrashFolder = specialFolders.trashSpecialFolderOption.toFolderServerId(),
            trashFolderSelection = specialFolders.trashSpecialFolderOption.toFolderSelection(),
        )
    }

    private fun SpecialFolderOption.toFolderServerId(): String? {
        return when (this) {
            is SpecialFolderOption.None -> null
            is SpecialFolderOption.Regular -> remoteFolder.serverId.serverId
            is SpecialFolderOption.Special -> remoteFolder.serverId.serverId
        }
    }

    private fun SpecialFolderOption.toFolderSelection(): SpecialFolderSelection {
        return when (this) {
            is SpecialFolderOption.None -> {
                if (isAutomatic) SpecialFolderSelection.AUTOMATIC else SpecialFolderSelection.MANUAL
            }

            is SpecialFolderOption.Regular -> {
                SpecialFolderSelection.MANUAL
            }

            is SpecialFolderOption.Special -> {
                if (isAutomatic) SpecialFolderSelection.AUTOMATIC else SpecialFolderSelection.MANUAL
            }
        }
    }
}

private fun LegacyAccount.setIncomingServerSettings(serverSettings: ServerSettings): LegacyAccount {
    return if (serverSettings.type == Protocols.IMAP) {
        copy(
            useCompression = serverSettings.isUseCompression,
            isSendClientInfoEnabled = serverSettings.isSendClientInfo,
            incomingServerSettings = serverSettings.copy(
                extra = createExtra(
                    autoDetectNamespace = serverSettings.autoDetectNamespace,
                    pathPrefix = serverSettings.pathPrefix,
                    useCompression = serverSettings.isUseCompression,
                    sendClientInfo = serverSettings.isSendClientInfo,
                    clientIdPresetKey = serverSettings.clientIdPresetKey,
                    clientIdCustomName = serverSettings.clientIdCustomName,
                    clientIdCustomVersion = serverSettings.clientIdCustomVersion,
                    clientIdOauthClientId = serverSettings.clientIdOauthClientId,
                    clientIdOauthRedirectUri = serverSettings.clientIdOauthRedirectUri,
                ),
            ),
        )
    } else {
        copy(
            incomingServerSettings = serverSettings,
        )
    }
}
