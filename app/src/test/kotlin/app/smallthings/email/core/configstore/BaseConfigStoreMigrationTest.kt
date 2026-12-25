package app.smallthings.email.core.configstore

import app.smallthings.email.core.configstore.backend.ConfigBackend
import app.smallthings.email.core.configstore.backend.ConfigBackendProvider
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class BaseConfigStoreMigrationTest {

    @Test
    fun `should apply migration when version is updated`() = runTest {
        // Arrange
        val initialConfig = TestConfig("initial", 100)
        val migratedConfig = TestConfig("migrated", 200)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()

        // Create a test migration that updates the config
        val migration = object : ConfigMigration {
            override suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult {
                val updated = Config().apply {
                    this[mapper.stringKey] = migratedConfig.stringValue
                    this[mapper.intKey] = migratedConfig.intValue
                }
                return ConfigMigrationResult.Migrated(updated)
            }
        }

        // Create a config definition with version 2 and our test migration
        val definition = TestConfigDefinition(mapper, initialConfig, version = 2, migration = migration)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return initial config with version 1
        val initialConfigData = Config().apply {
            this[mapper.stringKey] = initialConfig.stringValue
            this[mapper.intKey] = initialConfig.intValue
        }
        backend.setConfig(initialConfigData)

        // Act
        val result = testSubject.config.first()

        // Assert
        assertThat(result.stringValue).isEqualTo(migratedConfig.stringValue)
        assertThat(result.intValue).isEqualTo(migratedConfig.intValue)

        // Verify version was updated
        val versionKey = "_version_test_backend_test_feature"
        assertThat(backend.readVersion(versionKey)).isEqualTo(2)
    }

    @Test
    fun `should remove keys when migration specifies keys to remove`() = runTest {
        // Arrange
        val initialConfig = TestConfig("initial", 100)
        val migratedConfig = TestConfig("migrated", 200)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()

        // Create a test migration that updates the config and removes keys
        val migration = object : ConfigMigration {
            override suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult {
                val updated = Config().apply {
                    this[mapper.stringKey] = migratedConfig.stringValue
                    this[mapper.intKey] = migratedConfig.intValue
                }
                return ConfigMigrationResult.Migrated(updated, setOf(mapper.intKey))
            }
        }

        // Create a config definition with version 2 and our test migration
        val definition = TestConfigDefinition(mapper, initialConfig, version = 2, migration = migration)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return initial config with version 1
        val initialConfigData = Config().apply {
            this[mapper.stringKey] = initialConfig.stringValue
            this[mapper.intKey] = initialConfig.intValue
        }
        backend.setConfig(initialConfigData)

        // Act
        testSubject.config.first() // Trigger migration

        // Assert
        assertThat(backend.removedKeys.contains(mapper.intKey)).isTrue()
    }

    @Test
    fun `should not apply migration when version is current`() = runTest {
        // Arrange
        val initialConfig = TestConfig("initial", 100)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()

        // Create a test migration that should not be called
        var migrationCalled = false
        val migration = object : ConfigMigration {
            override suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult {
                migrationCalled = true
                return ConfigMigrationResult.NoOp
            }
        }

        // Create a config definition with version 1 and our test migration
        val definition = TestConfigDefinition(mapper, initialConfig, version = 1, migration = migration)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return initial config with version 1
        val initialConfigData = Config().apply {
            this[mapper.stringKey] = initialConfig.stringValue
            this[mapper.intKey] = initialConfig.intValue
        }
        backend.setConfig(initialConfigData)
        backend.writeVersion("_version_test_backend_test_feature", 1)

        // Act
        val result = testSubject.config.first()

        // Assert
        assertThat(result.stringValue).isEqualTo(initialConfig.stringValue)
        assertThat(result.intValue).isEqualTo(initialConfig.intValue)
        assertThat(migrationCalled).isEqualTo(false)
    }

    @Test
    fun `should apply NoOp migration when specified`() = runTest {
        // Arrange
        val initialConfig = TestConfig("initial", 100)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()

        // Create a test migration that returns NoOp
        val migration = object : ConfigMigration {
            override suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult {
                return ConfigMigrationResult.NoOp
            }
        }

        // Create a config definition with version 2 and our test migration
        val definition = TestConfigDefinition(mapper, initialConfig, version = 2, migration = migration)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return initial config with version 1
        val initialConfigData = Config().apply {
            this[mapper.stringKey] = initialConfig.stringValue
            this[mapper.intKey] = initialConfig.intValue
        }
        backend.setConfig(initialConfigData)

        // Act
        val result = testSubject.config.first()

        // Assert
        assertThat(result.stringValue).isEqualTo(initialConfig.stringValue)
        assertThat(result.intValue).isEqualTo(initialConfig.intValue)

        // Verify version was updated even though no migration was performed
        val versionKey = "_version_test_backend_test_feature"
        assertThat(backend.readVersion(versionKey)).isEqualTo(2)
    }
}

