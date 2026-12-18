package app.smallthings.email.backend

internal object ImapFolderNameBackend {
    init {
        MailNativeLibrary.load()
    }

    external fun convert(name: String, encodeName: Boolean): String?
}
