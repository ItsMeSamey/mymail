package app.smallthings.email.legacy.ui.messagesource

import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.StyleSpan
import android.view.View
import androidx.fragment.app.Fragment
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.base.loader.LoaderState
import app.smallthings.email.legacy.view.ToolableViewAnimator
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import org.koin.androidx.viewmodel.ext.android.viewModel

class MessageHeadersFragment : Fragment(R.layout.message_view_headers) {
    private val messageHeadersViewModel: MessageHeadersViewModel by viewModel()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val messageReferenceString = requireArguments().getString(ARG_REFERENCE)
            ?: error("Missing argument $ARG_REFERENCE")
        val messageReference = MessageReference.parse(messageReferenceString)
            ?: error("Invalid message reference: $messageReferenceString")

        val messageHeaderView = view.findViewById<NativeXmlTextView>(R.id.message_source)

        val pages = view as ToolableViewAnimator
        messageHeadersViewModel.loadHeaders(messageReference).observe(viewLifecycleOwner) { state ->
            pages.displayedChildId = when (state) {
                LoaderState.Loading -> R.id.message_headers_loading
                LoaderState.Error -> R.id.message_headers_error
                is LoaderState.Data -> {
                    populateHeadersList(messageHeaderView, state.data)
                    R.id.message_headers_data
                }
            }
            pages.visibility = View.VISIBLE
        }
    }

    private fun populateHeadersList(messageHeaderView: NativeXmlTextView, headers: List<Header>) {
        val sb = SpannableStringBuilder()
        var first = true
        for ((name, value) in headers) {
            if (!first) {
                sb.append("\n\n")
            } else {
                first = false
            }
            val boldSpan = StyleSpan(Typeface.BOLD)
            val label = SpannableString("$name: ")
            label.setSpan(boldSpan, 0, label.length, 0)
            sb.append(label)
            sb.append(MimeUtility.unfoldAndDecode(value))
        }
        messageHeaderView.text = sb
    }

    companion object {
        private const val ARG_REFERENCE = "reference"

        fun newInstance(reference: MessageReference): MessageHeadersFragment {
            return MessageHeadersFragment().withArguments {
                putString(ARG_REFERENCE, reference.toIdentityString())
            }
        }
    }
}
