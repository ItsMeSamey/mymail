plugins {
    id(EmailPlugins.Library.android)
}

android {
    namespace = "app.smallthings.email.compat.feature.account.setup"
    resourcePrefix = "account_setup_"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Unit tests depend on code from the debug source set
disableReleaseUnitTests()

dependencies {
    implementation(projects.core.ui.theme.api)

    implementation(project(":native-ui"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)

    implementation(projects.core.common)
    implementation(projects.core.validation)
    implementation(projects.core.ui.contract)
    implementation(projects.core.ui.navigation)

    implementation(projects.legacy.logging)
    implementation(projects.mail.common)
    implementation(projects.mail.protocols.imap)
    implementation(projects.mail.protocols.pop3)
    implementation(projects.mail.protocols.smtp)
    implementation(projects.feature.account.api)
    implementation(projects.feature.mail.folder.api)

    implementation(projects.feature.autodiscovery.service)
    implementation(projects.feature.autodiscovery.demo)


    api(projects.feature.account.common)
    implementation(projects.feature.account.oauth)
    implementation(projects.feature.account.server.settings)
    implementation(projects.feature.account.server.certificate)
    implementation(projects.feature.settings.import)
    api(projects.feature.account.server.validation)

    testImplementation(projects.core.android.testing)
    testImplementation(libs.robolectric)

    testImplementation(platform(libs.forkhandles.bom))
    testImplementation(libs.forkhandles.fabrikate4k)
    testImplementation(projects.core.featureflag)
}

codeCoverage {
    branchCoverage = 3
    lineCoverage = 4
}
