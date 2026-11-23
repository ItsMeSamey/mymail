package app.smallthings.email.feature.mail.message.list.ui

import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.ui.nativeui.common.mvi.BaseStateMachineViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.ui.component.MessageListScope
import app.smallthings.email.feature.mail.message.list.ui.effect.MessageListEffect
import app.smallthings.email.feature.mail.message.list.ui.event.MessageListEvent
import app.smallthings.email.feature.mail.message.list.ui.legacy.LegacyMessageListBridge
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListState
import app.smallthings.email.feature.mail.message.list.ui.state.sideeffect.MessageListStateSideEffectHandlerFactory
import app.smallthings.email.feature.notification.api.content.InAppNotification

/**
 * Defines the contract between the View and the ViewModel for the message list screen.
 *
 * This contract follows the MVI (Model-View-Intent) pattern, specifying the structure for:
 * - **State (`MessageListState`)**: Represents the UI state.
 * - **Events (`MessageListEvent`)**: User actions or other events from the UI.
 * - **Effects (`MessageListEffect`)**: One-time actions for the UI to perform (e.g., navigation, showing a toast).
 */
interface MessageListContract {
    /**
     * The view model for the message list screen.
     *
     * It is responsible for handling the business logic of the message list screen and for providing the
     * [MessageListState] to the UI. It consumes [MessageListEvent]s and produces [MessageListEffect]s.
     *
     * @see BaseViewModel
     * @see MessageListState
     * @see MessageListEvent
     * @see MessageListEffect
     */
        abstract class ViewModel(
        logger: Logger,
        sideEffectHandlersFactories: List<MessageListStateSideEffectHandlerFactory>,
    ) : BaseStateMachineViewModel<MessageListState, MessageListEvent, MessageListEffect>(
        logger,
        sideEffectHandlersFactories,
        durableEffects = true,
    ) {
        data class Args(
            val accountIds: Set<AccountId>,
            val folderId: Long?,
            // Temporary argument just to allow using the current legacy implementation.
            val legacyMessageListBridge: LegacyMessageListBridge,
        )
    }

    /** Creates a lifecycle-bound native message list. */
    interface MessageListScreenRenderer {
        fun createView(
            context: android.content.Context,
            lifecycleOwner: androidx.lifecycle.LifecycleOwner,
            viewModel: ViewModel,
            onEffect: MessageListScope.(MessageListEffect) -> Unit,
            inAppNotificationEventFilter: (InAppNotification) -> Boolean = { true },
        ): android.view.View
    }
}
