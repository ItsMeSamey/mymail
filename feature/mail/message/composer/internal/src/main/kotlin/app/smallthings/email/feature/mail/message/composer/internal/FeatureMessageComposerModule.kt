package app.smallthings.email.feature.mail.message.composer.internal

import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory
import app.smallthings.email.feature.mail.message.composer.html.MessageComposerHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.composer.internal.dialog.SentFolderNotFoundConfirmationDialogFragment
import app.smallthings.email.feature.mail.message.composer.internal.html.DefaultMessageComposerHtmlSettingsProvider
import app.smallthings.email.feature.mail.message.composer.internal.signature.DefaultHtmlSignatureSanitizer
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer
import org.koin.dsl.module

val featureMessageComposerModule = module {
    factory<SentFolderNotFoundConfirmationDialogFragmentFactory> {
        SentFolderNotFoundConfirmationDialogFragment.Factory
    }
    factory<MessageComposerHtmlSettingsProvider> {
        DefaultMessageComposerHtmlSettingsProvider(themeManager = get())
    }
    single<HtmlSignatureSanitizer> { DefaultHtmlSignatureSanitizer() }
}
