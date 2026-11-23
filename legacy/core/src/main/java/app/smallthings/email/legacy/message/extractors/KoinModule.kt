package app.smallthings.email.legacy.message.extractors

import org.koin.dsl.module

val extractorModule = module {
    single { AttachmentInfoExtractor(get()) }
    single { TextPartFinder() }
    single { BasicPartInfoExtractor() }
}
