package app.smallthings.email.core.featureflag.provider

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.TestingFeatureFlagKey
import app.smallthings.email.core.featureflag.data.FeatureFlagCatalogDataSource
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.ARCHIVE_MARKS_AS_READ
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML
import app.smallthings.email.core.featureflag.model.AppVariantOverridesRawType
import app.smallthings.email.core.featureflag.model.BaseAppVariantOverrides
import app.smallthings.email.core.featureflag.model.FeatureFlagCatalog
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.model.FlagRegistry
import app.smallthings.email.core.featureflag.model.FlagRegistryOverride
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider.State
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext.Value
import app.smallthings.email.core.featureflag.provider.context.ImmutableFeatureFlagContext

@OptIn(ExperimentalCoroutinesApi::class)
class BundledCatalogFeatureFlagProviderTest {

    @Test
    fun `state resolves only after publishing flags from a delayed catalog`() = runTest(UnconfinedTestDispatcher()) {
        val loaded = CompletableDeferred<FeatureFlagCatalog>()
        val testSubject = createTestSubject(suspendingDataSource { loaded.await() })
        val resultAtResolution = CompletableDeferred<FeatureFlagResult>()
        backgroundScope.launch {
            testSubject.state.collect { state ->
                if (state == State.Resolved) {
                    resultAtResolution.complete(testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML))
                }
            }
        }

        val initialization = launch(start = CoroutineStart.UNDISPATCHED) {
            testSubject.initialize(initialContext = context())
        }

