package app.smallthings.email.core.featureflag.data

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.containsOnly
import assertk.assertions.hasMessage
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.key
import assertk.assertions.prop
import kotlin.test.Test
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import app.smallthings.email.core.featureflag.model.AppVariantOverridesRawType
import app.smallthings.email.core.featureflag.model.BaseAppVariantOverrides
import app.smallthings.email.core.featureflag.model.FeatureFlagCatalog
import app.smallthings.email.core.featureflag.model.FlagAttributeType
import app.smallthings.email.core.featureflag.model.FlagRegistry
import app.smallthings.email.core.featureflag.model.FlagRegistryOverride
import app.smallthings.email.core.featureflag.serialization.DefaultFeatureFlagCatalogJsonParser
import app.smallthings.email.core.featureflag.serialization.FeatureFlagCatalogJsonParser
import app.smallthings.email.core.featureflag.serialization.FlagRegistryOverrideSerializer

/**
 * Shared expectations for every [LocalFeatureFlagCatalogDataSource] actual.
 *
 * The actual constructors differ per target — Android needs an application `Context`, the JVM does not — and the
 * Android target additionally requires Robolectric's JUnit runner, which cannot be expressed in common code. Each
 * target therefore contributes a concrete subclass that only supplies [createDataSource]. JUnit does not run abstract
 * classes, so this class never executes without a platform binding.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class BaseLocalFeatureFlagCatalogDataSourceTest {

    /**
     * Creates the platform actual of [LocalFeatureFlagCatalogDataSource].
     */
    protected abstract fun createDataSource(
        jsonParser: FeatureFlagCatalogJsonParser,
        ioDispatcher: CoroutineDispatcher,
    ): FeatureFlagCatalogDataSource

    @Test
    fun `load should return the bundled feature flag catalog`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        val catalog = requireNotNull(testSubject.load())

        // Assert
        assertThat(catalog.version).isEqualTo(CATALOG_VERSION)
        assertThat(catalog.flags).hasSize(CATALOG_FLAG_COUNT)
    }

    @Test
    fun `load should deserialize the override section of both applications`() = runTest(UnconfinedTestDispatcher()) {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        val catalog = requireNotNull(testSubject.load())

        // Assert
        assertThat(catalog.overrides.email.keys)
            .containsExactlyInAnyOrder("debug", "delivery", "daily", "beta", "release")
        assertThat(catalog.overrides.k9.keys).containsExactlyInAnyOrder("debug", "release")
    }

    @Test
    fun `delivery should retain installed Email product defaults`() = runTest(UnconfinedTestDispatcher()) {
        val catalog = requireNotNull(createTestSubject().load())
        val defaults = catalog.flags.associate { it.key to it.default }
        val delivery = defaults + catalog.overrides.email.getValue("delivery")
        val debug = defaults + catalog.overrides.email.getValue("debug")

        assertThat(delivery).isEqualTo(debug)
        assertThat(delivery).all {
            key("use_notification_sender_for_system_notifications").isTrue()
            key("message_view_action_export_eml").isTrue()
        }
    }

    @Test
    fun `load should deserialize representative email and k9 overrides`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject()

            // Act
            val catalog = requireNotNull(testSubject.load())

            // Assert
            assertThat(catalog.overrides.email).all {
                key("debug").containsOnly(
                    "use_notification_sender_for_system_notifications" to true,
                    "message_view_action_export_eml" to true,
                )
                key("daily").containsOnly(
                    "message_view_action_export_eml" to true,
                )
                key("beta").isEmpty()
                key("release").isEmpty()
            }
            assertThat(catalog.overrides.k9).all {
                key("debug").containsOnly(
                    "use_notification_sender_for_system_notifications" to true,
                    "message_view_action_export_eml" to true,
                )
                key("release").isEmpty()
            }
        }

    @Test
    fun `load should fall back to flag defaults when optional fields are omitted`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val testSubject = createTestSubject()

            // Act
            val catalog = requireNotNull(testSubject.load())

            // Assert
            assertThat(catalog.flags.first { it.key == "archive_marks_as_read" }).all {
                prop(FlagRegistry::default).isTrue()
                prop(FlagRegistry::type).isEqualTo(FlagAttributeType.Boolean)
                prop(FlagRegistry::timeToPromote).isNull()
            }
            assertThat(catalog.flags.first { it.key == "use_new_message_reader_css_styles" })
                .prop(FlagRegistry::timeToPromote)
                .isEqualTo("2026-12-31")
            assertThat(catalog.flags.first { it.key == "display_in_app_notifications" })
                .prop(FlagRegistry::default)
                .isEqualTo(true)
        }

    @Test
    fun `load should surface the parser failure when the catalog json is malformed`() =
        runTest(UnconfinedTestDispatcher()) {
            // Arrange
            val parserFailure = SerializationException(MALFORMED_CATALOG_ERROR_MESSAGE)
            val testSubject = createTestSubject(
                jsonParser = FakeFeatureFlagCatalogJsonParser(Result.failure(parserFailure)),
            )

            // Act & Assert
            assertFailure { testSubject.load() }
                .isInstanceOf<SerializationException>()
                .hasMessage(MALFORMED_CATALOG_ERROR_MESSAGE)
        }

    private fun TestScope.createTestSubject(
        jsonParser: FeatureFlagCatalogJsonParser = createJsonParser(),
    ): FeatureFlagCatalogDataSource = createDataSource(
        jsonParser = jsonParser,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private companion object {
        const val CATALOG_VERSION = "2026-10-01.1"
        const val CATALOG_FLAG_COUNT = 8
        const val MALFORMED_CATALOG_ERROR_MESSAGE =
            "Unexpected JSON token at offset 42: Expected quotation mark '\"', but had '}' instead"
    }
}

private fun createJsonParser(): FeatureFlagCatalogJsonParser = DefaultFeatureFlagCatalogJsonParser(
    json = Json {
        serializersModule = SerializersModule {
            contextual(
                kClass = FlagRegistryOverride::class,
                serializer = FlagRegistryOverrideSerializer(
                    k9Factory = { wrapper -> FakeAppVariantOverrides(wrapper) },
                    emailFactory = { wrapper -> FakeAppVariantOverrides(wrapper) },
                ),
            )
        }

        ignoreUnknownKeys = false
    },
)

private class FakeFeatureFlagCatalogJsonParser(
    private val result: Result<FeatureFlagCatalog>,
) : FeatureFlagCatalogJsonParser {
    override fun decodeFromString(rawJson: String): FeatureFlagCatalog = result.getOrThrow()
}

/**
 * Passes the deserialized overrides through unchanged so the assertions run against what the catalog JSON actually
 * declares, instead of a hard-coded map.
 */
private class FakeAppVariantOverrides(wrapper: AppVariantOverridesRawType) : BaseAppVariantOverrides(wrapper)
