package app.smallthings.email.legacy.message.html

import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider

class HtmlProcessorFactory(
    private val featureFlagProvider: FeatureFlagProvider,
    private val cssClassNameProvider: CssClassNameProvider,
    private val displayHtmlFactory: DisplayHtmlFactory,
) {
    fun create(settings: HtmlSettings): HtmlProcessor {
        val displayHtml = displayHtmlFactory.create(settings)
        val customClasses =
            if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
                setOf(cssClassNameProvider.rootClassName, cssClassNameProvider.mainContentClassName)
            } else {
                // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
                emptySet()
            }
        return HtmlProcessor(customClasses, displayHtml)
    }
}
