package app.smallthings.email.feature.mail.message.list.internal.fakes

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.feature.account.AccountId

internal open class FakeBackendStorageFactory(
    val backendFolderUpdater: FakeBackendFolderUpdater = FakeBackendFolderUpdater(),
) : BackendStorageFactory {
    override fun createBackendStorage(accountId: AccountId): BackendStorage = object : BackendStorage {
        override fun getFolder(folderServerId: String): BackendFolder = error("not implemented.")

        override fun getFolderServerIds(): List<String> = error("not implemented.")
        override fun getRemoteFolderSnapshot(): List<app.smallthings.email.legacy.backend.api.FolderInfo> =
            error("Unexpected folder refresh")

        override fun createFolderUpdater(): BackendFolderUpdater = backendFolderUpdater

        override fun getExtraString(name: String): String? = error("not implemented.")

        override fun setExtraString(name: String, value: String) = error("not implemented.")

        override fun getExtraNumber(name: String): Long? = error("not implemented.")

        override fun setExtraNumber(name: String, value: Long) = error("not implemented.")
    }
}
