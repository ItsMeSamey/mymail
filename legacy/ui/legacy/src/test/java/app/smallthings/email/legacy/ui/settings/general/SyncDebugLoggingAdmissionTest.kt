package app.smallthings.email.legacy.ui.settings.general

import android.net.Uri
import androidx.work.WorkInfo
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class SyncDebugLoggingAdmissionTest {
    private val destination = Uri.parse("content://synthetic.example.invalid/log")

    @Test
    fun `canceling picker does not enable capture or schedule a timer`() = runTest {
        val work = admitSyncDebugLogging(
            destination = null,
            grantAccess = { error("No destination") },
            schedule = { error("Capture was canceled") },
            enable = { error("Capture was canceled") },
        )

        assertThat(work).isNull()
    }

    @Test
    fun `capture stays off until the exact selected destination has an acknowledged timer`() = runTest {
        val acknowledged = CompletableDeferred<Unit>()
        val work = emptyFlow<WorkInfo?>()
        var granted = false
        var enabled = false
        val request = async {
            admitSyncDebugLogging(
                destination = destination,
                grantAccess = {
                    assertThat(it).isEqualTo(destination)
                    granted = true
                    val release: () -> Unit = { error("Successful work owns the grant") }
                    release
                },
                schedule = {
                    assertThat(granted).isTrue()
                    assertThat(it).isEqualTo(destination.toString())
                    acknowledged.await()
                    work
                },
                enable = { enabled = true },
            )
        }

        runCurrent()
        assertThat(granted).isTrue()
        assertThat(enabled).isFalse()
        acknowledged.complete(Unit)
        assertThat(request.await()).isEqualTo(work)
        assertThat(enabled).isTrue()
    }

    @Test
    fun `enqueue failure releases new grant without enabling capture`() = runTest {
        var released = false
        val failingEnqueue = IllegalStateException("Synthetic enqueue failure")
        val result = runCatching {
            admitSyncDebugLogging(
                destination = destination,
                grantAccess = { { released = true } },
                schedule = { throw failingEnqueue },
                enable = { error("Failed enqueue must not enable capture") },
            )
        }
        assertThat(result.exceptionOrNull()).isSameInstanceAs(failingEnqueue)
        assertThat(released).isTrue()
    }
}
