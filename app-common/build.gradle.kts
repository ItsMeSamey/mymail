plugins {
    id(EmailPlugins.Library.android)
    alias(libs.plugins.tb.piisafe)
}

android {
    namespace = "app.smallthings.email.app.common"
    testOptions.unitTests.isIncludeAndroidResources = true

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(libs.bundles.shared.kmp.common)
    implementation(projects.core.common)
    implementation(projects.core.logging.api)
    implementation(projects.feature.mail.message.reader.impl)
    implementation(projects.feature.notification.impl)

    api(projects.legacy.common)
    api(projects.legacy.ui.legacy)

    api(projects.feature.account.core)
    api(projects.feature.account.internal)
    api(projects.feature.launcher)
    api(projects.feature.navigation.drawer.api)

    implementation(projects.legacy.core)
    implementation(projects.legacy.ui.base)
    implementation(projects.core.android.account)
    implementation(projects.core.android.common)

    implementation(libs.tb.mobile.components.core.logging.file)
    implementation(libs.appauth)
    implementation(libs.filekit.core)
    implementation(projects.core.logging.internal)
    implementation(projects.legacy.logging)
    implementation(projects.core.configstore.api)
    implementation(projects.core.configstore.implBackend)

    implementation(projects.core.featureflag)
    implementation(projects.core.file)

    implementation(projects.core.ui.setting.api)
    implementation(projects.core.ui.setting.implDialog)
    implementation(projects.core.ui.legacy.theme2.common)

    implementation(projects.feature.account.avatar.api)
    implementation(projects.feature.account.avatar.impl)
    implementation(projects.feature.account.settings.api)
    implementation(projects.feature.account.setup)
    implementation(projects.feature.mail.account.api)
    implementation(projects.feature.mail.message.composer.internal)
    implementation(projects.feature.notification.api)
    implementation(projects.feature.widget.messageList)

    implementation(projects.feature.mail.message.api)
    implementation(projects.feature.mail.message.export.api)
    implementation(projects.feature.mail.message.export.implEml)
    implementation(projects.feature.mail.message.list.api)
    implementation(projects.feature.mail.message.reader.api)

    implementation(projects.mail.protocols.imap)
    implementation(projects.backend.imap)


    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.lifecycle.process)

    implementation(libs.okio)

    testImplementation(projects.core.android.account.fake)
    testImplementation(projects.feature.account.fake)
    testImplementation(projects.core.testing)
    testImplementation(projects.core.android.testing)
    testImplementation(projects.core.configstore.testing)
    testImplementation(projects.core.ui.contract)
    testImplementation(projects.core.validation)
    testImplementation(projects.feature.account.common)
    testImplementation(projects.feature.account.edit)
    testImplementation(projects.feature.account.server.settings)
    testImplementation(projects.feature.account.server.validation)
    testImplementation(projects.legacy.storage)

    testImplementation(libs.robolectric)
    testImplementation(libs.mockito.kotlin)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
