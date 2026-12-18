package app.smallthings.email.core.preference.clientid

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.preference.DefaultPreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

class DefaultClientIdPreferenceManagerTest {
    @Test
    fun `unknown imported profile falls back to mobile`() {
        val provider = TestStorageProvider("unknown")
        val manager = manager(provider)
        assertThat(manager.getConfig().presetKey).isEqualTo(ClientIdPreference.EMAIL_MOBILE_KEY)
    }

    @Test
    fun `desktop choice is persisted and observed immediately`() {
        val provider = TestStorageProvider()
        val manager = manager(provider)
        manager.save(ClientIdPreference(ClientIdPreference.EMAIL_DESKTOP_KEY))
        assertThat(manager.getConfigFlow().value.presetKey).isEqualTo(ClientIdPreference.EMAIL_DESKTOP_KEY)
        assertThat(provider.storage.getStringOrDefault(KEY, "")).isEqualTo(ClientIdPreference.EMAIL_DESKTOP_KEY)
    }

    @Test
    fun `settings import reloads the identity of an existing manager`() {
        val provider = TestStorageProvider()
        val manager = manager(provider)
        provider.values[KEY] = ClientIdPreference.EMAIL_DESKTOP_KEY
        manager.receive(PreferenceScope.ALL)
        assertThat(manager.getConfig().presetKey).isEqualTo(ClientIdPreference.EMAIL_DESKTOP_KEY)
    }

    private fun manager(provider: StorageProvider) = DefaultClientIdPreferenceManager(
        storageProvider = provider,
        preferenceChangeBroker = DefaultPreferenceChangeBroker(),
    )

    private class TestStorageProvider(key: String = ClientIdPreference.EMAIL_MOBILE_KEY) : StorageProvider {
        val values = mutableMapOf(KEY to key)
        override val storage: Storage
            get() = InMemoryStorage(values.toMap(), TestLogger())

        override fun createStorageEditor(): StorageEditor = object : StorageEditor {
            private val pending = values.toMutableMap()
            override fun putString(key: String, value: String?): StorageEditor = apply {
                if (value == null) pending.remove(key) else pending[key] = value
            }
            override fun commit(): Boolean {
                values.clear()
                values.putAll(pending)
                return true
            }
            override fun putBoolean(key: String, value: Boolean): StorageEditor = putString(key, value.toString())
            override fun putInt(key: String, value: Int): StorageEditor = putString(key, value.toString())
            override fun putLong(key: String, value: Long): StorageEditor = putString(key, value.toString())
            override fun remove(key: String): StorageEditor = putString(key, null)
        }
    }

    private companion object {
        const val KEY = "client_id_preset_key"
    }
}
