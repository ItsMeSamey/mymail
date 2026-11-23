package app.smallthings.email.feature.mail.message.list.internal.ui

import android.content.Context
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import app.smallthings.email.feature.mail.message.list.internal.ui.component.NativeMessageListView
import app.smallthings.email.feature.mail.message.list.ui.MessageListContract
import app.smallthings.email.feature.mail.message.list.ui.component.MessageListScope
import app.smallthings.email.feature.mail.message.list.ui.component.createMessageListScope
import app.smallthings.email.feature.mail.message.list.ui.effect.MessageListEffect
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.createNativeInAppNotificationScaffold

internal class MessageListScreenRenderer : MessageListContract.MessageListScreenRenderer {
    override fun createView(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        viewModel: MessageListContract.ViewModel,
        onEffect: MessageListScope.(MessageListEffect) -> Unit,
        inAppNotificationEventFilter: (InAppNotification) -> Boolean,
    ): View {
        val scope = createMessageListScope()
        val list = NativeMessageListView(context, viewModel::event)
        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(list::render) }
                launch { viewModel.collectEffects { scope.onEffect(it) } }
                launch { scope.scrollEvents.collect(list::scroll) }
            }
        }
        return createNativeInAppNotificationScaffold(
            context = context,
            lifecycleOwner = lifecycleOwner,
            content = list,
            eventFilter = inAppNotificationEventFilter,
        )
    }
}
