package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.internet.MimeMessage

class ImapMessage(uid: String) : MimeMessage() {
    init {
        this.mUid = uid
    }

    fun setSize(size: Int) {
        this.mSize = size
    }
}
