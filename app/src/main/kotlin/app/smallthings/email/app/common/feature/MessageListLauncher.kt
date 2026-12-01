package app.smallthings.email.app.common.feature

import android.content.Context
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract
import app.smallthings.email.legacy.activity.MessageHomeActivity

internal class MessageListLauncher(
    private val context: Context,
) : FeatureLauncherExternalContract.MessageListLauncher {
    override fun launch(accountUuid: String?) {
        if (accountUuid != null) {
            MessageHomeActivity.launch(context, accountUuid)
        } else {
            MessageHomeActivity.launch(context)
        }
    }
}