class BaseConfigStoreTest {

    @Test
    fun `config should return mapped value from backend`() = runTest {
        // Arrange
        val testConfig = TestConfig("test value", 123)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()
        val definition = TestConfigDefinition(mapper, testConfig)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return a config
        val config = Config().apply {
            this[mapper.stringKey] = testConfig.stringValue
            this[mapper.intKey] = testConfig.intValue
        }
        backend.setConfig(config)

        // Act
        val result = testSubject.config.first()

        // Assert
        assertThat(result.stringValue).isEqualTo(testConfig.stringValue)
        assertThat(result.intValue).isEqualTo(testConfig.intValue)
    }

    @Test
    fun `update should transform the config and store it in backend`() = runTest {
        // Arrange
        val initialConfig = TestConfig("initial", 100)
        val updatedConfig = TestConfig("updated", 200)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()
        val definition = TestConfigDefinition(mapper, initialConfig)
        val testSubject = TestConfigStore(provider, definition)

        // Set up backend to return initial config
        val initialConfigData = Config().apply {
            this[mapper.stringKey] = initialConfig.stringValue
            this[mapper.intKey] = initialConfig.intValue
        }
        backend.setConfig(initialConfigData)

        // Act
        testSubject.update { _ -> updatedConfig }

        // Assert
        val storedConfig = backend.getLastStoredConfig()
        assertThat(storedConfig[mapper.stringKey]).isEqualTo(updatedConfig.stringValue)
        assertThat(storedConfig[mapper.intKey]).isEqualTo(updatedConfig.intValue)
    }

    @Test
    fun `clear should clear the backend`() = runTest {
        // Arrange
        val testConfig = TestConfig("test value", 123)
        val backend = FakeConfigBackend()
        val provider = FakeConfigBackendProvider(backend)
        val mapper = TestConfigMapper()
        val definition = TestConfigDefinition(mapper, testConfig)
        val testSubject = TestConfigStore(provider, definition)

        // Act
        testSubject.clear()

        // Assert
        assertThat(backend.wasCleared).isEqualTo(true)
    }
}

class ConfigIdTest {

    @Test
    fun `should create ConfigId with valid backend and feature`() {
        // Arrange
        val backend = "valid_backend"
        val feature = "valid_feature"

        // Act
        val configId = ConfigId(backend, feature)

        // Assert
        assertThat(configId.backend).isEqualTo(backend)
        assertThat(configId.feature).isEqualTo(feature)
    }

    @Test
    fun `should throw IllegalArgumentException when backend is blank`() {
        // Arrange
        val backend = ""
        val feature = "valid_feature"

        // Act & Assert
        assertFailure {
            ConfigId(backend, feature)
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should throw IllegalArgumentException when feature is blank`() {
        // Arrange
        val backend = "valid_backend"
        val feature = ""

        // Act & Assert
        assertFailure {
            ConfigId(backend, feature)
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should throw IllegalArgumentException when backend contains invalid characters`() {
        // Arrange
        val backend = "invalid-backend"
        val feature = "valid_feature"

        // Act & Assert
        assertFailure {
            ConfigId(backend, feature)
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should throw IllegalArgumentException when feature contains invalid characters`() {
        // Arrange
        val backend = "valid_backend"
        val feature = "invalid-feature"

        // Act & Assert
        assertFailure {
            ConfigId(backend, feature)
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should allow alphanumeric characters and underscores in backend and feature`() {
        // Arrange
        val backend = "valid_backend_123"
        val feature = "valid_feature_456"

        // Act
        val configId = ConfigId(backend, feature)

        // Assert
        assertThat(configId.backend).isEqualTo(backend)
        assertThat(configId.feature).isEqualTo(feature)
    }
}

class ConfigKeyTest {

    @Test
    fun `BooleanKey should have correct name and type`() {
        // Arrange
        val name = "booleanKey"

        // Act
        val key = ConfigKey.BooleanKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.BooleanKey::class)
    }

    @Test
    fun `IntKey should have correct name and type`() {
        // Arrange
        val name = "intKey"

        // Act
        val key = ConfigKey.IntKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.IntKey::class)
    }

    @Test
    fun `StringKey should have correct name and type`() {
        // Arrange
        val name = "stringKey"

        // Act
        val key = ConfigKey.StringKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.StringKey::class)
    }

    @Test
    fun `LongKey should have correct name and type`() {
        // Arrange
        val name = "longKey"

        // Act
        val key = ConfigKey.LongKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.LongKey::class)
    }

