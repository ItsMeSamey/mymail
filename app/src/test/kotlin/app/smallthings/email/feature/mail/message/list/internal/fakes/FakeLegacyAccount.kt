package app.smallthings.email.feature.mail.message.list.internal.fakes

import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager as SharedFakeLegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.outcome.Outcome

@Suppress("TestFunctionName", "ktlint:standard:function-naming")
fun FakeLegacyAccount(
    id: AccountId = AccountIdFactory.create(),
    name: String = "fake",
    email: String = "fake@mail.com",
    incomingServerType: String = Protocols.IMAP,
    archiveFolderId: Long? = null,
): LegacyAccount = LegacyAccount(
    id = id,
    name = name,
    email = email,
    profile = ProfileDto(
        id = id,
        name = name,
        color = -1,
        avatar = AvatarDto(
            accountId = id,
            avatarType = AvatarTypeDto.MONOGRAM,
            avatarMonogram = "FA",
            avatarImageUri = null,
            avatarIconName = null,
        ),
    ),
    incomingServerSettings = ServerSettings(
        type = incomingServerType,
        host = "fake",
        port = -1,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.NONE,
        username = "fake",
        password = "fake",
        clientCertificateAlias = null,
    ),
    outgoingServerSettings = ServerSettings(
        type = "fake",
        host = "fake",
        port = -1,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.NONE,
        username = "fake",
        password = "fake",
        clientCertificateAlias = null,
    ),
    identities = listOf(Identity(email = email)),
    archiveFolderId = archiveFolderId,
)

internal open class FakeBackendFolderUpdater(
    private val exception: Exception? = null,
    private val returnEmptySetWhenCreatingFolders: Boolean = false,
) : BackendFolderUpdater {
    private val ids = mutableSetOf<Long>()
    val createFoldersCalls = mutableListOf<List<FolderInfo>>()
    val changeFolderCalls = mutableListOf<ChangeFolderCall>()
    var closeCalls = 0

    override fun createFolders(folders: List<FolderInfo>): Set<Long> {
        createFoldersCalls += folders
        return when {
            exception != null -> throw exception

            returnEmptySetWhenCreatingFolders -> emptySet()

            else -> ids.apply {
                var last = ids.lastOrNull() ?: 0
                addAll(folders.map { ++last })
            }
        }
    }

    override fun deleteFolders(folderServerIds: List<String>) {
        if (exception != null) throw exception
    }

    override fun changeFolder(folderServerId: String, name: String, type: FolderType) {
        changeFolderCalls += ChangeFolderCall(folderServerId, name, type)
        if (exception != null) throw exception
    }

    override fun close() {
        closeCalls += 1
        if (exception != null) throw exception
    }

    data class ChangeFolderCall(
        val folderServerId: String,
        val name: String,
        val type: FolderType,
    )
}

class FakeFolderQueryRepository(
    private val localFolders: Map<AccountId, List<Folder>> = emptyMap(),
) : FolderQueryRepository {
    override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<Folder?, FolderError> =
        Outcome.success(localFolders[accountId]?.find { it.id == folderId })

    override suspend fun findFolderServerIdById(
        accountId: AccountId,
        folderId: Long,
    ): Outcome<FolderServerId?, FolderError> = error("Not implemented")

    override suspend fun findIdByServerId(
        accountId: AccountId,
        folderServerId: FolderServerId,
    ): Outcome<Long?, FolderError> = error("Not implemented")

    override suspend fun isPresent(accountId: AccountId, folderId: Long): Boolean = error("Not implemented")
}

/** Shared [SharedFakeLegacyAccountManager] that also records the accounts observed via [observeById]. */
internal class FakeLegacyAccountManager(
    accounts: List<LegacyAccount> = emptyList(),
) : SharedFakeLegacyAccountManager(accounts) {
    val getByIdFlowCalls = mutableListOf<AccountId>()

    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> {
        getByIdFlowCalls += accountId
        return super.observeById(accountId)
    }
}

class FakeRemoteFolderQueryRepository(
    private val remoteFolders: Map<AccountId, List<RemoteFolder>> = emptyMap(),
    private val exception: Exception? = null,
) : RemoteFolderQueryRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        when (exception) {
            null -> Outcome.success(remoteFolders[accountId].orEmpty())

            is MessagingException -> Outcome.failure(
                FolderError.FailedToQueryDatabase(message = exception.message ?: "", throwable = exception),
            )

            else -> throw exception
        }
}

internal class FakeSpecialFolderUpdaterFactory : SpecialFolderUpdater.Factory {
    val specialFolderUpdater = FakeSpecialFolderUpdater()

    override fun create(accountId: AccountId): SpecialFolderUpdater = specialFolderUpdater
}

internal class FakeSpecialFolderUpdater : SpecialFolderUpdater {
    val setSpecialFolderCalls = mutableListOf<SetSpecialFolderCall>()
    val awaitedSpecialFolderCalls = mutableListOf<SetSpecialFolderCall>()
    var awaitSave: suspend () -> Unit = {}
    var updateSpecialFoldersCalls = 0

    override fun updateSpecialFolders() {
        updateSpecialFoldersCalls += 1
    }

    override fun updateSpecialFoldersSync() = Unit

    override fun setSpecialFolder(
        type: FolderType,
        folderId: Long?,
        selection: SpecialFolderSelection,
    ) {
        setSpecialFolderCalls += SetSpecialFolderCall(
            type = type,
            folderId = folderId,
            selection = selection,
        )
    }

    override suspend fun setSpecialFolderAndAwait(
        type: FolderType,
        folderId: Long?,
        selection: SpecialFolderSelection,
    ) {
        awaitedSpecialFolderCalls += SetSpecialFolderCall(type, folderId, selection)
        awaitSave()
    }

    data class SetSpecialFolderCall(
        val type: FolderType,
        val folderId: Long?,
        val selection: SpecialFolderSelection,
    )
}

internal class RecordingFunction<T> {
    val calls = mutableListOf<T>()

    val function: (T) -> Unit = { value ->
        calls += value
    }
}

internal class RecordingSuspendFunction<T> {
    val calls = mutableListOf<T>()

    val function: suspend (T) -> Unit = { value ->
        calls += value
    }
}
