package app.smallthings.email.app.composition.core

import app.smallthings.email.app.composition.core.configstore.configStoreCompositionModule
import app.smallthings.email.app.composition.core.file.fileCompositionModule
import app.smallthings.email.app.composition.core.logging.loggingCompositionModule
import org.koin.dsl.module

internal val coreCompositionModule = module {
    includes(
        configStoreCompositionModule,
        fileCompositionModule,
        loggingCompositionModule,
    )
}
