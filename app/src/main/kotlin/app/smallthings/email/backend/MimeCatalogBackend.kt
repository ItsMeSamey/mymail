package app.smallthings.email.backend

internal object MimeCatalogBackend {
    init {
        MailNativeLibrary.load()
    }

    external fun lookup(key: String, reverse: Boolean): String?
}
