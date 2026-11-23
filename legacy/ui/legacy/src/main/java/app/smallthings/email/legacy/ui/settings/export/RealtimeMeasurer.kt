package app.smallthings.email.legacy.ui.settings.export

fun interface RealtimeMeasurer {
    suspend fun measure(block: suspend () -> Unit): Long
}
