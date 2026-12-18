package app.smallthings.email.legacy.mail.store.imap

interface ImapStoreConfig {
    val logLabel: String
    fun isSubscribedFoldersOnly(): Boolean
    fun isExpungeImmediately(): Boolean
    fun clientInfo(): ImapClientInfo
    fun defaultClientIdPresetKey(): String? = null
    fun clientInfoProvider(): (() -> ImapClientInfo?)? = null
}
