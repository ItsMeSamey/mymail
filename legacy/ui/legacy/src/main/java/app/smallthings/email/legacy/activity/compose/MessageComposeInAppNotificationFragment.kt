package app.smallthings.email.legacy.activity.compose

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import com.google.android.material.snackbar.Snackbar
import kotlinx.collections.immutable.persistentSetOf
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.api.ui.NativeInAppNotificationHost
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag
import app.smallthings.email.feature.notification.api.ui.host.visual.SnackbarVisual
import app.smallthings.email.feature.notification.api.ui.style.SnackbarDuration
import org.koin.android.ext.android.inject

private const val TAG = "MessageComposeInAppNotificationFragment"

class MessageComposeInAppNotificationFragment : Fragment() {
    private val logger: Logger by inject()
    private var parentView: View? = null
    private var accountIds: Set<AccountId> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let { arg ->
            accountIds = requireNotNull(
                arg.getStringArray(ARG_ACCOUNT_IDS)
            ) {
                "Missing argument $ARG_ACCOUNT_IDS"
            }.map(AccountIdFactory::of).toSet()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        parentView = container
        return FrameLayout(requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (view as FrameLayout).addView(
            NativeInAppNotificationHost(
                context = requireContext(),
                lifecycleOwner = viewLifecycleOwner,
                onActionClick = ::onNotificationActionClick,
                enabled = persistentSetOf(
                    DisplayInAppNotificationFlag.BannerGlobalNotifications,
                    DisplayInAppNotificationFlag.SnackbarNotifications,
                ),
                onSnackbarNotificationEvent = ::onSnackbarInAppNotificationEvent,
                eventFilter = { notification ->
                    val accountId = notification.accountId
                    accountId != null && accountId in accountIds
                },
            ),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        parentView = null
    }

    private suspend fun onSnackbarInAppNotificationEvent(visual: SnackbarVisual) {
        parentView?.let { view ->
            val (message, action, duration) = visual
            Snackbar.make(
                view,
                message,
                when (duration) {
                    SnackbarDuration.Short -> Snackbar.LENGTH_SHORT
                    SnackbarDuration.Long -> Snackbar.LENGTH_LONG
                    SnackbarDuration.Indefinite -> Snackbar.LENGTH_INDEFINITE
                },
            ).apply {
                if (action != null) {
                    setAction(action.resolveTitle()) {
                        onNotificationActionClick(action)
                    }
                }
            }.show()
        }
    }

    private fun onNotificationActionClick(action: NotificationAction) {
        logger.verbose(TAG) { "onNotificationActionClick() called with: action = $action" }
        when (action) {
            is NotificationAction.AssignSentFolder ->
                AccountSettingsActivity.start(
                    context = requireContext(),
                    accountUuid = action.accountId.toString(),
                    startScreenKey = AccountSettingsFragment.PREFERENCE_FOLDERS,
                )

            else -> Unit
        }
    }

    companion object {
        private const val ARG_ACCOUNT_IDS = "MessageComposeInAppNotificationFragment_account_ids"
        const val FRAGMENT_TAG = "MessageComposeInAppNotificationFragment"

        @JvmStatic
        fun newInstance(accountUuids: List<String>): MessageComposeInAppNotificationFragment =
            MessageComposeInAppNotificationFragment().apply {
                arguments = Bundle().apply {
                    putStringArray(ARG_ACCOUNT_IDS, accountUuids.toTypedArray())
                }
            }
    }
}
