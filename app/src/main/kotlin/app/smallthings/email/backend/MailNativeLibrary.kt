package app.smallthings.email.backend

internal object MailNativeLibrary {
    private val loaded by lazy { System.loadLibrary("smallthingz_ui_jni") }

    fun load() = loaded
}
