package app.smallthings.email.app.composition.feature.mail

import app.smallthings.email.feature.mail.message.export.DefaultMessageFileNameSuggester
import app.smallthings.email.feature.mail.message.export.MessageExporter
import app.smallthings.email.feature.mail.message.export.MessageFileNameSuggester
import app.smallthings.email.feature.mail.message.export.eml.EmlMessageExporter
import app.smallthings.email.feature.mail.message.reader.impl.inject.featureMessageReaderModule
import org.koin.dsl.module

internal val mailCompositionModule = module {
    includes(featureMessageReaderModule)

    single<MessageFileNameSuggester> { DefaultMessageFileNameSuggester() }
    single<MessageExporter> { EmlMessageExporter(fileManager = get()) }
}