        assertThat(testSubject.state.value).isEqualTo(State.Initializing)
        assertThat(testSubject.defaults()).isEmpty()
        loaded.complete(catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true))))

        initialization.join()
        assertThat(resultAtResolution.await()).isEqualTo(FeatureFlagResult.Enabled)
    }

    @Test
    fun `malformed catalog releases startup with no flags`() = runTest(UnconfinedTestDispatcher()) {
        val testSubject = createTestSubject(suspendingDataSource { throw SerializationException("invalid fixture") })

        testSubject.initialize(initialContext = context())

        assertThat(testSubject.state.value).isEqualTo(State.Resolved)
        assertThat(testSubject.defaults()).isEmpty()
    }

    @Test
    fun `cancelled catalog load releases provider state and propagates cancellation`() =
        runTest(UnconfinedTestDispatcher()) {
            val loading = CompletableDeferred<FeatureFlagCatalog>()
            val testSubject = createTestSubject(suspendingDataSource { loading.await() })

            val initialization = launch(start = CoroutineStart.UNDISPATCHED) {
                testSubject.initialize(initialContext = context())
            }
            initialization.cancel()
            initialization.join()

            assertThat(initialization.isCancelled).isEqualTo(true)
            assertThat(testSubject.state.value).isEqualTo(State.Resolved)
            assertThat(testSubject.defaults()).isEmpty()
        }

    private fun suspendingDataSource(readCatalog: suspend () -> FeatureFlagCatalog): FeatureFlagCatalogDataSource =
        object : FeatureFlagCatalogDataSource {
            override fun observe(): Flow<FeatureFlagCatalog> = emptyFlow()
            override suspend fun load(): FeatureFlagCatalog = readCatalog()
        }

    @Test
    fun `provide should return Enabled when the catalog default is true`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject(
            catalog = catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true))),
        )
        testSubject.initialize(initialContext = context())

        // Act
        val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

        // Assert
        assertThat(result).isEqualTo(FeatureFlagResult.Enabled)
    }

    @Test
    fun `provide should return Disabled when the catalog default is false`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject(
            catalog = catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = false))),
        )
        testSubject.initialize(initialContext = context())

        // Act
        val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

        // Assert
        assertThat(result).isEqualTo(FeatureFlagResult.Disabled)
    }

    @Test
    fun `provide should return Enabled when the build type override enables a disabled default`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = false)),
                    emailOverrides = mapOf(DEBUG to mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)),
                ),
            )
            testSubject.initialize(initialContext = context(app = EMAIL, buildType = DEBUG))

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Enabled)
        }

    @Test
    fun `provide should return Disabled when the build type override disables an enabled default`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true)),
                    k9Overrides = mapOf(RELEASE to mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to false)),
                ),
            )
            testSubject.initialize(initialContext = context(app = LegacyMail, buildType = RELEASE))

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Disabled)
        }

    @Test
    fun `provide should return the default when the catalog has no override for the current build type`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = false)),
                    emailOverrides = mapOf(DEBUG to mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)),
                ),
            )
            testSubject.initialize(initialContext = context(app = EMAIL, buildType = BETA))

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Disabled)
        }

    @Test
    fun `provide should return the default when the build type override map is empty`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true)),
                    emailOverrides = mapOf(RELEASE to emptyMap()),
                ),
            )
            testSubject.initialize(initialContext = context(app = EMAIL, buildType = RELEASE))

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Enabled)
        }

    @Test
    fun `provide should return the default when the context has no app and build type attributes`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = false)),
                    emailOverrides = mapOf(DEBUG to mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)),
                ),
            )
            testSubject.initialize(initialContext = ImmutableFeatureFlagContext(targetingKey = TARGETING_KEY))

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Disabled)
        }

    @Test
    fun `provide should return Unavailable when the key is not in the catalog`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true))),
            )
            testSubject.initialize(initialContext = context())

            // Act
            val result = testSubject.provide(TestingFeatureFlagKey("unknown_feature_flag"))

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Unavailable)
        }

    @Test
    fun `defaults should return every catalog flag with the build type overrides applied`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                catalog = catalog(
                    flags = listOf(
                        ARCHIVE_MARKS_AS_READ.toFlagRegistry(default = true),
                        MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = false),
                        DISPLAY_IN_APP_NOTIFICATIONS.toFlagRegistry(default = true),
                    ),
                    emailOverrides = mapOf(
                        DEBUG to mapOf(
                            MESSAGE_VIEW_ACTION_EXPORT_EML.key to true,
                            DISPLAY_IN_APP_NOTIFICATIONS.key to false,
                        ),
                    ),
                ),
            )
            testSubject.initialize(initialContext = context(app = EMAIL, buildType = DEBUG))

            // Act
            val result = testSubject.defaults()

            // Assert
            assertThat(result).containsOnly(
                ARCHIVE_MARKS_AS_READ.key to true,
                MESSAGE_VIEW_ACTION_EXPORT_EML.key to true,
                DISPLAY_IN_APP_NOTIFICATIONS.key to false,
            )
        }

    @Test
    fun `defaults should be empty when the catalog was never loaded`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject(
            catalog = catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true))),
        )

        // Act
        val result = testSubject.defaults()

        // Assert
        assertThat(result).isEmpty()
    }

    @Test
    fun `initialize should load the catalog only once`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val dataSource = FakeFeatureFlagCatalogDataSource(
            catalog = catalog(flags = listOf(MESSAGE_VIEW_ACTION_EXPORT_EML.toFlagRegistry(default = true))),
        )
        val testSubject = createTestSubject(dataSource = dataSource)
        testSubject.initialize(initialContext = context())

        // Act
        repeat(times = 5) { testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML) }
        testSubject.defaults()

        // Assert
        assertThat(dataSource.loadCount).isEqualTo(1)
    }

    private fun createTestSubject(
        catalog: FeatureFlagCatalog,
    ): BundledCatalogFeatureFlagProvider = createTestSubject(FakeFeatureFlagCatalogDataSource(catalog))

    private fun createTestSubject(
        dataSource: FeatureFlagCatalogDataSource,
    ): BundledCatalogFeatureFlagProvider = BundledCatalogFeatureFlagProvider(
        dataSource = dataSource,
        logger = TestLogger(),
    )

    private companion object {
        const val CATALOG_VERSION = "2026-07-30.1"
        const val TARGETING_KEY = "targeting-key"
        const val EMAIL = "email"
        const val LegacyMail = "k9"
        const val DEBUG = "debug"
        const val BETA = "beta"
        const val RELEASE = "release"

        fun FeatureFlagKey.toFlagRegistry(default: Boolean): FlagRegistry = FlagRegistry(key = key, default = default)

        fun catalog(
            flags: List<FlagRegistry>,
            emailOverrides: Map<String, FlagOverrides> = emptyMap(),
            k9Overrides: Map<String, FlagOverrides> = emptyMap(),
        ): FeatureFlagCatalog = FeatureFlagCatalog(
            version = CATALOG_VERSION,
            flags = flags,
            overrides = FlagRegistryOverride(
                k9 = FakeAppVariantOverrides(k9Overrides),
                email = FakeAppVariantOverrides(emailOverrides),
            ),
        )

        fun context(
            app: String = EMAIL,
            buildType: String = DEBUG,
        ): FeatureFlagContext = ImmutableFeatureFlagContext(
            targetingKey = TARGETING_KEY,
            attributes = mapOf(
                "app" to Value.String(app),
                "build_type" to Value.String(buildType),
            ),
        )
    }
}

/**
 * Counts how often the catalog is actually collected, so tests can assert the provider caches the
 * resolved flags instead of re-reading the catalog on every [BundledCatalogFeatureFlagProvider.provide].
 */
private class FakeFeatureFlagCatalogDataSource(
    private val catalog: FeatureFlagCatalog,
) : FeatureFlagCatalogDataSource {
    var loadCount: Int = 0
        private set

    override fun observe(): Flow<FeatureFlagCatalog> = emptyFlow()

    override suspend fun load(): FeatureFlagCatalog {
        loadCount++
        return catalog
    }
}

private class FakeAppVariantOverrides(wrapper: AppVariantOverridesRawType) : BaseAppVariantOverrides(wrapper)
