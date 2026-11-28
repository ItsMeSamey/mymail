package app.smallthings.email.readerbenchmark

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import app.smallthings.email.android.BuildConfig
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference

/** The Application owns live instances across sessions, including those created before the fixture. */
internal object ReaderBenchmarkRuntime : Application.ActivityLifecycleCallbacks {
    private data class Session(val instrumentation: Instrumentation, val arguments: Bundle) {
        var listener: ((Activity) -> Unit)? = null // main thread only
    }

    @Volatile private var owner: Application? = null
    private val session = AtomicReference<Session>()
    private val live = IdentityHashMap<Activity, Boolean>()

    val instrumentation: Instrumentation get() = checkNotNull(session.get()).instrumentation
    val arguments: Bundle get() = Bundle(checkNotNull(session.get()).arguments)

    fun observeApplication(application: Application) {
        requireMain()
        check(owner == null)
        // Called by the component factory before attachBaseContext. No Context calls here.
        application.registerActivityLifecycleCallbacks(this)
        owner = application
    }

    fun <T> withSession(instrumentation: Instrumentation, arguments: Bundle, block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper())
        check(Build.VERSION.SDK_INT == 36 && BuildConfig.BUILD_TYPE == "benchmarkDelivery")
        val target = instrumentation.targetContext
        val runner = instrumentation.context
        val pkg = BuildConfig.APPLICATION_ID
        check(pkg == "app.smallthings.email.visual.perf.c194baseline" || pkg == "app.smallthings.email.visual.perf.c194candidate")
        check(target.packageName == pkg && target.applicationInfo.uid == Process.myUid())
        check(target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        check(Application.getProcessName() == pkg)
        check(target.applicationContext === checkNotNull(owner) { "Benchmark factory did not observe target application" })
        val component = ComponentName("$pkg.tests", "app.smallthings.email.visual.ReleaseReaderRunner")
        check(instrumentation.componentName == component && runner.packageName == component.packageName)
        check(runner.applicationInfo.uid != Process.myUid())
        val pm = target.packageManager
        val info = pm.getInstrumentationInfo(component, 0)
        check(info.targetPackage == pkg && info.packageName == runner.packageName)
        check(pm.checkSignatures(pkg, runner.packageName) == PackageManager.SIGNATURE_MATCH)
        val binding = Session(instrumentation, Bundle(arguments))
        check(session.compareAndSet(null, binding)) { "A benchmark session is already active" }
        try {
            onMain {
                check(liveActivities().none { it.packageName == pkg }) { "A target Activity is already live" }
            }
            return block()
        } finally {
            try {
                onMain { binding.listener = null }
            } finally {
                check(session.compareAndSet(binding, null))
            }
        }
    }

    fun <T> onMain(block: () -> T): T {
        val inst = instrumentation
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        inst.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    fun liveActivities(): List<Activity> {
        requireMain()
        checkNotNull(session.get())
        return live.keys.toList()
    }

    fun resumedActivities(): List<Activity> {
        requireMain()
        checkNotNull(session.get())
        return live.filterValues { it }.keys.toList()
    }

    fun addLifecycleCallback(listener: (Activity) -> Unit) {
        requireMain()
        val binding = checkNotNull(session.get())
        check(binding.listener == null)
        binding.listener = listener
    }

    fun removeLifecycleCallback(listener: (Activity) -> Unit) {
        requireMain()
        val binding = checkNotNull(session.get())
        check(binding.listener === listener)
        binding.listener = null
    }

    private fun requireMain() = check(Looper.myLooper() == Looper.getMainLooper())

    private fun update(activity: Activity, resumed: Boolean) {
        requireMain()
        check(activity.application === owner)
        live[activity] = resumed
        session.get()?.listener?.invoke(activity)
    }

    override fun onActivityPreCreated(activity: Activity, state: Bundle?) = update(activity, false)
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = update(activity, false)
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPostResumed(activity: Activity) = update(activity, true)
    override fun onActivityPrePaused(activity: Activity) = update(activity, false)
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = update(activity, false)
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    override fun onActivityPostDestroyed(activity: Activity) {
        requireMain()
        try {
            session.get()?.listener?.invoke(activity)
        } finally {
            live.remove(activity)
        }
    }
}
