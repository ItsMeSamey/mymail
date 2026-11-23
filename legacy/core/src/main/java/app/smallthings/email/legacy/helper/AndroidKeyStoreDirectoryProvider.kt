package app.smallthings.email.legacy.helper

import android.content.Context
import app.smallthings.email.legacy.mail.ssl.KeyStoreDirectoryProvider
import java.io.File

internal class AndroidKeyStoreDirectoryProvider(private val context: Context) : KeyStoreDirectoryProvider {
    override fun getDirectory(): File {
        return context.getDir("KeyStore", Context.MODE_PRIVATE)
    }
}
