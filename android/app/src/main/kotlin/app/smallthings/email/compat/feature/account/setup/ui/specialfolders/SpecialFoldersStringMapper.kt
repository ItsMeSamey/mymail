package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import android.content.res.Resources
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.State

internal fun SpecialFolderOption.toResourceString(resources: Resources) = when (this) {
    is SpecialFolderOption.None -> {
        val noneString = resources.getString(R.string.account_setup_special_folders_folder_none)
        if (isAutomatic) {
            resources.getString(R.string.account_setup_special_folders_folder_automatic, noneString)
        } else {
            noneString
        }
    }

    is SpecialFolderOption.Regular -> remoteFolder.displayName

    is SpecialFolderOption.Special -> {
        if (isAutomatic) {
            resources.getString(R.string.account_setup_special_folders_folder_automatic, remoteFolder.displayName)
        } else {
            remoteFolder.displayName
        }
    }
}

internal object SpecialFoldersPolicy {
    init { MailNativeLibrary.load() }
    enum class Input { Loaded, Select, Retry, Failed, Saved, Render }

    private external fun planV1(event: Int, flags: Int): Int
    fun plan(input: Input, flags: Int, fact: Boolean = false) =
        planV1(input.ordinal, flags or if (fact) 16 else 0)

    val State.flags get() = (if (isManualSetup) 1 else 0) or (if (isSuccess) 2 else 0) or
        (if (isLoading) 4 else 0) or (if (error != null) 8 else 0)

    fun State.publish(bits: Int, error: SpecialFoldersContract.Failure? = this.error) = copy(
        isManualSetup = bits and 1 != 0, isSuccess = bits and 2 != 0,
        isLoading = bits and 4 != 0, error = if (bits and 8 != 0) error else null,
    )
}
