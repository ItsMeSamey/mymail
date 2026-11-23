package app.smallthings.email.legacy.mail.store.imap

internal interface ImapConnectionProvider {
    fun getConnection(folder: ImapFolder): ImapConnection?
}
