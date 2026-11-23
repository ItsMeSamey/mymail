package app.smallthings.email.gradle.plugin.featureflag.validator

import assertk.Assert
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import app.smallthings.email.gradle.plugin.featureflag.FeatureFlagCatalog
import app.smallthings.email.gradle.plugin.featureflag.FlagOverrides
import app.smallthings.email.gradle.plugin.featureflag.FlagRegistry
import app.smallthings.email.gradle.plugin.featureflag.FlagRegistryOverrides
import app.smallthings.email.gradle.plugin.featureflag.LegacyMailOverrides
import app.smallthings.email.gradle.plugin.featureflag.EmailOverrides
import org.junit.Test

internal class CatalogValidatorTest {

    @Test
    fun `validate should return Success when catalog declares no override`() {
        // Arrange
        val catalog = catalog(flags = flags("archive_marks_as_read", "email_notifications"))
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isEqualTo(CatalogValidator.Result.Success)
    }

    @Test
    fun `validate should return Success when catalog declares neither flag nor override`() {
        // Arrange
        val catalog = catalog()
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isEqualTo(CatalogValidator.Result.Success)
    }

    @Test
    fun `validate should return Success when every override key is defined on flags and flips its default`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read", "email_notifications"),
            email = emailOverrides(
                debug = mapOf("archive_marks_as_read" to true),
                daily = mapOf("email_notifications" to true),
                beta = mapOf("archive_marks_as_read" to true, "email_notifications" to true),
                release = mapOf("email_notifications" to true),
            ),
            k9 = k9Overrides(
                debug = mapOf("archive_marks_as_read" to true),
                release = mapOf("email_notifications" to true),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isEqualTo(CatalogValidator.Result.Success)
    }

    @Test
    fun `validate should return Success when override value differs from the flag default`() {
        // Arrange
        val catalog = catalog(
            flags = listOf(FlagRegistry(key = "archive_marks_as_read", default = true)),
            email = emailOverrides(debug = mapOf("archive_marks_as_read" to false)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isEqualTo(CatalogValidator.Result.Success)
    }

    @Test
    fun `validate should return ValidationError when an override repeats an enabled flag default`() {
        // Arrange
        val catalog = catalog(
            flags = listOf(FlagRegistry(key = "archive_marks_as_read", default = true)),
            email = emailOverrides(daily = mapOf("archive_marks_as_read" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.daily:
                  - Key 'archive_marks_as_read' has the same value as the default defined at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when an override repeats a disabled flag default`() {
        // Arrange
        val catalog = catalog(
            flags = flags("email_notifications"),
            k9 = k9Overrides(release = mapOf("email_notifications" to false)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.release:
                  - Key 'email_notifications' has the same value as the default defined at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report missing keys before redundant keys of the same override`() {
        // Arrange
        val catalog = catalog(
            flags = listOf(FlagRegistry(key = "archive_marks_as_read", default = true)),
            k9 = k9Overrides(
                debug = mapOf(
                    "archive_marks_as_read" to true,
                    "unknown_flag" to false,
                ),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.debug:
                  - Key 'unknown_flag' missing definition at '$.flags'
                  - Key 'archive_marks_as_read' has the same value as the default defined at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when email debug override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(debug = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.debug:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when email daily override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(daily = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.daily:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when email beta override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(beta = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.beta:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when email release override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(release = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.release:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when k9 debug override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            k9 = k9Overrides(debug = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.debug:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should return ValidationError when k9 release override key is missing from flags`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            k9 = k9Overrides(release = mapOf("unknown_flag" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.release:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report every missing key of an override in declaration order`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            k9 = k9Overrides(
                debug = mapOf(
                    "unknown_flag" to true,
                    "another_unknown_flag" to false,
                ),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.debug:
                  - Key 'unknown_flag' missing definition at '$.flags'
                  - Key 'another_unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report only the missing keys when an override mixes defined and missing keys`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read", "email_notifications"),
            email = emailOverrides(
                beta = mapOf(
                    "archive_marks_as_read" to true,
                    "unknown_flag" to false,
                    "email_notifications" to true,
                ),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.beta:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report every email override with missing keys separated by a blank line`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(
                debug = mapOf("debug_only_flag" to true),
                daily = mapOf("daily_only_flag" to true),
                beta = mapOf("beta_only_flag" to true),
                release = mapOf("release_only_flag" to true),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.debug:
                  - Key 'debug_only_flag' missing definition at '$.flags'

                overrides.email.daily:
                  - Key 'daily_only_flag' missing definition at '$.flags'

                overrides.email.beta:
                  - Key 'beta_only_flag' missing definition at '$.flags'

                overrides.email.release:
                  - Key 'release_only_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report k9 errors before email errors when both apps have missing keys`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(beta = mapOf("email_only_flag" to true)),
            k9 = k9Overrides(release = mapOf("k9_only_flag" to false)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.release:
                  - Key 'k9_only_flag' missing definition at '$.flags'

                overrides.email.beta:
                  - Key 'email_only_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report the same missing key once per override that declares it`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(
                debug = mapOf("unknown_flag" to true),
                daily = mapOf("unknown_flag" to false),
            ),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.debug:
                  - Key 'unknown_flag' missing definition at '$.flags'

                overrides.email.daily:
                  - Key 'unknown_flag' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report every override key as missing when catalog declares no flag`() {
        // Arrange
        val catalog = catalog(
            email = emailOverrides(release = mapOf("archive_marks_as_read" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.release:
                  - Key 'archive_marks_as_read' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should match override keys against flag keys case sensitively`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            k9 = k9Overrides(debug = mapOf("Archive_Marks_As_Read" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.k9.debug:
                  - Key 'Archive_Marks_As_Read' missing definition at '$.flags'
            """.trimIndent(),
        )
    }

    @Test
    fun `validate should report a blank override key as missing`() {
        // Arrange
        val catalog = catalog(
            flags = flags("archive_marks_as_read"),
            email = emailOverrides(debug = mapOf("" to true)),
        )
        val testSubject = CatalogValidator()

        // Act
        val result = testSubject.validate(catalog = catalog)

        // Assert
        assertThat(result).isValidationError(
            message = """
                overrides.email.debug:
                  - Key '' missing definition at '$.flags'
            """.trimIndent(),
        )
    }
}

private fun Assert<CatalogValidator.Result>.isValidationError(message: String) =
    isInstanceOf<CatalogValidator.Result.Error.ValidationError>()
        .prop(CatalogValidator.Result.Error.ValidationError::message)
        .isEqualTo(message)

private fun flags(vararg keys: String): List<FlagRegistry> =
    keys.map { key -> FlagRegistry(key = key, default = false) }

private fun catalog(
    flags: List<FlagRegistry> = emptyList(),
    email: EmailOverrides = emailOverrides(),
    k9: LegacyMailOverrides = k9Overrides(),
): FeatureFlagCatalog = FeatureFlagCatalog(
    version = "2026-07-30.1",
    flags = flags,
    overrides = FlagRegistryOverrides(email = email, k9 = k9),
)

private fun emailOverrides(
    debug: FlagOverrides = emptyMap(),
    daily: FlagOverrides = emptyMap(),
    beta: FlagOverrides = emptyMap(),
    release: FlagOverrides = emptyMap(),
): EmailOverrides = EmailOverrides(debug = debug, daily = daily, beta = beta, release = release)

private fun k9Overrides(
    debug: FlagOverrides = emptyMap(),
    release: FlagOverrides = emptyMap(),
): LegacyMailOverrides = LegacyMailOverrides(debug = debug, release = release)
