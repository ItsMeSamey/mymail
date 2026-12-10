package app.smallthings.email.android.feature.mail.message.reader.api.css

import app.smallthings.email.legacy.message.html.EmailTextToHtml
import app.smallthings.email.legacy.message.html.SignatureWrapper
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider

class DefaultCssClassNameProvider(
    featureFlagProvider: FeatureFlagProvider,
    override val defaultNamespaceClassName: String,
) : CssClassNameProvider {
    override val rootClassName: String = "${defaultNamespaceClassName}__message-viewer"
    override val mainContentClassName: String = "${defaultNamespaceClassName}__main-content"
    override val plainTextMessagePreClassName: String =
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
            "${defaultNamespaceClassName}__plain-text-message-pre"
        } else {
            // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
            EmailTextToHtml.LEGACY_MAIL_CSS_CLASS
        }
    override val signatureClassName: String =
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
            "${defaultNamespaceClassName}__signature"
        } else {
            // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
            SignatureWrapper.CSS_CLASS
        }
}
