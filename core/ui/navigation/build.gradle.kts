plugins { id(EmailPlugins.Library.kmp) }
kotlin {
    explicitApi()
    android { namespace = "app.smallthings.email.core.ui.navigation" }
    sourceSets {
        androidMain.dependencies {
            api(libs.androidx.activity)
            api(libs.androidx.lifecycle.runtime.ktx)
            api(libs.androidx.lifecycle.viewmodel)
            api("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.10.0")
            api("androidx.savedstate:savedstate:1.4.0")
        }
        androidHostTest.dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
        }
    }
}
codeCoverage { lineCoverage = 0 }
