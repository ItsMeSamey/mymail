package app.smallthings.email.core.featureflag.provider

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.TestingFeatureFlagKey
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.ARCHIVE_MARKS_AS_READ
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS
import app.smallthings.email.core.featureflag.model.FlagOverrides
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider.State
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext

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
