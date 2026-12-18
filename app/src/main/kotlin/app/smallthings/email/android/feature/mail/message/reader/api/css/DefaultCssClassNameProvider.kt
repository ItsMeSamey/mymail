package app.smallthings.email.android.feature.mail.message.reader.api.css

import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot

class DefaultCssClassNameProvider(
    featureFlagProvider: FeatureFlagProvider,
    override val defaultNamespaceClassName: String,
) : CssClassNameProvider {
    // Koin owns one immutable namespace. Share the two settings-independent
    // templates across extractors without retaining any account or document.
    internal val globalStyle by lazy { MessageHtmlThemeSlot.globalStyle(this) }
    internal val generatedStyle by lazy { MessageHtmlThemeSlot.generatedStyle(this) }

    override val rootClassName: String = "${defaultNamespaceClassName}__message-viewer"
    override val mainContentClassName: String = "${defaultNamespaceClassName}__main-content"
    override val plainTextMessagePreClassName: String =
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
            "${defaultNamespaceClassName}__plain-text-message-pre"
        } else {
            // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
            HtmlConverter.LEGACY_MAIL_CSS_CLASS
        }
    override val signatureClassName: String =
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
            "${defaultNamespaceClassName}__signature"
        } else {
            // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
            HtmlConverter.SIGNATURE_CLASS
        }
}
