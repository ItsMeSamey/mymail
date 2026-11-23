package app.smallthings.email.legacy.ui.messagesource

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mailstore.MessageRepository
import app.smallthings.email.legacy.ui.base.loader.LoaderState
import app.smallthings.email.legacy.ui.base.loader.liveDataLoader

private typealias MessageHeaderState = LoaderState<List<Header>>

class MessageHeadersViewModel(private val messageRepository: MessageRepository) : ViewModel() {
    private var messageHeaderLiveData: LiveData<MessageHeaderState>? = null

    fun loadHeaders(messageReference: MessageReference): LiveData<MessageHeaderState> {
        return messageHeaderLiveData ?: loadMessageHeader(messageReference).also { messageHeaderLiveData = it }
    }

    private fun loadMessageHeader(messageReference: MessageReference): LiveData<MessageHeaderState> {
        return liveDataLoader {
            messageRepository.getHeaders(messageReference)
        }
    }
}
