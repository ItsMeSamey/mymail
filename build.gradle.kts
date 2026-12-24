plugins {
    alias(libs.plugins.android.application) apply false
    id("com.android.library") version libs.versions.androidGradlePlugin.get() apply false
}

tasks.named<Wrapper>("wrapper") {
    gradleVersion = libs.versions.gradle.get()
    distributionType = Wrapper.DistributionType.BIN
    distributionSha256Sum = libs.versions.gradleSha256.get()
}
