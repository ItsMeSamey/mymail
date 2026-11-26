package app.smallthings.email.feature.notification.api.ui

import smallthingz.ui.components.NativeForeground
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.dialog.NativeErrorNotificationsSheet
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.SnackbarVisual
import app.smallthings.email.feature.notification.api.ui.style.SnackbarDuration
import org.koin.core.context.GlobalContext

fun createNativeInAppNotificationScaffold(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    content: View,
    eventFilter: (InAppNotification) -> Boolean = { true },
    onNotificationActionClick: (NotificationAction) -> Unit = {},
): View {
    val root = FrameLayout(context)
    val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    var errorDialog: NativeErrorNotificationsSheet? = null
    val stream = GlobalContext.get().get<InAppNotificationStream>()
    fun openErrors() {
        if (errorDialog?.dialog?.isShowing == true) return
        val sheet = NativeErrorNotificationsSheet(
            anchor = root,
            onDismiss = { errorDialog?.close() },
            onNotificationActionClick = { errorDialog?.close(); onNotificationActionClick(it) },
        )
        var updates: Job? = null
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { sheet.close() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        sheet.dialog.setOnDismissListener {
            updates?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
            sheet.close()
            errorDialog = null
        }
        errorDialog = sheet
        sheet.show()
        updates = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                stream.notifications.collect { notifications ->
                    val visuals = notifications.filter(eventFilter).mapNotNull(BannerInlineVisual::from).toPersistentSet()
                    sheet.submit(visuals)
                    if (visuals.isEmpty()) sheet.close()
                }
            }
        }
    }
    val action: (NotificationAction) -> Unit = {
        if (it == NotificationAction.OpenNotificationCentre) openErrors() else onNotificationActionClick(it)
    }
    val host = NativeInAppNotificationHost(context, lifecycleOwner, action,
        onSnackbarNotificationEvent = { showNativeSnackbar(root, lifecycleOwner, it, action) },
        eventFilter = eventFilter, stream = stream)
    column.addView(host, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    return root
}

private suspend fun showNativeSnackbar(
    root: FrameLayout,
    owner: LifecycleOwner,
    visual: SnackbarVisual,
    onAction: (NotificationAction) -> Unit,
) {
    val cards = NativeNotificationCards(root.context)
    val colors = root.context.nativeColorScheme()
    val dismissed = CompletableDeferred<Unit>()
    val snackbar = LinearLayout(root.context).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        minimumHeight = cards.dp(48)
        setPadding(cards.dp(16), cards.dp(8), cards.dp(8), cards.dp(8))
        background = NativeForeground.foregroundBackground(colors.pageControls, colors.inverseSurface)
        addView(cards.label(visual.message, colors.inverseOnSurface, false),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        visual.action?.let { action ->
            addView(cards.button(action, colors.inversePrimary) {
                onAction(it); dismissed.complete(Unit)
            })
        }
    }
    root.addView(snackbar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
        setMargins(cards.dp(16), 0, cards.dp(16), cards.dp(16))
    })
    try {
        when (visual.duration) {
            SnackbarDuration.Short -> withTimeoutOrNull(4_000) { dismissed.await() }
            SnackbarDuration.Long -> withTimeoutOrNull(10_000) { dismissed.await() }
            SnackbarDuration.Indefinite -> dismissed.await()
        }
    } finally {
        root.removeView(snackbar)
        cards.releaseChildren(snackbar)
    }
}
