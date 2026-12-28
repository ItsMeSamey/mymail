import com.android.build.api.dsl.LibraryExtension

plugins { id("com.android.library") }

extensions.configure<LibraryExtension> {
    namespace = "app.smallthingz.mcp.provider"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val root = isolated.rootProject.projectDirectory
    val sdk = root.dir("control-sdk/android/android-mcp-provider/src/main").asFile
    val pin = root.file("control-sdk.rev").asFile
    val checkout = root.file("control-sdk/.git/HEAD").asFile
    if (!pin.isFile || !checkout.isFile || !sdk.isDirectory ||
        !pin.readText().trim().matches(Regex("[a-f0-9]{40}")) ||
        checkout.readText().trim() != pin.readText().trim())
        throw GradleException("Run android/sync-control.sh to fetch the exact pinned Control MCP SDK")
    sourceSets["main"].apply {
        manifest.srcFile(sdk.resolve("AndroidManifest.xml"))
        java.directories.add(sdk.resolve("java").path)
        res.directories.add(sdk.resolve("res").path)
        aidl.directories.add(sdk.resolve("aidl").path)
    }
}
