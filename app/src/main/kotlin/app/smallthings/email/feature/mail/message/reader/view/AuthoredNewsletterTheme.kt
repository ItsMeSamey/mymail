package app.smallthings.email.legacy.view

import app.smallthings.email.backend.MailNativeLibrary

/** The same Rust scene owns authored contrast, paper and table preflight. */
internal object AuthoredNewsletterTheme {
    private external fun render(
        html: String, dark: Boolean, surface: Int, ink: Int, muted: Int, link: Int,
        original: Boolean, rowSpan: BooleanArray?,
    ): String

    @JvmOverloads
    fun project(
        html: String, dark: Boolean, surface: Int, ink: Int, mutedInk: Int, link: Int,
        originalColors: Boolean = false, rowSpan: BooleanArray? = null,
    ): String {
        MailNativeLibrary.load()
        return render(html, dark, surface, ink, mutedInk, link, originalColors, rowSpan)
    }
}
