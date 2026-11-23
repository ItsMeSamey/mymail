plugins { id("com.android.application") version "9.5.1" }

android {
    namespace = "app.smallthings.email.mcp.broker"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.smallthings.email.mcp.broker"
        minSdk = 28
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.0"
    }
    buildFeatures { aidl = true }
    flavorDimensions += "identity"
    productFlavors {
        create("primary") { dimension = "identity" }
        create("secondary") {
            dimension = "identity"
            applicationIdSuffix = ".other"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
