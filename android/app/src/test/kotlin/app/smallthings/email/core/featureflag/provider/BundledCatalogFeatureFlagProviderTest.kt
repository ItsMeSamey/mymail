package app.smallthings.email.core.featureflag.provider

import app.cash.turbine.test
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.TestingFeatureFlagKey
import app.smallthings.email.core.featureflag.data.configstore.FeatureFlagConfigData
import app.smallthings.email.core.featureflag.data.configstore.FeatureFlagConfigStore
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.ARCHIVE_MARKS_AS_READ
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider.State
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext
import app.smallthings.email.core.featureflag.provider.evaluator.DefaultMultiFeatureFlagProviderEvaluator
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.containsOnly
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger

@OptIn(ExperimentalCoroutinesApi::class)
class BundledCatalogFeatureFlagProviderTest {
    @Test
    fun `state resolves only after publishing flags from a delayed baseline`() = runTest(UnconfinedTestDispatcher()) {
        val loaded = CompletableDeferred<FlagOverrides>()
        val provider = BundledCatalogFeatureFlagProvider { loaded.await() }
        val resultAtResolution = CompletableDeferred<FeatureFlagResult>()
        backgroundScope.launch {
            provider.state.collect { state ->
                if (state == State.Resolved) {
                    resultAtResolution.complete(provider.provide(MESSAGE_VIEW_ACTION_EXPORT_EML))
                }
            }
        }

        val initialization = launch(start = CoroutineStart.UNDISPATCHED) {
            provider.initialize(FeatureFlagContext("email", "debug"))
        }

        assertThat(provider.state.value).isEqualTo(State.Initializing)
        assertThat(provider.defaults()).isEmpty()
        loaded.complete(mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true))
        initialization.join()
        assertThat(resultAtResolution.await()).isEqualTo(FeatureFlagResult.Enabled)
    }

    @Test
    fun `cancelled baseline load releases provider state and propagates cancellation`() =
        runTest(UnconfinedTestDispatcher()) {
            val loading = CompletableDeferred<FlagOverrides>()
            val provider = BundledCatalogFeatureFlagProvider { loading.await() }
            val initialization = launch(start = CoroutineStart.UNDISPATCHED) {
                provider.initialize(FeatureFlagContext("email", "debug"))
            }
            initialization.cancel()
            initialization.join()

            assertThat(initialization.isCancelled).isEqualTo(true)
            assertThat(provider.state.value).isEqualTo(State.Resolved)
            assertThat(provider.defaults()).isEmpty()
        }

    @Test
    fun `Android selects only the Email rows and preserves catalog order`() = runTest {
        val provider = BundledCatalogFeatureFlagProvider()
        assertThat(provider.defaults()).isEmpty()
        for ((variant, expected) in mapOf(
            "debug" to (true to true),
            "delivery" to (true to true),
            "daily" to (true to false),
            "beta" to (false to false),
            "release" to (false to false),
            "future" to (false to false),
            null to (false to false),
        )) {
            provider.initialize(FeatureFlagContext("email", variant))
            assertThat(provider.defaults().keys.toList()).isEqualTo(GeneratedFeatureFlagKey.entries.map { it.key })
            assertThat(provider.defaults()[MESSAGE_VIEW_ACTION_EXPORT_EML.key]).isEqualTo(expected.first)
            assertThat(provider.defaults()[USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS.key])
                .isEqualTo(expected.second)
            assertThat(provider.provide(ARCHIVE_MARKS_AS_READ)).isEqualTo(FeatureFlagResult.Enabled)
            assertThat(provider.provide(TestingFeatureFlagKey("unknown_feature_flag")))
                .isEqualTo(FeatureFlagResult.Unavailable)
        }
        for (app in listOf(null, "k9", "thunderbird", "other")) {
            provider.initialize(FeatureFlagContext(app, "debug"))
            assertThat(provider.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Disabled)
            assertThat(provider.provide(USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS))
                .isEqualTo(FeatureFlagResult.Disabled)
        }
    }

    @Test
    fun `synchronous lookups reuse one published snapshot`() = runTest {
        var reads = 0
        val provider = BundledCatalogFeatureFlagProvider {
            reads++
            mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to false)
        }
        provider.initialize(FeatureFlagContext())
        repeat(5) {
            assertThat(provider.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Disabled)
            provider.defaults()
        }
        assertThat(reads).isEqualTo(1)
    }
}

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalUuidApi::class)
class RuntimeDebugOverrideFeatureFlagProviderTest {

