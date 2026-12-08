package app.smallthings.email.legacy.ui.messagelist.item

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.doOnAttach
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import kotlinx.collections.immutable.persistentSetOf
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.NativeInAppNotificationHost
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag

/** Owns one native notification host per recycled holder. */
class BannerInlineListInAppNotificationViewHolder(
    private val onNotificationActionClick: (NotificationAction) -> Unit,
    private val eventFilter: (InAppNotification) -> Boolean,
    private val view: FrameLayout,
) : ViewHolder(view) {
    private var initialized = false

    fun bind() {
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
