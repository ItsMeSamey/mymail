package app.smallthings.email.visual

import android.content.Context
import android.content.pm.ApplicationInfo
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import org.koin.core.context.GlobalContext

/** Test-only adapter. Production code and stored account settings are never rewritten. */
internal object VisualFixtureAdapter {
    const val sourceKind = "fork"
    const val baseCommit = "2d881297d9005af4d8035d382f078d07aaa0e079"
    val expectedPackage = app.smallthings.email.android.BuildConfig.APPLICATION_ID.also {
        if (app.smallthings.email.android.BuildConfig.BUILD_TYPE == "benchmarkDelivery") {
                require(it in setOf("app.smallthings.email.visual.perf.c194baseline", "app.smallthings.email.visual.perf.c194candidate"))
            } else {
                require(it.matches(Regex("""app\.smallthings\.email\.visual(?:\.[a-z][a-z0-9]{0,23})?""")))
            }
    }
    const val launcherActivity = "app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity"
    const val settingsActivity = "app.smallthings.email.legacy.ui.settings.SettingsActivity"
    const val generalSettingsActivity = "app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity"

    fun effectiveAppTheme(): String = GlobalContext.get().get<ThemeManager>().appTheme.toString()

    fun assertIsolatedPackage(context: Context) {
        check(context.packageName == expectedPackage) { "Personal debug is never a fixture target." }
        val info = context.packageManager.getApplicationInfo(expectedPackage, android.content.pm.PackageManager.GET_META_DATA)
        check(info.uid == android.os.Process.myUid())
        if (app.smallthings.email.android.BuildConfig.BUILD_TYPE == "benchmarkDelivery") {
            check(info.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
            check(expectedPackage in setOf("app.smallthings.email.visual.perf.c194baseline", "app.smallthings.email.visual.perf.c194candidate"))
            val runner = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            check(runner.componentName == android.content.ComponentName(expectedPackage + ".tests",
                "app.smallthings.email.visual.ReleaseReaderRunner"))
            val manager = context.packageManager
            val signer = "9bd8f43327109b713e2baea9498d1de817dd03f42f7753b3fb0bec8e9fc9fa19"
            val digest = ByteArray(32) { signer.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            for (pkg in listOf(expectedPackage, runner.componentName.packageName)) {
                check(manager.hasSigningCertificate(pkg, digest, android.content.pm.PackageManager.CERT_INPUT_SHA256))
                for (permission in listOf(android.Manifest.permission.INTERNET, android.Manifest.permission.READ_CONTACTS,
                    android.Manifest.permission.CAMERA, android.Manifest.permission.POST_NOTIFICATIONS)) {
                    check(manager.checkPermission(permission, pkg) == android.content.pm.PackageManager.PERMISSION_DENIED)
                }
            }
            check(manager.getApplicationInfo(runner.componentName.packageName, 0).uid != info.uid)
        } else {
            check(info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        }
        check(info.metaData?.getBoolean("app.smallthings.email.visual.fixture") == true)
        val personalUid = try {
            context.packageManager.getApplicationInfo("app.smallthings.email.debug", 0).uid
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }
        check(personalUid == null || personalUid != info.uid)
    }

    fun assertEmptyFixture(context: Context) {
        assertIsolatedPackage(context)
        // findAll loads persisted accounts synchronously. Never inspect or log account contents.
        check(GlobalContext.get().get<LegacyAccountManager>().findAll().isEmpty()) {
            "Existing accounts detected. No launch/capture, clear-data, or deletion is permitted."
        }
    }
}
