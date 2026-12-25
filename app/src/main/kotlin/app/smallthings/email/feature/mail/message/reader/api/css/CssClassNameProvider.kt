package app.smallthings.email.feature.mail.message.reader.api.css

import app.smallthings.email.core.common.mail.html.HtmlSettings

/**
 * Provides CSS class names used for styling the message viewer.
 *
 * This allows for a consistent and centralized way to manage the class names
 * used in the HTML of the message display, making it easier to style and
 * maintain.
 */
interface CssClassNameProvider {
    /**
     * The class name used to namespace all CSS rules to avoid conflicts with message content.
     *
     * This class should be applied to a high-level container element wrapping the entire message view.
     */
    val defaultNamespaceClassName: String

    /** Shared by the quoted text writer and the reader stylesheet. */
    val blockquoteDefaultBorderLeftColor: String
        get() = "--${defaultNamespaceClassName}__blockquote-default-border-color"

    /**
     * The class name for the root element of the message content. This is typically the `<body>` tag.
     */
    val rootClassName: String

    /**
     * The class name for the main content block of the message viewer.
     */
    val mainContentClassName: String

    /**
     * The class name for the `<pre>` tag that wraps plain text messages to preserve formatting.
     */
    val plainTextMessagePreClassName: String

    /**
     * The class name used to style email signatures.
     */
    val signatureClassName: String
}

/**
 * Provides CSS styles to be injected into the message viewer's web view.
 *
 * This sealed interface serves as a common type for different CSS style providers.
 * Each implementation is responsible for a specific part of the message styling,
 * such as global styles, signature styles, or plain text formatting.
 */
sealed interface CssStyleProvider {
    /**
     * The CSS style tag with its content as a string.
     *
     * This string should contain valid CSS rules that can be injected into an HTML document (e.g., a message view).
     *
     * Example:
     * ```
     * "body { color: red; } a { text-decoration: none; }"
     * ```
     */
    val style: String

    fun interface Factory {
        fun create(htmlSettings: HtmlSettings): CssStyleProvider
    }
}

/**
 * Provides CSS styles that are applied to the entire message view.
 *
 * This is used for global styles that affect the overall appearance of the email content,
 * such as font size, colors, and layout adjustments for the entire message body.
 */
interface GlobalCssStyleProvider : CssStyleProvider {
    fun interface Factory : CssStyleProvider.Factory
}

/** CSS for the reader's generated plain-text container and signature. */
interface GeneratedMessageCssStyleProvider : CssStyleProvider {
    fun interface Factory : CssStyleProvider.Factory
}
