package app.smallthings.email.legacy.ui.messagesource

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.fragment.app.commit
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mailstore.MessageRepository
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.loader.LoaderState
import app.smallthings.email.legacy.ui.base.loader.liveDataLoader
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val messageSourceModule = module {
    viewModel { MessageHeadersViewModel(messageRepository = get()) }
}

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

/**
 * Temporary Activity used until the fragment can be displayed in the main activity.
 */
class MessageSourceActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.message_view_headers_activity)
        setTitle(R.string.show_headers_action)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        if (savedInstanceState == null) {
            addMessageHeadersFragment()
        }
    }

    private fun addMessageHeadersFragment() {
        val messageReferenceString = intent.getStringExtra(ARG_REFERENCE) ?: error("Missing argument $ARG_REFERENCE")
        val messageReference = MessageReference.parse(messageReferenceString)
            ?: error("Invalid message reference: $messageReferenceString")

        val fragment = MessageHeadersFragment.newInstance(messageReference)
        supportFragmentManager.commit {
            add(R.id.message_headers_fragment, fragment)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == android.R.id.home) {
            finish()
            true
        } else {
            super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val ARG_REFERENCE = "reference"

        fun createLaunchIntent(context: Context, messageReference: MessageReference): Intent {
            return Intent(context, MessageSourceActivity::class.java).apply {
                putExtra(ARG_REFERENCE, messageReference.toIdentityString())
            }
        }
    }
}
