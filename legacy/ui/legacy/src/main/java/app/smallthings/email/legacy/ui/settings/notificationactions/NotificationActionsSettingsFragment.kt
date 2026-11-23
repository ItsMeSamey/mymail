package app.smallthings.email.legacy.ui.settings.notificationactions

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.core.common.notification.NotificationActionTokens
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.notification.NOTIFICATION_PREFERENCE_DEFAULT_MESSAGE_ACTIONS_CUTOFF
import app.smallthings.email.core.preference.update
import org.koin.android.ext.android.inject

/**
 * Lets users reorder notification actions and position the cutoff line.
 */
class NotificationActionsSettingsFragment : Fragment() {
    private val generalSettingsManager: GeneralSettingsManager by inject()

    private var actionOrder: MutableList<MessageNotificationAction> = MessageNotificationAction
        .defaultOrder()
        .toMutableList()
    private var cutoff: Int = NOTIFICATION_PREFERENCE_DEFAULT_MESSAGE_ACTIONS_CUTOFF

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        initializeStateFromPreferences()

        return NotificationActionsSettingsScreen(
            context = requireContext(),
            description = getString(R.string.notification_actions_settings_description),
            initialActions = actionOrder,
            initialCutoff = cutoff,
            onStateChange = ::onStateChanged,
        )
    }

    private fun initializeStateFromPreferences() {
        val notificationPrefs = generalSettingsManager.getConfig().notification

        actionOrder = NotificationActionTokens.normalizeOrder(
            persistedTokens = notificationPrefs.messageActionsOrder,
            supportedActions = MessageNotificationAction.entries.map { it.token to it },
        ).toMutableList()
        cutoff = notificationPrefs.messageActionsCutoff
    }

    private fun persist() {
        generalSettingsManager.update { settings ->
            settings.copy(
                notification = settings.notification.copy(
                    messageActionsOrder = actionOrder.map { it.token },
                    messageActionsCutoff = cutoff,
                ),
            )
        }
    }

    private fun onStateChanged(
        actions: List<MessageNotificationAction>,
        cutoff: Int,
    ) {
        actionOrder = actions.toMutableList()
        this.cutoff = cutoff
        persist()
    }
}
