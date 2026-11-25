package app.smallthings.email.visual

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** One incoming decor attachment through its first pre-draw. This diagnostic changes frame timing. */
internal class AccountLayoutCallTrace(
    private val instrumentation: Instrumentation,
    args: Bundle,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener, AutoCloseable {
    private val context = instrumentation.targetContext
    private val nonce = requireNotNull(args.getString("visualRouteNonce"))
    private val revision = requireNotNull(args.getString("visualSourceRevision"))
    private val file = File(context.codeCacheDir, "account-layout-calls-$nonce.trace")
    private var host: SettingsActivity? = null
    private var incoming: AccountSettingsActivity? = null
    private var active = false
    private var published = false
    private var failure: Throwable? = null
    private var startCall = 0L
    private var startReturn = 0L
    private var preDraw = 0L
    private var stopReturn = 0L
    private var snapshot: JSONObject? = null

    init {
        check(args.getString("visualFixture") == "perf-settings" &&
            args.getString("visualSettingsSampling") == "account-layout-calls")
        check(args.getString("visualFixtureScope") == "isolated-demo-performance" &&
            args.getString("visualDisplayIsolation") == "private-own-focus" && Build.VERSION.SDK_INT == 36)
        check(nonce.matches(Regex("[a-f0-9]{16}")) && revision.matches(Regex("[a-f0-9]{40}")))
        check(context.applicationInfo.uid == Process.myUid() && Thread.currentThread() !== Looper.getMainLooper().thread)
        VisualFixtureAdapter.assertIsolatedPackage(context)
        check(file.canonicalFile == File(File(context.dataDir.canonicalFile, "code_cache"), file.name))
        check(file.createNewFile()) { "The owned first-layout trace path is occupied" }
    }

    fun arm(owner: SettingsActivity) {
        checkMain()
        check(host == null && IsolatedVisualDisplay.isActive() && owner.window.decorView.hasWindowFocus())
        IsolatedVisualDisplay.checkActivity(owner)
        host = owner
    }

    fun onActivityCreated(activity: Activity) {
        val owner = host ?: return
        if (activity !is AccountSettingsActivity) return
        observe {
            check(incoming == null)
            IsolatedVisualDisplay.checkChild(owner, activity, AccountSettingsActivity::class.java.name)
            incoming = activity
            val decor = activity.window.decorView
            check(!decor.isAttachedToWindow) { "Incoming decor already attached" }
            decor.addOnAttachStateChangeListener(this)
        }
    }

    override fun onViewAttachedToWindow(view: View) = observe {
        checkMain()
        val child = checkNotNull(incoming)
        check(view === child.window.decorView && view.display?.displayId == child.display?.displayId)
        check(!instrumentation.isProfiling && !Debug.isDebuggerConnected())
        view.viewTreeObserver.addOnPreDrawListener(this)
        startCall = System.nanoTime()
        Debug.startMethodTracing(file.path)
        active = true
        startReturn = System.nanoTime()
    }

    override fun onPreDraw(): Boolean {
        observe {
            checkMain()
            check(active)
            preDraw = System.nanoTime()
            stop()
            val child = checkNotNull(incoming)
            removeListeners()
            val decor = child.window.decorView
            val fragment = child.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
                .singleOrNull { it.view != null && it.preferenceScreen?.key == "main" }
            val list = fragment?.listView
            val positions = JSONArray()
            val types = JSONArray()
            if (list != null) {
                check(list.rootView === decor)
                for (index in 0 until list.childCount) {
                    val holder = list.getChildViewHolder(list.getChildAt(index))
                    positions.put(holder.absoluteAdapterPosition)
                    types.put(holder.itemViewType)
                }
            }
            snapshot = JSONObject().put("displayId", checkNotNull(decor.display).displayId).put("taskId", child.taskId)
                .put("windowIdentity", System.identityHashCode(child.window))
                .put("recyclerViews", recyclerCount(decor)).put("preferenceAdapter", list?.adapter is PreferencePositionCallback)
                .put("adapterItems", list?.adapter?.itemCount ?: 0).put("heightPx", list?.measuredHeight ?: 0)
                .put("widthPx", list?.measuredWidth ?: 0).put("attachedPositions", positions).put("attachedTypes", types)
        }
        return true
    }

    override fun onViewDetachedFromWindow(view: View) = observe {
        error("Incoming decor detached before first pre-draw")
    }

    private fun recyclerCount(view: View): Int {
        var result = if (view is RecyclerView) 1 else 0
        if (view is ViewGroup) for (index in 0 until view.childCount) result += recyclerCount(view.getChildAt(index))
        return result
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper() && Process.myTid() == Process.myPid())

    private fun observe(block: () -> Unit) {
        if (failure != null) return
        try {
            block()
        } catch (problem: Throwable) {
            failure = problem
            runCatching { stop() }.exceptionOrNull()?.let(problem::addSuppressed)
            removeListeners()
        }
    }

    private fun removeListeners() {
        val decor = incoming?.window?.decorView ?: return
        decor.removeOnAttachStateChangeListener(this)
        if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnPreDrawListener(this)
    }

    private fun stop() {
        if (!active) return
        Debug.stopMethodTracing()
        active = false
        stopReturn = System.nanoTime()
    }

    fun verify(child: AccountSettingsActivity) {
        checkMain()
        failure?.let { throw it }
        check(child === incoming && snapshot != null && !active) { "Incomplete incoming attach to first pre-draw" }
    }

    fun endObservation() = instrumentation.runOnMainSync {
        try { stop() } finally { removeListeners() }
    }

    fun publish() {
        check(!IsolatedVisualDisplay.isActive())
        val row = checkNotNull(snapshot)
        file.bufferedReader(Charsets.US_ASCII).use { reader ->
            check(reader.readLine() == "*version") { "Incomplete first-layout trace header" }
            check(reader.readLine() in setOf("2", "3")) { "Unsupported first-layout trace format" }
            check(reader.readLine() == "data-file-overflow=false") { "Incomplete or overflowing first-layout trace" }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val bytes = ByteArray(8192)
            while (true) {
                val length = stream.read(bytes)
                if (length == -1) break
                digest.update(bytes, 0, length)
            }
        }
        row.put("scope", "owned-account-first-layout-full-events").put("route", "account-open").put("pass", 1)
            .put("baselineComparable", false).put("nonce", nonce).put("sourceRevision", revision)
            .put("pid", Process.myPid()).put("uid", Process.myUid()).put("mainLinuxTid", Process.myPid())
            .put("startCallNanos", startCall).put("startReturnNanos", startReturn)
            .put("firstPreDrawNanos", preDraw).put("stopReturnNanos", stopReturn)
            .put("relativeTracePath", "code_cache/${file.name}").put("sizeBytes", file.length())
            .put("sha256", digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
        instrumentation.sendStatus(0, Bundle().apply { putString("emailAccountLayoutCalls", row.toString()) })
        published = true
    }

    override fun close() {
        try { endObservation() } finally {
            if (!published) check(!file.exists() || file.delete()) { "Could not remove the owned first-layout trace" }
        }
    }
}
