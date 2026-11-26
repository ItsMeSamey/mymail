plugins {
    id(EmailPlugins.Library.android)
    alias(libs.plugins.kotlin.parcelize)
}

dependencies {
    api(projects.mail.common)
    api(projects.backend.api)
    api(projects.library.htmlCleaner)
    api(projects.core.mail.mailserver)
    api(projects.core.android.common)
    api(projects.core.android.account)
    api(projects.core.common)
    api(projects.core.preference.impl)
    api(projects.core.logging.api)
    api(projects.core.android.network)
    api(libs.tb.mobile.components.core.outcome)
    api(projects.feature.mail.folder.api)
    api(projects.feature.account.storage.legacy)

    api(projects.feature.search.implLegacy)
    api(projects.feature.mail.account.api)
    api(projects.legacy.di)
    api(projects.legacy.mailstore)
    api(projects.legacy.message)
    implementation(projects.legacy.logging)
    implementation(projects.feature.notification.api)

    implementation(projects.plugins.openpgpApiLib.openpgpApi)
    implementation(projects.core.featureflag)

    api(libs.androidx.annotation)

    implementation(libs.okio)
    implementation(libs.commons.io)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.localbroadcastmanager)
    implementation(libs.jsoup)
    implementation(libs.moshi)
    implementation(libs.mime4j.core)
    implementation(libs.mime4j.dom)
    implementation(libs.uri)
    implementation(projects.feature.navigation.drawer.api)
    implementation(projects.feature.mail.message.list.api)
    implementation(projects.feature.mail.message.reader.api)
    implementation(projects.feature.mail.message.composer.api)

    testImplementation(projects.core.android.account.fake)
    testImplementation(projects.core.testing)
    testImplementation(projects.core.android.testing)
    testImplementation(projects.mail.testing)
    testImplementation(projects.feature.mcp.impl)
    testImplementation(projects.backend.imap)
    testImplementation(projects.mail.protocols.smtp)
    testImplementation(projects.legacy.storage)
    testImplementation(projects.core.android.common)

    testImplementation(libs.kotlin.reflect)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.jdom2)
    testImplementation(libs.mockito.kotlin)

    // Real SQLite device fixtures; this self-target APK never starts the mail application.
    androidTestImplementation(projects.legacy.storage)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.assertk)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.kotlin.test.junit)
    androidTestImplementation(libs.koin.core)
    androidTestImplementation(libs.tb.mobile.components.core.logging.testing)
    androidTestImplementation(libs.mockito.android)
    androidTestImplementation(libs.mockito.kotlin) {
        exclude(group = "org.mockito", module = "mockito-core")
    }

    // test fakes
    testImplementation(projects.feature.account.fake)
    testImplementation(projects.feature.notification.testing)
}

android {
    namespace = "app.smallthings.email.legacy.core"

    defaultConfig {
        testApplicationId = "app.smallthings.email.sqlite.tests"
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        // Mockito Android needs extracted native libraries only in the isolated test APK.
        variant.androidTest?.packaging?.jniLibs?.useLegacyPackaging?.set(true)
    }
}

codeCoverage {
    branchCoverage = 41
    lineCoverage = 46
}
