package app.smallthings.email.legacy.mail.store.imap

import java.io.IOException

internal fun interface UntaggedHandler {
    @Throws(IOException::class)
    fun handleAsyncUntaggedResponse(response: ImapResponse)
}
