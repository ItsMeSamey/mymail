package app.smallthings.email.visual

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeTopBarAction
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * An explicit physical-device exception to private-display fixtures. The host must obtain a fresh
 * quiet primary-display slot and verify that its original focus returns after this exact task closes.
 */
@RunWith(AndroidJUnit4::class)
class PrimaryDisplaySearchInsetsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun measuresRealImeAndRestoresOwnedWindowGeometry() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(Build.VERSION.SDK_INT == 36)
        check(args.getString("visualDisplayIsolation") == "primary-owned-task")
        check(args.getString("visualFixtureScope") == "isolated-demo-primary-search-insets")
        check(args.getString("visualFixture") == "primary-search-insets")
        val nonce = requireNotNull(args.getString("visualRouteNonce"))
        check(nonce.matches(Regex("[0-9a-f]{16}")) && args.getString("visualPrimaryDisplayLease") == nonce)
        val revision = requireNotNull(args.getString("visualSourceRevision"))
        check(revision.matches(Regex("[0-9a-f]{40}")))

        val context = instrumentation.targetContext
        requireOfflineRecoveryFixture(context)
        VisualFixtureAdapter.assertEmptyFixture(context)
        check(instrumentation.context.packageName == context.packageName + ".tests")
        check(!IsolatedVisualDisplay.isActive())

        val manager = requireNotNull(context.getSystemService(ActivityManager::class.java))
        val component = ComponentName(context, MessageHomeActivity::class.java)
        val activityInfo = context.packageManager.getActivityInfo(component, 0)
        check(!activityInfo.exported && activityInfo.applicationInfo.uid == Process.myUid())
        val previousTasks = onMain(instrumentation) {
            check(liveActivities(context).isEmpty())
            taskIds(manager)
        }
        val session = HomeOverviewVisualFixtures.seed(context, populateInbox = false)
        var launched: Activity? = null
        var launchedTask: Int? = null
        var originalFailure: Throwable? = null
        val frames = mutableListOf<Frame>()
        try {
            val intent = session.homeIntent()
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra(NONCE_KEY, nonce)
            check(intent.component == component && manager.isActivityStartAllowedOnDisplay(context, Display.DEFAULT_DISPLAY, intent))
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            val owner = instrumentation.startActivitySync(intent, options).also { launched = it }
            check(owner.javaClass == MessageHomeActivity::class.java)
            launchedTask = onMain(instrumentation) { checkIdentity(owner, component, nonce, previousTasks) }
            errorRecoveryWait("focused owned primary-display mailbox") {
                onMain(instrumentation) {
                    val root = owner.window.decorView
                    root.hasWindowFocus() && errorRecoveryVisible(root)
                }
            }
            val owned = onMain(instrumentation) {
                OwnedWindow(owner, manager, component, nonce, previousTasks, session)
                    .also { it.checkFocus() }
            }

            val baseline = awaitSample(owned, editorOpen = false, imeOpen = false)
            frames += Frame("baseline", baseline, copyFrame(owned, baseline))
            onMain(instrumentation) {
                owned.checkFocus()
                val label = owner.getString(R.string.search_action)
                val action = owned.root.descendants.filterIsInstance<NativeTopBarAction>().single {
                    errorRecoveryVisible(it) &&
                        it.descendants.any { child -> child.contentDescription?.toString() == label }
                }.accessibilityAction
                check(action.isEnabled && action.isClickable && errorRecoveryVisible(action))
                errorRecoveryTap(owner, action)
            }

            val opened = awaitSample(owned, editorOpen = true, imeOpen = true)
            check(opened.ime.bottom > 0 && opened.mailbox.bottom < baseline.mailbox.bottom)
            frames += Frame("ime-visible", opened, copyFrame(owned, opened))
            onMain(instrumentation) {
                owned.checkFocus()
                val editor = requireNotNull(owned.findEditor())
                check(editor.hasFocus() && editor.text.isNullOrEmpty())
                requireNotNull(owned.root.windowInsetsController).hide(WindowInsets.Type.ime())
            }

            val closed = awaitSample(owned, editorOpen = true, imeOpen = false)
            check(closed.copy(editor = null) == baseline) { "Mailbox and system inset geometry did not return." }
            frames += Frame("ime-hidden", closed, copyFrame(owned, closed))
        } catch (failure: Throwable) {
            originalFailure = failure
            throw failure
        } finally {
            val taskFailure = runCatching {
                removeOwnedTask(context, manager, component, nonce, previousTasks, launched, launchedTask)
            }.exceptionOrNull()
            val accountFailure = runCatching {
                onMain(instrumentation) { check(liveActivities(context).isEmpty()) }
                session.close()
                VisualFixtureAdapter.assertEmptyFixture(context)
            }.exceptionOrNull()
            val cleanupFailure = taskFailure ?: accountFailure
            if (taskFailure != null && accountFailure != null) taskFailure.addSuppressed(accountFailure)
            if (cleanupFailure != null) {
                val prior = originalFailure
                if (prior != null) prior.addSuppressed(cleanupFailure) else throw cleanupFailure
            }
        }
        publishFrames(context, nonce, revision, frames)
    }

    private fun awaitSample(owned: OwnedWindow, editorOpen: Boolean, imeOpen: Boolean): Sample {
        var previous: Sample? = null
        var stable: Sample? = null
        errorRecoveryWait("stable primary-display editor and IME geometry") {
            val sample = onMain(instrumentation) { owned.sample() }
            if (sample == null || (sample.editor != null) != editorOpen ||
                sample.imeVisible != imeOpen || (sample.ime.bottom > 0) != imeOpen
            ) {
                previous = null
                return@errorRecoveryWait false
            }
            if (sample == previous) {
                stable = sample
                true
            } else {
                previous = sample
                false
            }
        }
        return requireNotNull(stable).also { it.checkSafeLayout() }
    }

    private fun copyFrame(owned: OwnedWindow, expected: Sample): ByteArray {
        val completed = CountDownLatch(1)
        val abandoned = AtomicBoolean(false)
        val image = AtomicReference<Bitmap?>(null)
        try {
            onMain(instrumentation) {
                check(owned.sample() == expected)
                // PixelCopy resolves the retained decor's app window surface. The IME and system
                // bars are separate windows. No accessibility or whole-display screenshot is used.
                val request = PixelCopy.Request.Builder.ofWindow(owned.root).build()
                PixelCopy.request(request, owned.activity.mainExecutor) { result ->
                    if (result.status == PixelCopy.SUCCESS) {
                        val frame = result.bitmap
                        if (abandoned.get()) frame.recycle() else {
                            image.set(frame)
                            if (abandoned.get()) image.getAndSet(null)?.recycle()
                        }
                    }
                    completed.countDown()
                }
            }
            check(completed.await(5, TimeUnit.SECONDS)) { "Owned app-window PixelCopy timed out." }
            val bitmap = checkNotNull(image.get()) { "Owned app-window PixelCopy returned no image." }
            check(bitmap.width == expected.decor.width() && bitmap.height == expected.decor.height())
            check(onMain(instrumentation) { owned.sample() } == expected)
            val encoded = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded))
            check(onMain(instrumentation) { owned.sample() } == expected)
            return encoded.toByteArray()
        } finally {
            abandoned.set(true)
            image.getAndSet(null)?.recycle()
        }
    }

    private fun removeOwnedTask(
        context: Context,
        manager: ActivityManager,
        component: ComponentName,
        nonce: String,
        previousTasks: Set<Int>,
        launched: Activity?,
        launchedTask: Int?,
    ) {
        val (removedTask, canRemoveWholeTask) = onMain(instrumentation) {
            // startActivitySync can fail after launch. Recover a live Activity only with the exact nonce.
            val live = liveActivities(context)
            val owner = live.singleOrNull { hasIdentity(it, component, nonce) }
                ?: launched?.takeUnless { it.isDestroyed }
            val taskId = owner?.let { checkIdentity(it, component, nonce, previousTasks, requireRoot = false) }
                ?: launchedTask
            if (taskId == null) {
                check(live.isEmpty() && taskIds(manager) == previousTasks)
                return@onMain null to true
            }
            check(taskId !in previousTasks && (launchedTask == null || taskId == launchedTask))
            val task = findTask(manager, taskId)
            if (task == null) {
                owner?.finish()
                return@onMain taskId to true
            }
            val info = checkNotNull(task.taskInfo)
            val exclusive = info.taskId == taskId && isFixtureTask(info, component, requireEmpty = owner == null)
            if (exclusive && (owner == null || owner.isTaskRoot && !owner.isFinishing)) {
                if (owner == null) task.finishAndRemoveTask() else owner.finishAndRemoveTask()
                taskId to true
            } else {
                // An unexpected Activity may have joined. Leave that task and its other Activities alone.
                owner?.finish()
                taskId to false
            }
        }
        errorRecoveryWait("owned primary-display activity cleanup") {
            onMain(instrumentation) {
                liveActivities(context).none { hasIdentity(it, component, nonce) } &&
                    (!canRemoveWholeTask || removedTask == null || removedTask !in taskIds(manager))
            }
        }
        check(canRemoveWholeTask) { "Unexpected activity or task identity. Whole-task removal was not admitted." }
    }

    private fun publishFrames(context: Context, nonce: String, revision: String, frames: List<Frame>) {
        check(frames.map { it.name } == listOf("baseline", "ime-visible", "ime-hidden"))
        val output = File(context.filesDir, "visual-captures").apply { check(isDirectory || mkdirs()) }
        val created = mutableListOf<File>()
        fun write(filename: String, bytes: ByteArray): File {
            val file = File(output, filename)
            check(file.createNewFile()) { "A primary-display capture already owns this nonce." }
            created += file
            file.writeBytes(bytes)
            return file
        }
        try {
            val evidence = org.json.JSONArray()
            frames.forEach { frame ->
                val png = write("primary-search-insets-" + nonce + "-" + frame.name + ".png", frame.png)
                val hash = MessageDigest.getInstance("SHA-256").digest(frame.png)
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                evidence.put(frame.sample.toJson().put("phase", frame.name).put("png", png.name).put("sha256", hash))
            }
            val metadata = JSONObject()
                .put("sourceRevision", revision)
                .put("applicationId", context.packageName)
                .put("api", Build.VERSION.SDK_INT)
                .put("displayId", Display.DEFAULT_DISPLAY)
                .put("nonce", nonce)
                .put("captureMethod", "PixelCopy.Request.Builder.ofWindow.View")
                .put("wholeDisplayCapture", false)
                .put("primaryFocusRestoration", "requires host read-back")
                .put("isolatedTaskRemoved", true)
                .put("syntheticAccountRegistryEmpty", true)
                .put("frames", evidence)
            val json = write("primary-search-insets-" + nonce + ".json", metadata.toString(2).toByteArray())
            instrumentation.sendStatus(0, Bundle().apply {
                putString("primarySearchInsetsEvidence", json.absolutePath)
            })
        } catch (failure: Throwable) {
            created.forEach { it.delete() }
            throw failure
        }
    }

    private class OwnedWindow(
        val activity: Activity,
        private val manager: ActivityManager,
        private val component: ComponentName,
        private val nonce: String,
        private val previousTasks: Set<Int>,
        private val session: HomeOverviewVisualFixtures.Session,
    ) {
        val root = activity.window.decorView as ViewGroup
        private val task = checkIdentity(activity, component, nonce, previousTasks)
        private val token: IBinder = checkNotNull(root.windowToken)
        private val barId = viewId("app_bar_layout")
        private val contentId = viewId("content_container")
        private val listId = viewId("message_list_coordinator")

        private fun viewId(name: String): Int =
            activity.resources.getIdentifier(name, "id", activity.packageName).also { check(it != 0) }

        fun checkFocus() {
            session.assertOwnedAccountsOnly()
            check(checkIdentity(activity, component, nonce, previousTasks) == task)
            val info = requireNotNull(findTask(manager, task)?.taskInfo)
            check(info.taskId == task && isFixtureTask(info, component))
            check(!activity.isDestroyed && !activity.isFinishing &&
                !activity.isInMultiWindowMode && !activity.isInPictureInPictureMode)
            check(ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity) == Stage.RESUMED)
            check(activity.window.decorView === root && root.rootView === root && root.context.packageName == activity.packageName)
            check(root.windowToken == token && root.applicationWindowToken == token)
            check(root.display?.displayId == Display.DEFAULT_DISPLAY && root.windowVisibility == View.VISIBLE)
            check(root.hasWindowFocus() && errorRecoveryVisible(root))
            check(WindowInspector.getGlobalWindowViews().any { it === root })
        }

        fun findEditor() = root.descendants.filterIsInstance<EditText>().singleOrNull(::errorRecoveryVisible)

        fun sample(): Sample? {
            checkFocus()
            val insets = root.rootWindowInsets ?: return null
            val bar = activity.findViewById<View>(barId) ?: return null
            val content = activity.findViewById<View>(contentId) ?: return null
            val list = activity.findViewById<View>(listId) ?: return null
            if (listOf(bar, content, list).any { !errorRecoveryVisible(it) || it.isLayoutRequested }) return null
            val visibleEditor = findEditor()
            val editor = if (visibleEditor == null) null else {
                if (!visibleEditor.hasFocus() || !visibleEditor.text.isNullOrEmpty() || visibleEditor.isLayoutRequested) return null
                val visible = Rect()
                if (!visibleEditor.getLocalVisibleRect(visible) || visible.width() != visibleEditor.width ||
                    visible.height() != visibleEditor.height
                ) return null
                visibleEditor.screenBounds()
            }
            val status = WindowInsets.Type.statusBars()
            val navigation = WindowInsets.Type.navigationBars()
            val cutout = WindowInsets.Type.displayCutout()
            val ime = WindowInsets.Type.ime()
            val appearance = requireNotNull(root.windowInsetsController).systemBarsAppearance
            val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            check(dark == Configuration.UI_MODE_NIGHT_YES || dark == Configuration.UI_MODE_NIGHT_NO)
            return Sample(
                window = Rect(activity.windowManager.currentWindowMetrics.bounds),
                decor = root.screenBounds(),
                appBar = bar.screenBounds(),
                content = content.screenBounds(),
                mailbox = list.screenBounds(),
                editor = editor,
                status = insets.getInsets(status),
                navigation = insets.getInsets(navigation),
                cutout = insets.getInsets(cutout),
                systemSafe = insets.getInsets(WindowInsets.Type.systemBars() or cutout),
                ime = insets.getInsets(ime),
                statusVisible = insets.isVisible(status),
                navigationVisible = insets.isVisible(navigation),
                imeVisible = insets.isVisible(ime),
                barPadding = bar.paddingInsets(),
                contentPadding = content.paddingInsets(),
                expectsLightBars = dark == Configuration.UI_MODE_NIGHT_NO,
                lightStatus = appearance and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0,
                lightNavigation = appearance and WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS != 0,
            )
        }
    }

    private data class Frame(val name: String, val sample: Sample, val png: ByteArray)

    private data class Sample(
        val window: Rect,
        val decor: Rect,
        val appBar: Rect,
        val content: Rect,
        val mailbox: Rect,
        val editor: Rect?,
        val status: Insets,
        val navigation: Insets,
        val cutout: Insets,
        val systemSafe: Insets,
        val ime: Insets,
        val statusVisible: Boolean,
        val navigationVisible: Boolean,
        val imeVisible: Boolean,
        val barPadding: Insets,
        val contentPadding: Insets,
        val expectsLightBars: Boolean,
        val lightStatus: Boolean,
        val lightNavigation: Boolean,
    ) {
        fun checkSafeLayout() {
            check(window.contains(decor) && decor.contains(appBar) && decor.contains(content))
            check(barPadding.top == systemSafe.top && barPadding.left == systemSafe.left &&
                barPadding.right == systemSafe.right)
            val bottom = maxOf(systemSafe.bottom, ime.bottom)
            check(contentPadding.left == systemSafe.left && contentPadding.right == systemSafe.right &&
                contentPadding.bottom == bottom)
            val paddedContent = Rect(
                content.left + contentPadding.left,
                content.top + contentPadding.top,
                content.right - contentPadding.right,
                content.bottom - contentPadding.bottom,
            )
            check(paddedContent.contains(mailbox) && mailbox.bottom <= window.bottom - bottom)
            editor?.let {
                check(appBar.contains(it) && it.top >= window.top + systemSafe.top &&
                    it.left >= window.left + systemSafe.left && it.right <= window.right - systemSafe.right &&
                    it.bottom <= window.bottom - bottom)
            }
            check(lightStatus == expectsLightBars && lightNavigation == expectsLightBars)
        }

        fun toJson() = JSONObject()
            .put("window", window.toShortString()).put("decor", decor.toShortString())
            .put("appBar", appBar.toShortString()).put("content", content.toShortString())
            .put("mailbox", mailbox.toShortString()).put("editor", editor?.toShortString() ?: JSONObject.NULL)
            .put("status", status.toString()).put("statusVisible", statusVisible)
            .put("navigation", navigation.toString()).put("navigationVisible", navigationVisible)
            .put("cutout", cutout.toString()).put("systemSafe", systemSafe.toString())
            .put("ime", ime.toString()).put("imeBottom", ime.bottom).put("imeVisible", imeVisible)
            .put("barPadding", barPadding.toString()).put("contentPadding", contentPadding.toString())
            .put("expectsLightBars", expectsLightBars).put("lightStatus", lightStatus).put("lightNavigation", lightNavigation)
    }

    private companion object {
        const val NONCE_KEY = "email.visual.primarySearchInsetsNonce"

        fun <T> onMain(instrumentation: Instrumentation, action: () -> T): T {
            var result: Result<T>? = null
            instrumentation.runOnMainSync { result = runCatching(action) }
            return checkNotNull(result).getOrThrow()
        }

        fun liveActivities(context: Context): List<Activity> {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            return Stage.values().filter { it != Stage.DESTROYED }.flatMap { monitor.getActivitiesInStage(it) }
                .distinct().filter { it.packageName == context.packageName }
        }

        fun taskIds(manager: ActivityManager): Set<Int> = manager.appTasks.map { checkNotNull(it.taskInfo).taskId }.toSet()

        fun findTask(manager: ActivityManager, id: Int): ActivityManager.AppTask? =
            manager.appTasks.singleOrNull { it.taskInfo?.taskId == id }

        fun isFixtureTask(
            info: ActivityManager.RecentTaskInfo,
            component: ComponentName,
            requireEmpty: Boolean = false,
        ): Boolean {
            if (info.baseIntent.component != component) return false
            if (requireEmpty) return info.numActivities == 0 && info.baseActivity == null && info.topActivity == null
            return info.numActivities == 1 && info.baseActivity == component && info.topActivity == component
        }

        fun hasIdentity(owner: Activity, component: ComponentName, nonce: String): Boolean =
            owner.componentName == component && owner.intent?.component == component &&
                owner.intent.getStringExtra(NONCE_KEY) == nonce && owner.applicationInfo.uid == Process.myUid()

        fun checkIdentity(
            owner: Activity,
            component: ComponentName,
            nonce: String,
            previousTasks: Set<Int>,
            requireRoot: Boolean = true,
        ): Int {
            check(hasIdentity(owner, component, nonce))
            check(owner.display?.displayId == Display.DEFAULT_DISPLAY && (!requireRoot || owner.isTaskRoot))
            val task = owner.taskId
            check(task >= 0 && task !in previousTasks)
            return task
        }

        fun View.screenBounds(): Rect {
            val location = IntArray(2).also(::getLocationOnScreen)
            return Rect(location[0], location[1], location[0] + width, location[1] + height)
        }

        fun View.paddingInsets(): Insets = Insets.of(paddingLeft, paddingTop, paddingRight, paddingBottom)
    }
}
