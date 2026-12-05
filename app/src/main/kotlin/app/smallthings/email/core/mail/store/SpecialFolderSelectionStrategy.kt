package app.smallthings.email.legacy.mailstore

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.ProviderRole
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.api.RemoteFolder

class SpecialFolderSelectionStrategy {
    internal fun reconcile(account: LegacyAccount, folders: List<RemoteFolder>) =
        FolderRoleBackend.reconcile(folders, account::specialFolderAssignment)

    internal fun automaticFolders(folders: List<RemoteFolder>) =
        FolderRoleBackend.preview(folders) { ProviderRole.from(it.type) }.mapKeys { it.key.type }
}
