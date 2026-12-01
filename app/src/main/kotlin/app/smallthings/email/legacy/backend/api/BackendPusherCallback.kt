package app.smallthings.email.legacy.backend.api

interface BackendPusherCallback {
    fun onPushEvent(folderServerId: String)
    fun onPushError(exception: Exception)
    suspend fun onPushNotSupported()
}
