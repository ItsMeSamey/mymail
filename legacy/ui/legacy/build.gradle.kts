plugins {
    id(EmailPlugins.Library.android)
    alias(libs.plugins.kotlin.parcelize)
}

dependencies {
    implementation(projects.feature.mcp.api)
    implementation(project(":native-ui"))
    api(projects.legacy.ui.base)
    api(projects.core.ui.account)
    api(projects.legacy.ui.folder)
    api(projects.core.ui.legacy.designsystem)
    api(libs.androidx.coordinatorlayout)

    implementation(projects.legacy.core)
    implementation(projects.legacy.logging)
    implementation(projects.feature.mail.account.api)
    implementation(projects.mail.common)
    implementation(projects.core.android.contact)
    implementation(projects.core.android.webkit)

    implementation(projects.core.featureflag)
    implementation(projects.core.ui.native.common)
    implementation(projects.core.ui.navigation)
    implementation(projects.core.ui.theme.api)
    implementation(projects.feature.launcher)
    implementation(projects.feature.account.settings.api)
    implementation(projects.core.common)
    implementation(projects.feature.navigation.drawer.api)
    implementation(projects.feature.navigation.drawer.dropdown)
    implementation(projects.feature.notification.api)
    // TODO: Remove AccountOauth dependency
    implementation(projects.feature.account.oauth)
    implementation(projects.feature.account.avatar.api)
    implementation(projects.feature.account.avatar.impl)
    implementation(projects.feature.search.implLegacy)
    implementation(projects.feature.settings.import)
    implementation(projects.feature.mail.message.list.api)
    implementation(projects.feature.mail.message.composer.api)
    implementation(projects.feature.mail.message.export.api)
    implementation(projects.feature.mail.message.reader.api)

    compileOnly(projects.mail.protocols.imap)

    implementation(projects.plugins.openpgpApiLib.openpgpApi)

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.drawerlayout)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.recyclerview)
    implementation(projects.uiUtils.linearLayoutManager)
    implementation(projects.uiUtils.itemTouchHelper)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.localbroadcastmanager)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.viewpager2)
    implementation(projects.library.tokenAutoComplete)
    implementation(libs.safeContentResolver)
    implementation(libs.fastadapter)
    implementation(libs.fastadapter.extensions.drag)
    implementation(libs.androidx.work.runtime)

    implementation(libs.commons.io)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.annotation)
    implementation(libs.mime4j.core)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.datetime)
    implementation(libs.uri)

    implementation(libs.okhttp)
    implementation(libs.glide)
    annotationProcessor(libs.glide.compiler)

    testImplementation(projects.core.android.account.fake)
    testImplementation(projects.feature.account.fake)

    // This is necessary as RecipientPresenterTest fails to inject
    testImplementation(projects.legacy.common)
    testImplementation(projects.core.testing)
    testImplementation(projects.core.android.testing)
    testImplementation(projects.feature.mail.message.reader.impl)
    testImplementation(projects.mail.testing)
    testImplementation(projects.legacy.storage)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.webkit)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.robolectric)
}

android {
    namespace = "app.smallthings.email.legacy.ui"

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

codeCoverage {
    branchCoverage = 2
    lineCoverage = 4
}
