package app.smallthings.email.legacy.mail.ssl

import java.io.File

fun interface KeyStoreDirectoryProvider {
    fun getDirectory(): File
}
