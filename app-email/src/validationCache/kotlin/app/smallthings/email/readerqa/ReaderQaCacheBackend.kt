package app.smallthings.email.readerqa

import android.content.Context
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.view.ReaderQaCachedLayout

internal object ReaderQaCacheBackend {
    fun seed(context: Context, message: LocalMessage, ownsRow: () -> Boolean, current: () -> Boolean): String =
        ReaderQaCachedLayout.seed(context, message, ownsRow, current)
}