    @Test
    fun `override reload diagnostics omit the persisted targeting key`() = runTest(UnconfinedTestDispatcher()) {
        val logger = TestLogger()
        val testSubject = RuntimeDebugOverrideFeatureFlagProvider(
            configStore = FakeFeatureFlagConfigStore(targetingKey = TARGETING_UUID),
            logger = logger,
            scope = backgroundScope,
        )
        testSubject.initialize(initialContext = FeatureFlagContext())

        val messages = logger.events.joinToString { it.message.orEmpty() }
        assertThat(messages).contains("runtime overrides updated")
        assertThat(messages).doesNotContain(TARGETING_UUID.toString())
    }

    @Test
    fun `provide should return Enabled when the persisted override is enabled`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                configStore = FakeFeatureFlagConfigStore(
                    overrides = mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true),
                ),
            )

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Enabled)
        }

    @Test
    fun `provide should return Disabled when the persisted override is disabled`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                configStore = FakeFeatureFlagConfigStore(
                    overrides = mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to false),
                ),
            )

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Disabled)
        }

    @Test
    fun `provide should return Unavailable when there is no override for the key`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(
                configStore = FakeFeatureFlagConfigStore(
                    overrides = mapOf(ARCHIVE_MARKS_AS_READ.key to true),
                ),
            )

            // Act
            val result = testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)

            // Assert
            assertThat(result).isEqualTo(FeatureFlagResult.Unavailable)
        }

    @Test
    fun `setOverride should persist the override and expose it through provide`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val configStore = FakeFeatureFlagConfigStore()
            val testSubject = createTestSubject(configStore)

            // Act
            testSubject.setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = true)

            // Assert
            testSubject.overrides.test {
                val overrides = awaitItem()
                assertThat(configStore.current.overrides).containsOnly(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)
                assertThat(overrides).containsOnly(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)
                assertThat(testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Enabled)
            }
        }

    @Test
    fun `setOverride should replace an existing override for the same key`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val configStore = FakeFeatureFlagConfigStore(
                overrides = mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true),
            )
            val testSubject = createTestSubject(configStore)

            // Act
            testSubject.setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = false)

            // Assert
            assertThat(configStore.current.overrides).containsOnly(MESSAGE_VIEW_ACTION_EXPORT_EML.key to false)
            assertThat(testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Disabled)
        }

    @Test
    fun `clearOverride should remove only the given override`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val configStore = FakeFeatureFlagConfigStore(
            overrides = mapOf(
                MESSAGE_VIEW_ACTION_EXPORT_EML.key to true,
                ARCHIVE_MARKS_AS_READ.key to false,
            ),
        )
        val testSubject = createTestSubject(configStore)

        // Act
        testSubject.clearOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML)

        // Assert
        assertThat(configStore.current.overrides).containsOnly(ARCHIVE_MARKS_AS_READ.key to false)
        assertThat(testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Unavailable)
        assertThat(testSubject.provide(ARCHIVE_MARKS_AS_READ)).isEqualTo(FeatureFlagResult.Disabled)
    }

    @Test
    fun `clearAllOverrides should remove every override but keep the targeting key`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val configStore = FakeFeatureFlagConfigStore(
                targetingKey = TARGETING_UUID,
                overrides = mapOf(
                    MESSAGE_VIEW_ACTION_EXPORT_EML.key to true,
                    ARCHIVE_MARKS_AS_READ.key to false,
                    DISPLAY_IN_APP_NOTIFICATIONS.key to true,
                ),
            )
            val testSubject = createTestSubject(configStore)

            // Act
            testSubject.clearAllOverrides()

            // Assert
            testSubject.overrides.test {
                val overrides = awaitItem()
                assertThat(configStore.current.overrides).isEmpty()
                assertThat(configStore.current.targetingKey).isEqualTo(TARGETING_UUID)
                assertThat(overrides).isEmpty()
                assertThat(testSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Unavailable)
            }
        }

    @Test
    fun `overrides should be restored from the config store when the provider is recreated`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val configStore = FakeFeatureFlagConfigStore()
            createTestSubject(configStore).setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = true)

            // Act
            val recreatedTestSubject = createTestSubject(configStore)

            // Assert
            recreatedTestSubject.overrides.test {
                val overrides = awaitItem()
                assertThat(overrides).containsOnly(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true)
                assertThat(recreatedTestSubject.provide(MESSAGE_VIEW_ACTION_EXPORT_EML))
                    .isEqualTo(FeatureFlagResult.Enabled)
            }
        }

    @Test
    fun `published overrides and flag lookups agree after each mutation`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject(FakeFeatureFlagConfigStore())
        val emissions = mutableListOf<FlagOverrides>()
        testSubject.overrides.onEach { snapshot ->
            emissions += snapshot
            for (flag in listOf(MESSAGE_VIEW_ACTION_EXPORT_EML, ARCHIVE_MARKS_AS_READ)) {
                val expected = when (snapshot[flag.key]) {
                    true -> FeatureFlagResult.Enabled
                    false -> FeatureFlagResult.Disabled
                    null -> FeatureFlagResult.Unavailable
                }
                assertThat(testSubject.provide(flag)).isEqualTo(expected)
            }
        }.launchIn(backgroundScope)

        // Act
        testSubject.setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = true)
        testSubject.setOverride(key = ARCHIVE_MARKS_AS_READ, enabled = false)
        testSubject.clearOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML)
        testSubject.clearAllOverrides()

        // Assert
        assertThat(emissions).containsExactly(
            emptyMap<String, Boolean>(),
            mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true),
            mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true, ARCHIVE_MARKS_AS_READ.key to false),
            mapOf(ARCHIVE_MARKS_AS_READ.key to false),
            emptyMap<String, Boolean>(),
        )
    }

    @Test
    fun `provide should take precedence over lower priority providers in the evaluator`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(FakeFeatureFlagConfigStore())
            val bundled = FakeResolvedCatalogFeatureFlagProvider().apply {
                resolveFlags(mapOf(MESSAGE_VIEW_ACTION_EXPORT_EML.key to true, ARCHIVE_MARKS_AS_READ.key to false))
            }
            val evaluator = DefaultMultiFeatureFlagProviderEvaluator(
                providers = listOf(testSubject, bundled),
                logger = TestLogger(),
                scope = backgroundScope,
            )

            // Act
            testSubject.setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = false)
            testSubject.setOverride(key = ARCHIVE_MARKS_AS_READ, enabled = true)

            // Assert
            assertThat(evaluator.provide(MESSAGE_VIEW_ACTION_EXPORT_EML)).isEqualTo(FeatureFlagResult.Disabled)
            assertThat(evaluator.provide(ARCHIVE_MARKS_AS_READ)).isEqualTo(FeatureFlagResult.Enabled)
        }

    @Test
    fun `enabledFlags should reflect the overrides over lower priority providers in the evaluator`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject(FakeFeatureFlagConfigStore())
            val bundled = FakeResolvedCatalogFeatureFlagProvider().apply {
                resolveFlags(
                    mapOf(
                        MESSAGE_VIEW_ACTION_EXPORT_EML.key to true,
                        ARCHIVE_MARKS_AS_READ.key to false,
                        DISPLAY_IN_APP_NOTIFICATIONS.key to true,
                    ),
                )
            }
            val evaluator = DefaultMultiFeatureFlagProviderEvaluator(
                providers = listOf(testSubject, bundled),
                logger = TestLogger(),
                scope = backgroundScope,
            )

            evaluator.enabledFlags.test {
                // Act
                testSubject.setOverride(key = MESSAGE_VIEW_ACTION_EXPORT_EML, enabled = false)
                testSubject.setOverride(key = ARCHIVE_MARKS_AS_READ, enabled = true)

                // Assert
                assertThat(expectMostRecentItem())
                    .containsExactlyInAnyOrder(ARCHIVE_MARKS_AS_READ, DISPLAY_IN_APP_NOTIFICATIONS)
            }
        }

    private suspend fun TestScope.createTestSubject(
        configStore: FeatureFlagConfigStore,
    ): RuntimeDebugOverrideFeatureFlagProvider = RuntimeDebugOverrideFeatureFlagProvider(
        configStore = configStore,
        logger = TestLogger(),
        scope = backgroundScope,
    ).also { provider ->
        provider.initialize(initialContext = FeatureFlagContext())
    }

    private companion object {
        val TARGETING_UUID: Uuid = Uuid.parse("f2d9a9a0-6d3f-4b5e-9f4a-1d2c3b4a5e6f")
    }
}

