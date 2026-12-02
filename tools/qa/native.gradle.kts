// Appended only in the detached instrumentation checkout.
android.buildTypes.named("debug") {
    applicationIdSuffix = ".nativeqa"
    buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"app.smallthings.email.nativeqa.disabled\"")
    manifestPlaceholders["oauthRedirectScheme"] = "app.smallthings.email.nativeqa.disabled"
}

androidComponents.beforeVariants { variant ->
    if (variant.name != "fossDebug") variant.enable = false
}
