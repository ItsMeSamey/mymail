package app.smallthings.email.core.configstore

import app.smallthings.email.core.configstore.backend.ConfigBackend
import app.smallthings.email.core.configstore.backend.ConfigBackendProvider

internal class FakeConfigBackendProvider(private val backend: ConfigBackend) : ConfigBackendProvider {
    override fun provide(id: ConfigId): ConfigBackend = backend
}
