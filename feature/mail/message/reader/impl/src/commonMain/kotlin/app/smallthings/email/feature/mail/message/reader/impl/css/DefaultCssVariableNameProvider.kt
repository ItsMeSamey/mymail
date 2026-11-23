package app.smallthings.email.feature.mail.message.reader.impl.css

import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider

internal class DefaultCssVariableNameProvider(
    cssClassNameProvider: CssClassNameProvider,
) : CssVariableNameProvider {
    override val blockquoteDefaultBorderLeftColor: String =
        "--${cssClassNameProvider.defaultNamespaceClassName}__blockquote-default-border-color"
}
