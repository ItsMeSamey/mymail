package app.smallthings.email.legacy.backend.imap

import kotlinx.coroutines.Job

interface ImapPusherCallback {
    fun onPushEvent(folderServerId: String, lifetime: Job)
    fun onPushError(folderServerId: String, exception: Exception)
    fun onPushNotSupported()
}
