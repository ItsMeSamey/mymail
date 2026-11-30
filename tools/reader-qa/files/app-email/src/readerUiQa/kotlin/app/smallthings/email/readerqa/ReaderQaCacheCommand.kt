package app.smallthings.email.readerqa

import android.Manifest
import android.content.pm.PackageManager
import android.os.Looper
import android.os.Process
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.android.BuildConfig
import java.io.PrintWriter
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The no-argument seed always targets the one bundled cached-layout message. */
internal class ReaderQaCacheCommand {
    private var attempt: UUID? = null
    private var state = "unknown"
    private var job: Job? = null
    val busy get() = job?.isCompleted == false

    fun cancel() { job?.cancel() }

    @Suppress("DEPRECATION")
    fun handle(owner: ReaderQaLauncherActivity, args: Array<out String>?, out: PrintWriter, available: () -> Boolean): Boolean {
        val verb = args?.firstOrNull() ?: return false
        if (verb != "reader-qa-cache-seed" && verb != "reader-qa-cache-status") return false
        if (Looper.myLooper() !== Looper.getMainLooper() || !BuildConfig.DEBUG || BuildConfig.BUILD_TYPE != "readerUiQa" ||
            BuildConfig.READER_QA_PACKAGE != READER_QA_VALIDATION_PACKAGE ||
            owner.packageName != READER_QA_VALIDATION_PACKAGE || Process.myUid() != owner.applicationInfo.uid ||
            Manifest.permission.INTERNET in owner.packageManager
                .getPackageInfo(owner.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()) {
            out.println("Reader QA cache unavailable")
            return true
        }
        if (verb == "reader-qa-cache-status") {
            out.println(if (args.size == 2 && attempt != null && args[1] == attempt.toString())
                "Reader QA cache $attempt $state" else "Reader QA cache unknown")
            return true
        }
        if (args.size != 1 || busy || !owner.hasWindowFocus() || owner.isFinishing || owner.isDestroyed ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !available()) {
            out.println("Reader QA cache unavailable")
            return true
        }
        attempt = UUID.randomUUID()
        state = "pending"
        job = owner.lifecycleScope.launch {
            try {
                state = withContext(Dispatchers.IO) {
                    val operation = currentCoroutineContext().job
                    ReaderQaMailbox.seedCachedLayout(owner.applicationContext) { operation.isActive }
                }
            } catch (cancelled: CancellationException) {
                state = "interrupted"
                throw cancelled
            } catch (_: Exception) {
                state = "failed"
            }
        }
        out.println("Reader QA cache $attempt pending")
        return true
    }
}
