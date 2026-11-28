package app.smallthings.email.readerbenchmark

import android.Manifest.permission
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.core.android.account.LegacyAccountManager
import org.koin.core.context.GlobalContext

internal object VisualFixtureAdapter {
    val expectedPackage = BuildConfig.APPLICATION_ID.also {
        check(BuildConfig.BUILD_TYPE == "benchmarkDelivery")
        check(it in setOf("app.smallthings.email.visual.perf.c194baseline", "app.smallthings.email.visual.perf.c194candidate"))
    }

    fun assertIsolatedPackage(context: Context) {
        check(context.packageName == expectedPackage)
        val manager = context.packageManager
        val info = manager.getApplicationInfo(expectedPackage, PackageManager.GET_META_DATA)
        check(info.uid == Process.myUid() && info.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        check(info.metaData?.getBoolean("app.smallthings.email.visual.fixture") == true)
        val runner = ReaderBenchmarkRuntime.instrumentation.componentName
        check(runner == ComponentName("$expectedPackage.tests", "app.smallthings.email.visual.ReleaseReaderRunner"))
        check(manager.getApplicationInfo(runner.packageName, 0).uid != info.uid)
        val signer = "9bd8f43327109b713e2baea9498d1de817dd03f42f7753b3fb0bec8e9fc9fa19"
        val digest = ByteArray(32) { signer.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        for (pkg in listOf(expectedPackage, runner.packageName)) {
            check(manager.hasSigningCertificate(pkg, digest, PackageManager.CERT_INPUT_SHA256))
            for (denied in listOf(permission.INTERNET, permission.READ_CONTACTS, permission.CAMERA, permission.POST_NOTIFICATIONS)) {
                check(manager.checkPermission(denied, pkg) == PackageManager.PERMISSION_DENIED)
            }
        }
        val personalUid = try {
            manager.getApplicationInfo("app.smallthings.email.debug", 0).uid
        } catch (_: PackageManager.NameNotFoundException) { null }
        check(personalUid == null || personalUid != info.uid)
    }

    fun assertEmptyFixture(context: Context) {
        assertIsolatedPackage(context)
        check(GlobalContext.get().get<LegacyAccountManager>().findAll().isEmpty()) {
            "Existing accounts detected. No launch/capture, clear-data, or deletion is permitted."
        }
    }
}
