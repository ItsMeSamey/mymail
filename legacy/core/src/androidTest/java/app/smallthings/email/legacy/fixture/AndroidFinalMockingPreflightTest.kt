package app.smallthings.email.legacy.fixture

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Run alone before the real SQLite suite. No mail application, database, or network is opened. */
@RunWith(AndroidJUnit4::class)
class AndroidFinalMockingPreflightTest {
    @Test
    fun isolatedApplicationSupportsActualAndroidFinalMockAndSpy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(PACKAGE, instrumentation.context.packageName)
        assertEquals(PACKAGE, context.packageName)
        assertEquals(Application::class.java, context.applicationContext.javaClass)
        assertTrue("Mockito Android inline requires Android 9 or newer", Build.VERSION.SDK_INT >= 28)
        val flags = context.applicationInfo.flags
        assertTrue(flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        assertTrue(flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertTrue(flags and ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS != 0)
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(
            PACKAGE,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
                PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or
                PackageManager.GET_PROVIDERS or PackageManager.GET_INSTRUMENTATION,
        )
        assertEquals("0.1.0", info.versionName)
        assertEquals(4L, info.longVersionCode)
        assertTrue("No permissions are allowed in the SQLite fixture", info.requestedPermissions.isNullOrEmpty())
        assertTrue(info.activities.isNullOrEmpty())
        assertTrue(info.receivers.isNullOrEmpty())
        assertTrue(info.services.isNullOrEmpty())
        assertTrue(info.providers.isNullOrEmpty())
        assertEquals(1, info.instrumentation.orEmpty().size)
        assertEquals(PACKAGE, info.instrumentation!!.single().targetPackage)
        assertEquals("androidx.test.runner.AndroidJUnitRunner", info.instrumentation!!.single().name)

        // Kotlin classes and their methods are final by default, like the actual controller collaborators.
        val mocked = mock<FinalCollaborator>()
        whenever(mocked.value()).thenReturn("mock")
        assertEquals("mock", mocked.value())
        verify(mocked).value()

        val spied = spy(FinalCollaborator())
        assertEquals("real", spied.value())
        doReturn("spy").whenever(spied).value()
        assertEquals("spy", spied.value())
        verify(spied, org.mockito.kotlin.times(2)).value()
    }

    class FinalCollaborator {
        fun value(): String = "real"
    }

    companion object {
        private const val PACKAGE = "app.smallthings.email.sqlite.tests"
    }
}
