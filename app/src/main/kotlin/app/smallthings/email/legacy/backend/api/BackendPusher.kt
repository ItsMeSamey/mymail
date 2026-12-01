package app.smallthings.email.legacy.backend.api

interface BackendPusher {
    fun start()
    fun updateFolders(folderServerIds: Collection<String>)
    fun stop()
    fun reconnect()
}
