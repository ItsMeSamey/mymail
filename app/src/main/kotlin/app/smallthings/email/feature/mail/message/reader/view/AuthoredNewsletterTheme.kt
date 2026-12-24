package app.smallthings.email.legacy.view

import app.smallthings.email.backend.MailNativeLibrary

/** The same Rust scene owns authored contrast and paper. */
internal object AuthoredNewsletterTheme {
    private external fun render(
        html: String, dark: Boolean, surface: Int, ink: Int, muted: Int, link: Int,
        original: Boolean,
    ): String

    @JvmOverloads
    fun project(
        html: String, dark: Boolean, surface: Int, ink: Int, mutedInk: Int, link: Int,
        originalColors: Boolean = false,
    ): String {
        MailNativeLibrary.load()
        return render(html, dark, surface, ink, mutedInk, link, originalColors)
    }
}
