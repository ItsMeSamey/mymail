package app.smallthings.email.legacy.backend.api

import kotlinx.coroutines.Job

interface BackendPusherCallback {
    fun onPushEvent(folderServerId: String, lifetime: Job)
    fun onPushError(exception: Exception)
    suspend fun onPushNotSupported()
}