    @Test
    fun `FloatKey should have correct name and type`() {
        // Arrange
        val name = "floatKey"

        // Act
        val key = ConfigKey.FloatKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.FloatKey::class)
    }

    @Test
    fun `DoubleKey should have correct name and type`() {
        // Arrange
        val name = "doubleKey"

        // Act
        val key = ConfigKey.DoubleKey(name)

        // Assert
        assertThat(key.name).isEqualTo(name)
        assertThat(key).isInstanceOf(ConfigKey.DoubleKey::class)
    }

    @Test
    fun `equals should return true for same key type and same name`() {
        val key1 = ConfigKey.StringKey("test")
        val key2 = ConfigKey.StringKey("test")

        assertThat(key1).isEqualTo(key2)
        assertThat(key1.hashCode()).isEqualTo(key2.hashCode())
    }

    @Test
    fun `equals should return false for different key type and same name`() {
        val key1 = ConfigKey.StringKey("test")
        val key2 = ConfigKey.IntKey("test")

        assertThat(key1).isNotEqualTo(key2)
    }

    @Test
    fun `equals should return false for same key type and different name`() {
        val key1 = ConfigKey.StringKey("test1")
        val key2 = ConfigKey.StringKey("test2")

        assertThat(key1).isNotEqualTo(key2)
    }

    @Test
    fun `toString should return correct representation`() {
        val key = ConfigKey.IntKey("myKey")

        assertThat(key.toString()).isEqualTo("IntKey(name='myKey')")
    }
}

class ConfigMapperTest {

    @Test
    fun `toConfig should map object to Config`() {
        // Arrange
        val testSubject = TestConfigMapper()
        val testObject = TestConfig("test value", 123)

        // Act
        val result = testSubject.toConfig(testObject)

        // Assert
        assertThat(result[testSubject.stringKey]).isEqualTo(testObject.stringValue)
        assertThat(result[testSubject.intKey]).isEqualTo(testObject.intValue)
    }

    @Test
    fun `fromConfig should map Config to object`() {
        // Arrange
        val testSubject = TestConfigMapper()
        val config = Config().apply {
            this[testSubject.stringKey] = "test value"
            this[testSubject.intKey] = 123
        }

        // Act
        val result = testSubject.fromConfig(config)

        // Assert
        assertThat(result?.stringValue).isEqualTo("test value")
        assertThat(result?.intValue).isEqualTo(123)
    }

    @Test
    fun `fromConfig should return null when required values are missing`() {
        // Arrange
        val testSubject = TestConfigMapper()
        val config = Config().apply {
            // Missing stringKey value
            this[testSubject.intKey] = 123
        }

        // Act
        val result = testSubject.fromConfig(config)

        // Assert
        assertThat(result).isNull()
    }
}

class ConfigTest {

    @Test
    fun `should return null when key is not set`() {
        // Arrange
        val config = Config()
        val key = ConfigKey.StringKey("test")

        // Act
        val result = config[key]

        // Assert
        assertThat(result).isNull()
    }

    @Test
    fun `should return value when key is set`() {
        // Arrange
        val config = Config()
        val key = ConfigKey.StringKey("test")
        val value = "value"
        config[key] = value

        // Act
        val result = config[key]

        // Assert
        assertThat(result).isEqualTo(value)
    }

    @Test
    fun `should update value when key is set`() {
        // Arrange
        val config = Config()
        val key = ConfigKey.StringKey("test")
        val initialValue = "initial"
        val updatedValue = "updated"
        config[key] = initialValue

        // Act
        config[key] = updatedValue
        val result = config[key]

        // Assert
        assertThat(result).isEqualTo(updatedValue)
    }

