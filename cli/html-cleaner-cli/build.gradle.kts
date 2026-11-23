plugins {
    id(EmailPlugins.App.jvm)
}

version = "unspecified"

application {
    mainClass.set("app.smallthings.email.compat.cli.html.cleaner.MainKt")
}

dependencies {
    implementation(projects.library.htmlCleaner)

    implementation(libs.clikt)
    implementation(libs.okio)
}

codeCoverage {
    branchCoverage = 0
    lineCoverage = 0
}
