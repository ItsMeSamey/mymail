package app.smallthings.email.legacy.activity

import androidx.activity.ComponentActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract

internal class DefaultAccountManageIdentitiesLauncher :
    FeatureLauncherExternalContract.AccountManageIdentitiesLauncher {
    override fun launch(activity: ComponentActivity, accountUuid: String) {
        ManageIdentities.start(activity, accountUuid)
    }
}
