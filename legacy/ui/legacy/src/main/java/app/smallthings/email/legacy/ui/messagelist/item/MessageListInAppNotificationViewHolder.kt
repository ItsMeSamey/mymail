package app.smallthings.email.legacy.ui.messagelist.item

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.doOnAttach
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.collections.immutable.persistentSetOf
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.NativeInAppNotificationHost
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag

/** Owns one native notification host per recycled holder. */
abstract class MessageListInAppNotificationViewHolder(protected val view: FrameLayout) : MessageListViewHolder(view) {
    abstract fun bind()
}

class BannerInlineListInAppNotificationViewHolder(
    private val onNotificationActionClick: (NotificationAction) -> Unit,
    private val eventFilter: (InAppNotification) -> Boolean,
    view: FrameLayout,
) : MessageListInAppNotificationViewHolder(view) {
    private var initialized = false

    override fun bind() {
        if (initialized) return
        view.doOnAttach {
            if (initialized) return@doOnAttach
            val owner = checkNotNull(view.findViewTreeLifecycleOwner()) {
                "Message notification row requires a view lifecycle owner"
            }
            view.addView(
                NativeInAppNotificationHost(
                    context = view.context,
                    lifecycleOwner = owner,
                    onActionClick = onNotificationActionClick,
                    enabled = persistentSetOf(DisplayInAppNotificationFlag.BannerInlineNotifications),
                    eventFilter = eventFilter,
                ),
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            initialized = true
        }
    }
}
