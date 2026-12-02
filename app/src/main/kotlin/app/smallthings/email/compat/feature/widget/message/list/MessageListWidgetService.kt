package app.smallthings.email.compat.feature.widget.message.list

import android.content.Intent
import android.widget.RemoteViewsService

open class MessageListWidgetService : RemoteViewsService() {
    protected open val defaultMaxRows: Int = Int.MAX_VALUE

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        MessageListRemoteViewFactory(applicationContext, intent.getIntExtra(EXTRA_MAX_ROWS, defaultMaxRows))

    internal companion object {
        const val EXTRA_MAX_ROWS = "app.smallthings.email.widget.MAX_ROWS"
        const val SECONDARY_MAX_ROWS = 100
    }
}
