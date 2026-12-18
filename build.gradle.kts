tasks.named<Wrapper>("wrapper") {
    gradleVersion = libs.versions.gradle.get()
    distributionType = Wrapper.DistributionType.BIN
    distributionSha256Sum = libs.versions.gradleSha256.get()
}
