package app.smallthings.email.feature.mail.message.reader.impl.inject

import app.smallthings.email.core.common.inject.factoryListOf
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.GlobalCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.PlainTextMessagePreElementCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.SignatureCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.impl.css.DefaultCssVariableNameProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.DefaultGlobalCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.DefaultPlainTextMessagePreElementCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.DefaultSignatureCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.LegacyGlobalCssStyleProvider
import app.smallthings.email.feature.mail.message.reader.impl.html.DefaultMessageReaderHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.reader.impl.ui.MailPart
import app.smallthings.email.feature.mail.message.reader.impl.ui.MessageReaderViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.koin.core.module.Module

val featureMessageReaderModule = module {
    factory<MessageReaderHtmlSettingsProvider> { DefaultMessageReaderHtmlSettingsProvider(get(), get()) }
    single<CssVariableNameProvider> { DefaultCssVariableNameProvider(get()) }
    factory<GlobalCssStyleProvider.Factory> {
        val featureFlagProvider = get<FeatureFlagProvider>()
        if (featureFlagProvider.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled()) {
            DefaultGlobalCssStyleProvider.Factory(
                cssClassNameProvider = get(),
                cssVariableNameProvider = get(),
            )
        } else {
            // TODO(#10498): Remove when UseNewMessageReaderCssStyles is no longer required
            LegacyGlobalCssStyleProvider.Factory()
        }
    }
    factory<SignatureCssStyleProvider.Factory> { DefaultSignatureCssStyleProvider.Factory(get()) }
    factory<PlainTextMessagePreElementCssStyleProvider.Factory> {
        DefaultPlainTextMessagePreElementCssStyleProvider.Factory(cssClassNameProvider = get())
    }
    factoryListOf(
        { get<GlobalCssStyleProvider.Factory>() },
        { get<SignatureCssStyleProvider.Factory>() },
        { get<PlainTextMessagePreElementCssStyleProvider.Factory>() },
    )

    includes(platformMessageReaderModule())

    viewModel<MessageReaderViewContract.ViewModel<MailPart>> {
        MessageReaderViewModel(attachmentViewInfoMapper = get())
    }
}

internal expect fun platformMessageReaderModule(): Module
