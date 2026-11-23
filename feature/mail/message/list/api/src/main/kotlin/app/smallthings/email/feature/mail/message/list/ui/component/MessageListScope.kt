package app.smallthings.email.feature.mail.message.list.ui.component

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

/**
 * Scope for controlling the message list from external callers (e.g., effect handlers).
 *
 * Provided as a receiver to views in the message list tree, allowing scroll commands
 * to reach the native scrolling list without exposing its internal state.
 */
interface MessageListScope {
    /**
     * Flow of scroll events to be consumed by the message list view.
     */
    val scrollEvents: Flow<ScrollEvent>

    /**
     * Requests the message list to scroll to the given [message].
     *
     * @param message The message to scroll to.
     * @param animated Whether to animate the scroll. Defaults to `true`.
     */
    fun scrollToMessage(message: MessageItemUi, animated: Boolean = true)
}

/**
 * One-shot events that control the scroll position of the message list.
 */
sealed interface ScrollEvent {
    /**
     * Requests scrolling to a specific [message].
     *
     * @property message The target message.
     * @property animated Whether the scroll should be animated.
     */
    data class ScrollToMessage(val message: MessageItemUi, val animated: Boolean = true) : ScrollEvent
}

internal class DefaultMessageListScope : MessageListScope {
    private val _scrollEvents = Channel<ScrollEvent>(capacity = Channel.CONFLATED)
    override val scrollEvents: Flow<ScrollEvent> = _scrollEvents.receiveAsFlow()

    override fun scrollToMessage(message: MessageItemUi, animated: Boolean) {
        _scrollEvents.trySend(ScrollEvent.ScrollToMessage(message, animated))
    }
}

/**
 * Creates a scroll controller for a native message list.
 */
fun createMessageListScope(): MessageListScope = DefaultMessageListScope()
