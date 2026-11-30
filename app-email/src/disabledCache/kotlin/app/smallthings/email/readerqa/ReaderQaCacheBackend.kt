package app.smallthings.email.readerqa

import android.content.Context
import app.smallthings.email.legacy.mailstore.LocalMessage

internal object ReaderQaCacheBackend {
    @Suppress("UNUSED_PARAMETER")
    fun seed(context: Context, message: LocalMessage, ownsRow: () -> Boolean, current: () -> Boolean): String =
        error("Reader cache fixture unavailable")
}
