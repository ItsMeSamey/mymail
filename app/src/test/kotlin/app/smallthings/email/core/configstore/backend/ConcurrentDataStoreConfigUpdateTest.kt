package app.smallthings.email.core.configstore.backend

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.smallthings.email.core.configstore.ConfigId
import app.smallthings.email.core.configstore.ConfigKey
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.Before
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

class DataStoreConfigBackendFactoryTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var fileLocation: File

    @Before
    fun setUp() {
        fileLocation = tempFolder.newFolder()
    }

    @Test
    fun `create should return DefaultDataStoreConfigBackend`() {
        // Arrange
        val fileManager = FakeConfigBackendFileManager(fileLocation)
        val testSubject = DataStoreConfigBackendFactory(fileManager)
        val configId = ConfigId("test_backend", "test_feature")

        // Act
        val result = testSubject.create(configId)

        // Assert
        assertThat(result).isInstanceOf(DefaultDataStoreConfigBackend::class.java)
    }

    @Test
    fun `create should use file manager to get file path`() = runTest {
        // Arrange
        val fileManager = FakeConfigBackendFileManager(fileLocation)
        val testSubject = DataStoreConfigBackendFactory(fileManager)
        val configId = ConfigId("test_backend", "test_feature")

        // Act
        val dataStore = testSubject.create(configId)
        dataStore.clear()

        // Assert
        assertThat(fileManager.lastRequestedFileName).isEqualTo("test_backend.preferences_pb")
    }

    private class FakeConfigBackendFileManager(private val fileLocation: File) : ConfigBackendFileManager {
        var lastRequestedFileName: String? = null

        override fun getFilePath(backendFileName: String): String {
            lastRequestedFileName = backendFileName
            return fileLocation.resolve(backendFileName).absolutePath
        }
    }
}

class DefaultDataStoreConfigBackendTest {

    private lateinit var testSubject: DefaultDataStoreConfigBackend
    private lateinit var fakeDataStore: FakeDataStore

    @Before
    fun setUp() {
        fakeDataStore = FakeDataStore()
        testSubject = DefaultDataStoreConfigBackend(fakeDataStore)
    }

    @Test
    fun `read should return empty config when preferences are empty`() = runTest {
        // Arrange
        val keys = listOf(
            ConfigKey.StringKey("string_key"),
            ConfigKey.IntKey("int_key"),
        )

        // Act
        val result = testSubject.read(keys).first()

        // Assert
        assertThat(result[keys[0]]).isNull()
        assertThat(result[keys[1]]).isNull()
    }

