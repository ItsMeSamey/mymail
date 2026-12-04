package app.smallthings.email.legacy.mail.store.imap

internal object CopyUidPairs {
    fun visit(source: String, destination: String, accept: (String, String) -> Boolean): Boolean {
        val from = ImapUtility.getImapSequenceValues(source)
        val to = ImapUtility.getImapSequenceValues(destination)
        return from.indices.all { accept(from[it], to[it]) }
    }
}
