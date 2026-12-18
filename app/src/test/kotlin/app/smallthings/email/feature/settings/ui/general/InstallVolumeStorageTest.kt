package app.smallthings.email.legacy.ui.settings.general

import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.storage.StorageManager
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class InstallVolumeStorageTest {
    @Test fun missingSecondaryDirectoryPreservesAndroidInstallVolume() {
        val packageName = "example.synthetic.mail"
        val context = mock<Context>()
        val manager = mock<StorageStatsManager>()
        val storage = mock<StorageManager>()
        val stats = mock<StorageStats>()
        whenever(context.applicationInfo).thenReturn(ApplicationInfo())
        whenever(context.packageName).thenReturn(packageName)
        whenever(context.getSystemService(StorageStatsManager::class.java)).thenReturn(manager)
        whenever(context.getSystemService(StorageManager::class.java)).thenReturn(storage)
        whenever(context.getExternalFilesDirs(null)).thenReturn(arrayOfNulls<File>(1))
        whenever(context.externalCacheDirs).thenReturn(emptyArray())
        whenever(context.obbDirs).thenReturn(emptyArray())
        whenever(stats.appBytes).thenReturn(400L shl 20)
        whenever(stats.dataBytes).thenReturn(400L shl 20)
        whenever(stats.cacheBytes).thenReturn(90L shl 20)
        whenever(manager.queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle()))
            .thenReturn(stats)

        val report = PackageStorageUsage(context).read()
        assertThat(report.allVolumes).isNull()
        assertThat(report.installVolume).isEqualTo(PackageBytes(400L shl 20, 400L shl 20, 90L shl 20))
        verify(manager).queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle())
    }
}
