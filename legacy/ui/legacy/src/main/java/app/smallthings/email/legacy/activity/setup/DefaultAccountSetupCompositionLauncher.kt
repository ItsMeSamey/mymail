package app.smallthings.email.legacy.activity.setup

import androidx.activity.ComponentActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract

internal class DefaultAccountSetupCompositionLauncher :
    FeatureLauncherExternalContract.AccountSetupCompositionLauncher {
    override fun launch(activity: ComponentActivity, accountUuid: String) {
        AccountSetupComposition.actionEditCompositionSettings(
            context = activity,
            accountId = accountUuid,
        )
    }
}
