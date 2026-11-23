package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.legacy.mail.folders.RemoteFolder

sealed interface SpecialFolderOption {
    data class None(
        val isAutomatic: Boolean = false,
    ) : SpecialFolderOption

    data class Regular(
        val remoteFolder: RemoteFolder,
    ) : SpecialFolderOption

    data class Special(
        val isAutomatic: Boolean = false,
        val remoteFolder: RemoteFolder,
    ) : SpecialFolderOption
}