    @Test
    fun `should handle different key types`() {
        // Arrange
        val config = Config()
        val stringKey = ConfigKey.StringKey("string")
        val intKey = ConfigKey.IntKey("int")
        val booleanKey = ConfigKey.BooleanKey("boolean")
        val longKey = ConfigKey.LongKey("long")
        val floatKey = ConfigKey.FloatKey("float")
        val doubleKey = ConfigKey.DoubleKey("double")

        // Act
        config[stringKey] = "string value"
        config[intKey] = 123
        config[booleanKey] = true
        config[longKey] = 123L
        config[floatKey] = 123.45f
        config[doubleKey] = 123.45

        // Assert
        assertThat(config[stringKey]).isEqualTo("string value")
        assertThat(config[intKey]).isEqualTo(123)
        assertThat(config[booleanKey]).isEqualTo(true)
        assertThat(config[longKey]).isEqualTo(123L)
        assertThat(config[floatKey]).isEqualTo(123.45f)
        assertThat(config[doubleKey]).isEqualTo(123.45)
    }

    @Test
    fun `toMap should return a map of all entries`() {
        // Arrange
        val config = Config()
        val key1 = ConfigKey.StringKey("key1")
        val key2 = ConfigKey.IntKey("key2")
        config[key1] = "value1"
        config[key2] = 2

        // Act
        val map = config.toMap()

        // Assert
        assertThat(map.size).isEqualTo(2)
        assertThat(map[key1]).isEqualTo("value1")
        assertThat(map[key2]).isEqualTo(2)
    }

    @Test
    fun `copy should return a new instance with the same entries`() {
        // Arrange
        val config = Config()
        val key = ConfigKey.StringKey("key")
        config[key] = "value"

        // Act
        val copy = config.copy()

        // Assert
        assertThat(copy).isNotSameInstanceAs(config)
        assertThat(copy[key]).isEqualTo("value")
    }
}

internal class FakeConfigBackend : ConfigBackend {
    private val configFlow = MutableStateFlow(Config())
    private var lastStoredConfig: Config? = null
    private val versionMap = mutableMapOf<String, Int>()
    var wasCleared = false
    var removedKeys = mutableSetOf<ConfigKey<*>>()

    fun setConfig(config: Config) {
        configFlow.value = config
    }

    fun getLastStoredConfig(): Config {
        return lastStoredConfig ?: Config()
    }

    override fun read(keys: List<ConfigKey<*>>): Flow<Config> = configFlow

    override suspend fun update(keys: List<ConfigKey<*>>, transform: (Config) -> Config) {
        val newConfig = transform(configFlow.value)
        configFlow.value = newConfig
        lastStoredConfig = newConfig
    }

    override suspend fun clear() {
        configFlow.value = Config()
        versionMap.clear()
        wasCleared = true
    }

    override suspend fun readVersion(versionKey: String): Int {
        return versionMap[versionKey] ?: 0
    }

    override suspend fun writeVersion(versionKey: String, version: Int) {
        versionMap[versionKey] = version
    }

    override suspend fun removeKeys(keys: Set<ConfigKey<*>>) {
        val currentConfig = configFlow.value
        val entries = currentConfig.toMap().toMutableMap()
        keys.forEach { key -> entries.remove(key) }
        configFlow.value = Config(entries)
        removedKeys.addAll(keys)
    }
}

internal class FakeConfigBackendProvider(private val backend: ConfigBackend) : ConfigBackendProvider {
    override fun provide(id: ConfigId): ConfigBackend = backend
}

internal data class TestConfig(
    val stringValue: String,
    val intValue: Int,
)

internal class TestConfigDefinition(
    override val mapper: TestConfigMapper,
    override val defaultValue: TestConfig,
    override val version: Int = 1,
    override val migration: ConfigMigration = object : ConfigMigration {
        override suspend fun migrate(currentVersion: Int, newVersion: Int, current: Config): ConfigMigrationResult {
            return ConfigMigrationResult.NoOp
        }
    },
) : ConfigDefinition<TestConfig> {
    override val id: ConfigId = ConfigId("test_backend", "test_feature")
    override val keys: List<ConfigKey<*>> = listOf(
        mapper.stringKey,
        mapper.intKey,
    )
}

internal class TestConfigMapper : ConfigMapper<TestConfig> {
    val stringKey = ConfigKey.StringKey("string_key")
    val intKey = ConfigKey.IntKey("int_key")

    override fun toConfig(obj: TestConfig): Config {
        return Config().apply {
            this[stringKey] = obj.stringValue
            this[intKey] = obj.intValue
        }
    }

    override fun fromConfig(config: Config): TestConfig? {
        val stringValue = config[stringKey] ?: return null
        val intValue = config[intKey] ?: return null

        return TestConfig(
            stringValue = stringValue,
            intValue = intValue,
        )
    }
}

internal class TestConfigStore(
    provider: ConfigBackendProvider,
    definition: ConfigDefinition<TestConfig>,
) : BaseConfigStore<TestConfig>(provider, definition)
