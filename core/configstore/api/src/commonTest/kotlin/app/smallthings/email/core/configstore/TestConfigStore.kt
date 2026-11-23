package app.smallthings.email.core.configstore

import app.smallthings.email.core.configstore.backend.ConfigBackendProvider

internal class TestConfigStore(
    provider: ConfigBackendProvider,
    definition: ConfigDefinition<TestConfig>,
) : BaseConfigStore<TestConfig>(provider, definition)
