package app.smallthings.email.core.featureflag.provider

import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext.Value
import app.smallthings.email.core.featureflag.provider.context.ImmutableFeatureFlagContext
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator

/**
 * Initializes the bundled feature flag provider with application and build attributes.
 *
 * @param evaluator The catalog feature flag provider evaluator to initialize.
 * @param app The application identifier used for feature flag targeting and build variant resolution.
 * @param buildType The build type (e.g., debug, release) used for variant-specific flag overrides.
 * @param appVersion The application version string for version-based feature flag targeting.
 * @param extras Optional additional attributes to include in the feature flag evaluation context.
 */
suspend fun initializeFeatureFlags(
    evaluator: MultiFeatureFlagProviderEvaluator,
    app: String,
    buildType: String,
    appVersion: String,
    extras: Map<String, Value> = emptyMap(),
) {
    evaluator.initialize(
        initialContext = ImmutableFeatureFlagContext(
            // Evaluation uses app/build attributes; no per-install targeting identifier is needed.
            targetingKey = "",
            attributes = mapOf(
                "app" to Value.String(app),
                "build_type" to Value.String(buildType),
                "variant" to Value.String("$app-$buildType"),
                "app_version" to Value.String(appVersion),
            ) + extras,
        ),
    )
}
