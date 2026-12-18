package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.android.R

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.legacy.logging.Log

private const val TAG = "MessageListWidgetManager"

class MessageListWidgetManager(
    private val context: Context,
    private val messageListRepository: MessageListRepository,
    private val providerClasses: List<Class<out BaseMessageListWidgetProvider>>,
) {
    private var appWidgetManager: AppWidgetManager? = null

    private var listenerAdded = false
    private val listener = MessageListChangedListener {
        onMessageListChanged()
    }

    fun init() {
        appWidgetManager = AppWidgetManager.getInstance(context)
        if (appWidgetManager == null) {
            Log.v(TAG, "Message list widget is not supported on this device.")
        }

        if (providerClasses.any { getAppWidgetIds(it).isNotEmpty() }) {
            resetMessageListWidget()
            registerMessageListChangedListener()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun onMessageListChanged() {
        try {
            triggerMessageListWidgetUpdate()
        } catch (e: RuntimeException) {
            if (BuildConfig.FEATURE_DEBUG) {
                throw e
            } else {
                Log.e(TAG, e, "Error while updating message list widget")
            }
        }
    }

    internal fun onWidgetAdded() {
        Log.v(TAG, "Message list widget added")

        registerMessageListChangedListener()
    }

    internal fun onWidgetRemoved() {
        Log.v(TAG, "Message list widget removed")

        if (providerClasses.none { getAppWidgetIds(it).isNotEmpty() }) {
            unregisterMessageListChangedListener()
        }
    }

    @Synchronized
    private fun registerMessageListChangedListener() {
        if (!listenerAdded) {
            listenerAdded = true
            messageListRepository.addListener(listener)

            Log.v(TAG, "Message list widget is now listening for message list changes…")
        }
    }

    @Synchronized
    private fun unregisterMessageListChangedListener() {
        if (listenerAdded) {
            listenerAdded = false
            messageListRepository.removeListener(listener)

            Log.v(TAG, "Message list widget stopped listening for message list changes.")
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerMessageListWidgetUpdate() {
        val appWidgetIds = providerClasses.flatMap { getAppWidgetIds(it).asIterable() }.toIntArray()
        if (appWidgetIds.isNotEmpty()) {
            appWidgetManager?.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.listView)
        }
    }

    private fun resetMessageListWidget() {
        for (provider in providerClasses) {
            val appWidgetIds = getAppWidgetIds(provider)
            if (appWidgetIds.isNotEmpty()) {
                context.sendBroadcast(Intent(context, provider).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, appWidgetIds)
                })
            }
        }
    }

    private fun getAppWidgetIds(provider: Class<out BaseMessageListWidgetProvider>): IntArray {
        return appWidgetManager?.getAppWidgetIds(ComponentName(context, provider)) ?: intArrayOf()
    }
}
