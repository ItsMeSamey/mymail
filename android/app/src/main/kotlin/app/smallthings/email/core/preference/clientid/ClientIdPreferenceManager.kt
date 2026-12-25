package app.smallthings.email.core.preference.clientid

import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.clientid.ClientIdPreference.Companion.EMAIL_MOBILE_KEY
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface ClientIdPreferenceManager : PreferenceManager<ClientIdPreference>

class DefaultClientIdPreferenceManager(
    private val storageProvider: StorageProvider,
    preferenceChangeBroker: PreferenceChangeBroker,
) : ClientIdPreferenceManager, PreferenceChangeSubscriber {

    private val configState = MutableStateFlow(readConfig())

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): ClientIdPreference = configState.value

    override fun getConfigFlow(): StateFlow<ClientIdPreference> = configState.asStateFlow()

    override fun save(config: ClientIdPreference) {
        val validConfig = config.copy(presetKey = validatedKey(config.presetKey))
        writeConfig(validConfig)
        configState.value = validConfig
    }

    override fun receive(scope: PreferenceScope) {
        if (scope == PreferenceScope.ALL || scope == PreferenceScope.PRIVACY) {
            configState.value = readConfig()
        }
    }

    private fun readConfig(): ClientIdPreference {
        val storage = storageProvider.storage
        return ClientIdPreference(
            presetKey = validatedKey(storage.getStringOrDefault(PRESET_KEY, EMAIL_MOBILE_KEY)),
        )
    }

    private fun validatedKey(key: String): String = when (key) {
        ClientIdPreference.EMAIL_MOBILE_KEY, ClientIdPreference.EMAIL_DESKTOP_KEY -> key
        else -> EMAIL_MOBILE_KEY
    }

    private fun writeConfig(config: ClientIdPreference) {
        storageProvider.createStorageEditor()
            .putString(PRESET_KEY, config.presetKey)
            .commit()
    }

    private companion object {
        const val PRESET_KEY = "client_id_preset_key"
    }
}