@OptIn(ExperimentalUuidApi::class)
private class FakeFeatureFlagConfigStore(
    targetingKey: Uuid? = null,
    overrides: FlagOverrides = emptyMap(),
) : FeatureFlagConfigStore {
    private val state = MutableStateFlow(
        FeatureFlagConfigData(targetingKey = targetingKey, overrides = overrides),
    )

    override val config: Flow<FeatureFlagConfigData> = state

    /** The currently persisted configuration, so tests can assert what was written to the store. */
    val current: FeatureFlagConfigData get() = state.value

    override suspend fun update(transform: (FeatureFlagConfigData?) -> FeatureFlagConfigData) {
        state.update { current -> transform(current) }
    }

    override suspend fun clear() {
        state.value = FeatureFlagConfigData.DEFAULT
    }
}

/**
 * A lower priority [BaseCatalogFeatureFlagProvider] whose resolved flags are set directly by the
 * test, standing in for the bundled catalog in the evaluation chain.
 */
private class FakeResolvedCatalogFeatureFlagProvider : BaseCatalogFeatureFlagProvider(providerName = "fake_bundled_catalog") {
    fun resolveFlags(flags: FlagOverrides) {
        publish(flags)
    }

    override fun toString(): String = "fake resolved feature-flag provider '${metadata.name}'"
}
