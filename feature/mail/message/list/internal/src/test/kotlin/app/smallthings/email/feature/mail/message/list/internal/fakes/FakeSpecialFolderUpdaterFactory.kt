package app.smallthings.email.feature.mail.message.list.internal.fakes

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater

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
