package app.smallthings.email.legacy.ui.compose

/** Presentation identity only; prompt decisions remain with the original Fragment callbacks. */
enum class NativeCryptoPrompt {
    ENABLED_ERROR,
    ENCRYPTION_DESCRIPTION,
    INLINE,
    SIGN_ONLY,
}
