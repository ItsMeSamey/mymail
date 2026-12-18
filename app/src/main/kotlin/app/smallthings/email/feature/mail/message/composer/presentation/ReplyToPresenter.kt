package app.smallthings.email.legacy.activity.compose

import android.os.Bundle
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.core.android.account.Identity

private const val STATE_KEY_REPLY_TO_SHOWN = "app.smallthings.email.legacy.activity.compose.ReplyToPresenter.replyToShown"

class ReplyToPresenter(private val view: ReplyToView) {
    private lateinit var identity: Identity
    private var identityReplyTo: Array<Address>? = null

    fun initFromDraftMessage(message: Message) {
        message.replyTo.takeIf { it.isNotEmpty() }?.let { addresses ->
            view.silentlyAddAddresses(addresses)
            view.isVisible = true
        }
    }

    fun getAddresses(): Array<Address> {
        return view.getAddresses()
    }

    fun hasNonDefaultAddresses(): Boolean {
        val addresses = getAddresses()
        return addresses.isNotEmpty() && addresses.asList() != identityReplyTo?.distinct()
    }

    fun isNotReadyForSending(): Boolean {
        return if (view.hasUncompletedText()) {
            if (!view.isVisible) view.isVisible = true
            view.showError()
            true
        } else {
            false
        }
    }

    fun setIdentity(identity: Identity) {
        this.identity = identity

        removeIdentityReplyTo()
        addIdentityReplyTo()
    }

    private fun addIdentityReplyTo() {
        identityReplyTo = Address.parse(identity.replyTo).takeIf { it.isNotEmpty() }
        identityReplyTo?.let { addresses ->
            view.silentlyAddAddresses(addresses)
        }
    }

    private fun removeIdentityReplyTo() {
        identityReplyTo?.let { addresses ->
            view.silentlyRemoveAddresses(addresses)
        }
    }

    fun onNonRecipientFieldFocused() {
        view.hideIfBlank()
    }

    fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_KEY_REPLY_TO_SHOWN, view.isVisible)
    }

    fun onRestoreInstanceState(savedInstanceState: Bundle) {
        view.isVisible = savedInstanceState.getBoolean(STATE_KEY_REPLY_TO_SHOWN)
    }
}
