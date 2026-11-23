package app.smallthings.email.legacy.ui.push

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.ui.R
import org.koin.android.ext.android.inject

class PushInfoFragment : Fragment() {
    private val notificationChannelManager: NotificationChannelManager by inject()
    private val pushController: PushController by inject()
    private val appNameProvider: AppNameProvider by inject()
    private var content: NativePushInfoView? = null
    private var disableRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableRequested = savedInstanceState?.getBoolean(STATE_DISABLE_REQUESTED) ?: false
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        (inflater.inflate(R.layout.fragment_push_info, container, false) as NativePushInfoView).also {
            content = it
            it.onConfigureNotification = ::launchNotificationSettings
            it.onDisablePush = ::disablePush
            it.render(appNameProvider.appName, !disableRequested)
        }

    override fun onResume() {
        super.onResume()
        content?.rebindAppearance()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_DISABLE_REQUESTED, disableRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        content?.close()
        content = null
        super.onDestroyView()
    }

    private fun launchNotificationSettings() {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, this@PushInfoFragment.requireContext().packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, notificationChannelManager.pushChannelId)
        }
        startActivity(intent)
    }

    private fun disablePush() {
        if (disableRequested) return
        disableRequested = true
        content?.render(appNameProvider.appName, false)
        pushController.disablePush()
    }

    private companion object {
        const val STATE_DISABLE_REQUESTED = "push_info_disable_requested"
    }
}