    @Test
    fun `read should return config with values from preferences`() = runTest {
        // Arrange
        val stringKey = ConfigKey.StringKey("string_key")
        val intKey = ConfigKey.IntKey("int_key")
        val booleanKey = ConfigKey.BooleanKey("boolean_key")
        val longKey = ConfigKey.LongKey("long_key")
        val floatKey = ConfigKey.FloatKey("float_key")
        val doubleKey = ConfigKey.DoubleKey("double_key")

        val keys = listOf(stringKey, intKey, booleanKey, longKey, floatKey, doubleKey)

        fakeDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                this[stringPreferencesKey("string_key")] = "string value"
                this[intPreferencesKey("int_key")] = 123
                this[booleanPreferencesKey("boolean_key")] = true
                this[longPreferencesKey("long_key")] = 456L
                this[floatPreferencesKey("float_key")] = 789.0f
                this[doublePreferencesKey("double_key")] = 101.0
            }
        }

        // Act
        val result = testSubject.read(keys).first()

        // Assert
        assertThat(result[stringKey]).isEqualTo("string value")
        assertThat(result[intKey]).isEqualTo(123)
        assertThat(result[booleanKey]).isEqualTo(true)
        assertThat(result[longKey]).isEqualTo(456L)
        assertThat(result[floatKey]).isEqualTo(789.0f)
        assertThat(result[doubleKey]).isEqualTo(101.0)
    }

    @Test
    fun `update should store values in preferences`() = runTest {
        // Arrange
        val stringKey = ConfigKey.StringKey("string_key")
        val intKey = ConfigKey.IntKey("int_key")
        val keys = listOf(stringKey, intKey)

        // Act
        testSubject.update(keys) { config ->
            config.apply {
                this[stringKey] = "updated string"
                this[intKey] = 456
            }
        }

        // Assert
        val preferences = fakeDataStore.data.first()
        assertThat(preferences[stringPreferencesKey("string_key")]).isEqualTo("updated string")
        assertThat(preferences[intPreferencesKey("int_key")]).isEqualTo(456)
    }

    @Test
    fun `update with empty keys should not change preferences`() = runTest {
        // Arrange
        fakeDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                this[stringPreferencesKey("string_key")] = "initial value"
            }
        }

        // Act
        testSubject.update(emptyList()) { config ->
            config.apply {
                this[ConfigKey.StringKey("string_key")] = "updated value"
            }
        }

        // Assert
        val preferences = fakeDataStore.data.first()
        assertThat(preferences[stringPreferencesKey("string_key")]).isEqualTo("initial value")
    }

    @Test
    fun `clear should remove all preferences`() = runTest {
        // Arrange
        fakeDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                this[stringPreferencesKey("string_key")] = "string value"
                this[intPreferencesKey("int_key")] = 123
            }
        }

        // Act
        testSubject.clear()

        // Assert
        val preferences = fakeDataStore.data.first()
        assertThat(preferences.asMap().isEmpty()).isEqualTo(true)
    }

    @Test
    fun `readVersion should return 0 when version key is not set`() = runTest {
        // Act
        val version = testSubject.readVersion("version_key")

        // Assert
        assertThat(version).isEqualTo(0)
    }

    @Test
    fun `readVersion should return stored version`() = runTest {
        // Arrange
        fakeDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                this[intPreferencesKey("version_key")] = 5
            }
        }

        // Act
        val version = testSubject.readVersion("version_key")

        // Assert
        assertThat(version).isEqualTo(5)
    }

    @Test
    fun `writeVersion should store version in preferences`() = runTest {
        // Act
        testSubject.writeVersion("version_key", 10)

        // Assert
        val preferences = fakeDataStore.data.first()
        assertThat(preferences[intPreferencesKey("version_key")]).isEqualTo(10)
    }

    @Test
    fun `removeKeys should delete specified keys from preferences`() = runTest {
        // Arrange
        val stringKey = ConfigKey.StringKey("string_key")
        val booleanKey = ConfigKey.BooleanKey("boolean_key")

        fakeDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply {
                this[stringPreferencesKey("string_key")] = "string value"
                this[intPreferencesKey("int_key")] = 123
                this[booleanPreferencesKey("boolean_key")] = true
            }
        }

        // Act
        testSubject.removeKeys(setOf(stringKey, booleanKey))

        // Assert
        val preferences = fakeDataStore.data.first()
        assertThat(preferences[stringPreferencesKey("string_key")]).isNull()
        assertThat(preferences[booleanPreferencesKey("boolean_key")]).isNull()
        assertThat(preferences[intPreferencesKey("int_key")]).isEqualTo(123)
    }

    private class FakeDataStore : DataStore<Preferences> {
        private val emptyPreferences = emptyPreferences()
        private val dataFlow = MutableStateFlow(emptyPreferences)

        override val data: Flow<Preferences> = dataFlow

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val newData = transform(dataFlow.value)
            dataFlow.value = newData
            return newData
        }
    }
}

/**
 * Implementation of [ConfigBackendFileManager] for JVM platforms.
 *
 * This class provides a way to manage file paths for configuration backends in a JVM environment.
 *
 * @property workDirectory The directory where backend files are stored.
 */
class JvmConfigBackendFileManager(
    private val workDirectory: File,
) : ConfigBackendFileManager {
    override fun getFilePath(backendFileName: String): String {
        return File(workDirectory, backendFileName).absolutePath
    }
}
