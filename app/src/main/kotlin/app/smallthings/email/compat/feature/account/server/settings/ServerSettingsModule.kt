package app.smallthings.email.compat.feature.account.server.settings

import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureAccountServerSettingsModule: Module = module {
    viewModel {
        IncomingServerSettingsViewModel(
            mode = InteractionMode.Create,
            accountStateRepository = get(),
        )
    }

    viewModel {
        OutgoingServerSettingsViewModel(
            mode = InteractionMode.Create,
            accountStateRepository = get(),
        )
    }
}
