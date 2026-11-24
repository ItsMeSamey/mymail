package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.graphics.drawable.Drawable
import smallthingz.ui.email.emailRecipientPopupBackground

/**
 * Shared paint for the autocomplete and contact-address windows. The platform still positions
 * them against the field and handles keyboard navigation and autocomplete selection.
 */
class NativeRecipientPopupChrome(private val context: Context) {
    private val chrome = RecipientChromePalette(context)
    fun background(): Drawable {
        chrome.refresh()
        return emailRecipientPopupBackground(context, chrome.theme)
    }
}
