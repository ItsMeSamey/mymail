package app.smallthings.email.core.configstore.backend

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.configstore.ConfigKey
import okio.Path.Companion.toPath
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConcurrentDataStoreConfigUpdateTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `concurrent transforms preserve both changes to one stored value`() = runTest {
        val store = PreferenceDataStoreFactory.createWithPath(scope = backgroundScope) {
            temporaryFolder.root.resolve("config.preferences_pb").absolutePath.toPath()
        }
        val submitted = Channel<Unit>(capacity = 2)
        val commit = CompletableDeferred<Unit>()
        val gatedStore = object : DataStore<Preferences> by store {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                // Both callers reach the write boundary before either can enter the real DataStore.
                submitted.send(Unit)
                commit.await()
                return store.updateData(transform)
            }
        }
        val backend = DefaultDataStoreConfigBackend(gatedStore)
        val counter = ConfigKey.IntKey("counter")

        val requests = List(2) {
            async {
                backend.update(listOf(counter)) { config ->
                    config.apply { this[counter] = (this[counter] ?: 0) + 1 }
                }
            }
        }
        repeat(2) { submitted.receive() }
        commit.complete(Unit)
        requests.forEach { it.await() }

        assertThat(backend.read(listOf(counter)).first()[counter]).isEqualTo(2)
    }
}
