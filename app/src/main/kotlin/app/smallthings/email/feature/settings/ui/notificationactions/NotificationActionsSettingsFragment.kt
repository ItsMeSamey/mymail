package app.smallthings.email.legacy.ui.settings.notificationactions

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.notification.NotificationAction
import org.koin.android.ext.android.inject

/**
 * Lets users reorder notification actions and position the cutoff line.
 */
class NotificationActionsSettingsFragment : Fragment() {
    private val generalSettingsManager: GeneralSettingsManager by inject()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val notification = generalSettingsManager.getConfig().notification
        return NotificationActionsSettingsScreen(
            context = requireContext(),
            description = getString(R.string.notification_actions_settings_description),
            initialActions = NotificationAction.settingsOrder(notification.messageActionsOrder),
            initialCutoff = notification.messageActionsCutoff,
            onStateChange = { actions, cutoff ->
                generalSettingsManager.update { settings ->
                    settings.copy(notification = settings.notification.copy(
                        messageActionsOrder = actions.map { it.token },
                        messageActionsCutoff = cutoff,
                    ))
                }
            },
        )
    }
}
