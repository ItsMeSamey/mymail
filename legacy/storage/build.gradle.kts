plugins {
    id(EmailPlugins.Library.android)
}

dependencies {
    api(libs.koin.core)

    implementation(projects.feature.mail.message.list.api)

    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)
    // Required for MigrationTo107
    implementation(projects.mail.common)
    implementation(projects.mail.protocols.imap)

    implementation(libs.androidx.core.ktx)
    implementation(libs.mime4j.core)
    implementation(libs.commons.io)
    implementation(libs.moshi)

    testImplementation(projects.mail.testing)
    testImplementation(projects.core.featureflag)

    testImplementation(libs.robolectric)
    testImplementation(libs.commons.io)
    testImplementation(libs.mockito.kotlin)
}

android {
    namespace = "app.smallthings.email.legacy.storage"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

codeCoverage {
    branchCoverage = 45
    lineCoverage = 67
}
