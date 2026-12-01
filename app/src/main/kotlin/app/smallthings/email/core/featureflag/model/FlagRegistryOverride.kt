package app.smallthings.email.core.featureflag.model

import kotlinx.serialization.Serializable

/**
 * Container for application-specific feature flag overrides.
 *
 * @property k9 the current overrides for LegacyMail-Mail; [EmptyAppVariantOverride]
 *  if running inside TfA
 * @property email the current overrides for Email for Android;
 *  [EmptyAppVariantOverride] if running inside Email mail.
 */
@Serializable
data class FlagRegistryOverride(val k9: AppVariantOverrides, val email: AppVariantOverrides) {
    operator fun get(key: String): AppVariantOverrides? = when (key) {
        ::k9.name -> k9
        ::email.name -> email
        else -> null
    }
}
