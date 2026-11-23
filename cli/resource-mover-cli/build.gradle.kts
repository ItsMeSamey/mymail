plugins {
    id(EmailPlugins.App.jvm)
}

version = "unspecified"

application {
    mainClass.set("app.smallthings.email.cli.resource.mover.MainKt")
}

dependencies {
    implementation(libs.clikt)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
