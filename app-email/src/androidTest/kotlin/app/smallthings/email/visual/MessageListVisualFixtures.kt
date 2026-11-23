package app.smallthings.email.visual

import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.core.common.state.StateMachine
import app.smallthings.email.feature.mail.message.list.ui.MessageListContract
import app.smallthings.email.feature.mail.message.list.ui.event.MessageListEvent
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListFooter
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListMetadata
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListState
import app.smallthings.email.feature.mail.message.list.ui.state.PaginationUi
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import org.koin.core.context.GlobalContext

/**
 * Full production list renderer with a static state machine and an empty in-app notification stream.
 * The original notification singleton only observes a local in-memory registry; resolving it is not
 * inert, and this narrow override does not claim to suppress all Application background work.
 */
internal class MessageListVisualFixtures : AutoCloseable {
    private val koin = GlobalContext.get()
    private val originalStream = koin.get<InAppNotificationStream>()
    private val fixtureStream = object : InAppNotificationStream {
        override val notifications = MutableStateFlow<Set<InAppNotification>>(emptySet())
    }
    private var closed = false

    init {
        koin.declare<InAppNotificationStream>(fixtureStream, allowOverride = true)
    }

    fun create(host: FragmentActivity): View {
        val initial = MessageListState.LoadedMessages(
            metadata = MessageListMetadata(
                folder = null,
                swipeActions = persistentMapOf(),
                sortCriteriaPerAccount = persistentMapOf(),
                isActive = true,
                showAccountIndicator = true,
                footer = MessageListFooter(showFooter = false),
                paging = PaginationUi(endReached = true),
            ),
            preferences = MessageRowVisualFixtures.preferences,
            messages = persistentListOf(
                MessageRowVisualFixtures.message("message-row-new"),
                MessageRowVisualFixtures.message("message-row-unread"),
                MessageRowVisualFixtures.message("message-row-read"),
            ),
        )
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                check(modelClass == FixtureVm::class.java)
                return FixtureVm(initial, koin.get()) as T
            }
        }
        val vm = ViewModelProvider(host, factory)[FixtureVm::class.java]
        return koin.get<MessageListContract.MessageListScreenRenderer>().createView(
            context = host,
            lifecycleOwner = host,
            viewModel = vm,
            onEffect = {},
            inAppNotificationEventFilter = { false },
        )
    }

    /** Detach the renderer and clear its host ViewModelStore before restoring this singleton. */
    override fun close() {
        if (closed) return
        check(koin.get<InAppNotificationStream>() === fixtureStream) { "Fixture stream ownership changed; refusing to overwrite another binding." }
        koin.declare<InAppNotificationStream>(originalStream, allowOverride = true)
        closed = true
    }

    private class FixtureVm(initial: MessageListState, logger: Logger) :
        MessageListContract.ViewModel(logger, emptyList()) {
        override val stateMachine = object : StateMachine<MessageListState, MessageListEvent> {
            override val currentState = MutableStateFlow(initial)
            override val historyStack =
                emptyList<StateMachine.StateTransitionRecord<MessageListState, MessageListEvent>>()

            override suspend fun process(event: MessageListEvent): MessageListState = currentState.value
        }
    }
}
