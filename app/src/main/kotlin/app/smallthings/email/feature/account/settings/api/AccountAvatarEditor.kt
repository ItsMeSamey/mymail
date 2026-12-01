package app.smallthings.email.feature.account.settings.api

import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import app.smallthings.email.feature.account.AccountId

enum class AvatarEditorTarget {
    COLOR,
    CURRENT,
    MONOGRAM,
    ICON,
    IMAGE,
}

interface AccountAvatarEditor {
    fun attach(
        anchor: View,
        lifecycleOwner: LifecycleOwner,
        viewModelStoreOwner: ViewModelStoreOwner,
        accountId: AccountId,
    ): (AvatarEditorTarget) -> Unit
}
