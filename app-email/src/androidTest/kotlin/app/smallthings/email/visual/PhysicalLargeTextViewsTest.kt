package app.smallthings.email.visual

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Display
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.view.descendants
import androidx.preference.Preference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.compose.NativeComposerContentView
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.LARGE_TEXT_MODE
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.MODE_EXTRA
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.NONCE_EXTRA
import app.smallthings.email.visual.VisualLargeTextComponentFactory.Companion.REGULAR_TEXT_CONTROL
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.Density

/** Physical API 36 only. Each viewport belongs to a separately launched, nonce-bound QA task. */
@RequiresApi(36)
@RunWith(AndroidJUnit4::class)
class PhysicalLargeTextViewsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun measuresActualSettingsAccountAndComposerAtTwoTimesFontScale() = runFixture("primary-large-text") { scope, session ->
        val guards = JSONObject()
        withWindow(scope, Intent(context, SettingsActivity::class.java), fontScale = null) { window ->
            guards.put("unmarkedSettingsFontScale", waitForTitle(window).resourceScale)
        }
        val routes = JSONArray()
        withWindow(scope, Intent(context, SettingsActivity::class.java)) { window ->
            val title = waitForTitle(window)
            val displayLabel = window.owner.getString(R.string.display_preferences)
            val interactionLabel = window.owner.getString(R.string.interaction_preferences)
            errorRecoveryWait("populated Settings list") {
                onMain {
                    window.checkFocus()
                    val list = window.owner.findViewById<RecyclerView>(R.id.settings_list) ?: return@onMain false
                    list.isLaidOut && !list.isComputingLayout && (list.adapter?.itemCount ?: 0) >= 2
                }
            }
            for ((position, label) in listOf(displayLabel, interactionLabel).withIndex()) {
                onMain {
                    window.checkFocus()
                    val list = window.owner.findViewById<RecyclerView>(R.id.settings_list)
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                }
                errorRecoveryWait("fully readable Settings control $position") {
                    onMain {
                        window.checkFocus()
                        val list = window.owner.findViewById<RecyclerView>(R.id.settings_list)
                        !list.isComputingLayout && visibleLabel(list, label)
                    }
                }
                if (position == 0) captureFrame(scope, window, "settings")
            }
            routes.put(routeResult(window, title))
        }
        withWindow(
            scope,
            Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", session.accountId.toString()),
        ) { window ->
            val title = waitForTitle(window)
            val owner = window.owner as AccountSettingsActivity
            fun fragment() = owner.supportFragmentManager.fragments
                .filterIsInstance<AccountSettingsFragment>().singleOrNull { it.isAdded && it.isVisible }
            errorRecoveryWait("populated Account Settings list") {
                onMain {
                    window.checkFocus()
                    val list = fragment()?.listView ?: return@onMain false
                    list.isAttachedToWindow && list.isLaidOut && !list.isComputingLayout && list.adapter != null
                }
            }
            captureFrame(scope, window, "account")
            val checked = JSONArray()
            for (key in listOf("account_client_identity", "account_hide_mail_client", "account_hide_timezone")) {
                val label = onMain {
                    window.checkFocus()
                    val fragment = checkNotNull(fragment())
                    val list = fragment.listView
                    val positions = checkNotNull(list.adapter as? PreferencePositionCallback)
                    val position = positions.getPreferenceAdapterPosition(key)
                    check(position >= 0)
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                    checkNotNull(fragment.findPreference<Preference>(key)?.title).toString()
                }
                errorRecoveryWait("fully visible account preference $key") {
                    onMain {
                        window.checkFocus()
                        val list = fragment()?.listView ?: return@onMain false
                        !list.isComputingLayout && list.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                            visibleLabel(list, label)
                    }
                }
                checked.put(key)
            }
            routes.put(routeResult(window, title).put("reachablePreferences", checked))
        }
        val regularEditorSizes = withComposer(scope, session, fontScale = 1f) { window ->
            val editors = waitForEditors(window)
            val normal = onMain {
                window.checkFocus()
                listOf(editors.first, editors.second).associate { field ->
                    check(field.resources.configuration.fontScale == 1f && field.textSize.isFinite() && field.textSize > 0f)
                    field.id to field.textSize
                }
            }
            closeEmptyComposer(window, editors)
            normal
        }
        withComposer(scope, session) { window ->
            val title = waitForTitle(window)
            val editors = waitForEditors(window)
            val fields = onMain {
                window.checkFocus()
                check(editors.first.text.isEmpty() && editors.second.text.isEmpty())
                listOf(editors.first, editors.second).map { field ->
                    val regularSize = regularEditorSizes.getValue(field.id)
                    check(field.resources.configuration.fontScale == 2f &&
                        field.textSize.isFinite() && field.textSize > regularSize)
                    JSONObject().put("id", field.resources.getResourceEntryName(field.id))
                        .put("textSizePxAtOne", regularSize.toDouble())
                        .put("textSizePxAtTwo", field.textSize.toDouble()).put("lineHeightPx", field.lineHeight)
                }
            }
            routes.put(routeResult(window, title).put("editors", JSONArray(fields)))
            captureFrame(scope, window, "composer")
            closeEmptyComposer(window, editors)
        }
        guards.put("routes", routes)
    }

    @Test
    fun keepsComposerInputVisibleAboveTheLiveImeAtTwoTimesFontScale() =
        runFixture("primary-large-text-ime") { scope, session ->
            withComposer(scope, session) { window ->
                val title = waitForTitle(window)
                val (subject, body) = waitForEditors(window)
                val baseline = awaitIme(window, editor = null, visible = false)
                captureFrame(scope, window, "ime-baseline")
                onMain {
                    window.checkFocus()
                    check(subject.text.isEmpty() && body.text.isEmpty())
                    check(subject.requestFocus())
                    checkNotNull(window.root.windowInsetsController).show(WindowInsets.Type.ime())
                }
                val subjectOpen = awaitIme(window, editor = subject, visible = true)
                check(subjectOpen.viewport.bottom < baseline.viewport.bottom)
                captureFrame(scope, window, "subject-ime")
                onMain {
                    window.checkFocus()
                    check(subject.hasFocus() && subject.resources.configuration.fontScale == 2f)
                    val info = EditorInfo()
                    val connection = checkNotNull(subject.onCreateInputConnection(info))
                    try {
                        check(info.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NEXT)
                        check(connection.performEditorAction(EditorInfo.IME_ACTION_NEXT))
                    } finally {
                        connection.closeConnection()
                    }
                }
                val bodyOpen = awaitIme(window, editor = body, visible = true)
                check(bodyOpen.viewport.bottom < baseline.viewport.bottom)
                captureFrame(scope, window, "body-ime")
                onMain {
                    window.checkFocus()
                    check(body.hasFocus() && !subject.hasFocus() && body.resources.configuration.fontScale == 2f)
                    checkNotNull(window.root.windowInsetsController).hide(WindowInsets.Type.ime())
                }
                val restored = awaitIme(window, editor = body, visible = false)
                check(restored.viewport == baseline.viewport && restored.windowBounds == baseline.windowBounds)
                captureFrame(scope, window, "ime-restored")
                val result = routeResult(window, title)
                    .put("stimulus", "owned Subject InputConnection editor action Next")
                    .put("baseline", baseline.json()).put("subjectIme", subjectOpen.json())
                    .put("bodyIme", bodyOpen.json()).put("restored", restored.json())
                closeEmptyComposer(window, subject to body)
                result
            }
        }

    private fun runFixture(
        fixture: String,
        exercise: (RouteScope, HomeOverviewVisualFixtures.Session) -> JSONObject,
    ) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(Build.VERSION.SDK_INT == 36 && !IsolatedVisualDisplay.isActive())
        check(args.getString("visualDisplayIsolation") == "primary-owned-task")
        check(args.getString("visualFixtureScope") == "isolated-demo-$fixture" && args.getString("visualFixture") == fixture)
        val nonce = requireNotNull(args.getString("visualRouteNonce"))
        check(nonce.matches(Regex("[0-9a-f]{16}")) && args.getString("visualPrimaryDisplayLease") == nonce)
        val revision = requireNotNull(args.getString("visualSourceRevision"))
        check(revision.matches(Regex("[0-9a-f]{40}")))
        requireOfflineRecoveryFixture(context)
        check(instrumentation.context.packageName == context.packageName + ".tests")
        VisualFixtureAdapter.assertEmptyFixture(context)
        val originalScale = context.applicationContext.resources.configuration.fontScale
        val scope = RouteScope(nonce, originalScale)
        val session = HomeOverviewVisualFixtures.seed(context, populateInbox = false)
        val outcome = runCatching { exercise(scope, session).also { session.assertOwnedAccountsOnly() } }
        val cleanup = runCatching {
            onMain { check(liveActivities().isEmpty()) }
            session.close()
            VisualFixtureAdapter.assertEmptyFixture(context)
        }
        val result = outcome.getOrElse { primary ->
            cleanup.exceptionOrNull()?.let(primary::addSuppressed)
            throw primary
        }
        cleanup.getOrThrow()
        val finalScale = context.applicationContext.resources.configuration.fontScale
        check(finalScale == originalScale)
        val frames = publishFrames(scope)
        instrumentation.sendStatus(0, Bundle().apply {
            putString(
                "physicalLargeTextReceipt",
                result.put("fixture", fixture).put("sourceRevision", revision).put("nonce", nonce)
                    .put("applicationId", context.packageName).put("api", Build.VERSION.SDK_INT)
                    .put("displayId", Display.DEFAULT_DISPLAY).put("frames", frames)
                    .put("captureMethod", "PixelCopy.Request.Builder.ofWindow.View")
                    .put("applicationFontScaleBefore", originalScale.toDouble())
                    .put("applicationFontScaleAfter", finalScale.toDouble())
                    .put("syntheticAccountRegistryEmpty", true).toString(),
            )
        })
    }

    private fun <T> withComposer(
        scope: RouteScope,
        session: HomeOverviewVisualFixtures.Session,
        fontScale: Float = 2f,
        exercise: (OwnedWindow) -> T,
    ): T {
        val component = ComponentName(context, MessageCompose::class.java)
        val manager = context.packageManager
        val previous = manager.getComponentEnabledSetting(component)
        val info = manager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        check(!info.exported && info.applicationInfo.uid == Process.myUid())
        try {
            manager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP)
            return withWindow(
                scope,
                Intent(context, MessageCompose::class.java)
                    .setAction(MessageCompose.ACTION_COMPOSE)
                    .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString()),
                fontScale = fontScale,
                exercise = exercise,
            )
        } finally {
            manager.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP)
            check(manager.getComponentEnabledSetting(component) == previous)
        }
    }

    private fun <T> withWindow(
        scope: RouteScope,
        intent: Intent,
        fontScale: Float? = 2f,
        exercise: (OwnedWindow) -> T,
    ): T {
        val component = checkNotNull(intent.component)
        val info = context.packageManager.getActivityInfo(component, 0)
        check(component.packageName == context.packageName && !info.exported && info.applicationInfo.uid == Process.myUid())
        val manager = context.getSystemService(ActivityManager::class.java) ?: error("No task manager")
        val prior = onMain {
            check(liveActivities().isEmpty())
            taskIds(manager)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            .putExtra(NONCE_EXTRA, scope.nonce)
        when (fontScale) {
            1f -> intent.putExtra(MODE_EXTRA, REGULAR_TEXT_CONTROL)
            2f -> intent.putExtra(MODE_EXTRA, LARGE_TEXT_MODE)
            null -> Unit
            else -> error("Unexpected QA-only font scale")
        }
        check(manager.isActivityStartAllowedOnDisplay(context, Display.DEFAULT_DISPLAY, intent))
        var launched: Activity? = null
        var taskId: Int? = null
        var problem: Throwable? = null
        try {
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            val owner = instrumentation.startActivitySync(intent, options).also { launched = it }
            taskId = onMain {
                check(matches(owner, component, scope.nonce) && owner.isTaskRoot && owner.taskId !in prior)
                owner.taskId
            }
            errorRecoveryWait("focused owned $component") {
                onMain { owner.window.decorView.hasWindowFocus() && owner.window.decorView.isLaidOut }
            }
            val window = onMain {
                val task = checkNotNull(manager.appTasks.singleOrNull { it.taskInfo?.taskId == taskId })
                check(exclusiveTask(checkNotNull(task.taskInfo), component, scope.nonce))
                OwnedWindow(owner, component, scope, owner.window.decorView as ViewGroup, fontScale).also { it.checkFocus() }
            }
            return exercise(window)
        } catch (failure: Throwable) {
            problem = failure
            throw failure
        } finally {
            runCatching {
                removeOwnedTask(manager, component, scope.nonce, prior, launched, taskId)
            }.exceptionOrNull()?.let { cleanup ->
                val failure = problem
                if (failure == null) throw cleanup else failure.addSuppressed(cleanup)
            }
        }
    }

    private fun removeOwnedTask(
        manager: ActivityManager,
        component: ComponentName,
        nonce: String,
        prior: Set<Int>,
        launched: Activity?,
        taskId: Int?,
    ) {
        onMain {
            val owner = liveActivities().singleOrNull { matches(it, component, nonce) }
                ?: launched?.takeUnless { it.isDestroyed }
            if (owner != null) check(matches(owner, component, nonce))
            val id = taskId ?: owner?.taskId
            if (id == null) {
                check(taskIds(manager) == prior) { "A launch without an exact task identity requires reconciliation." }
                return@onMain
            }
            check(id !in prior && (owner == null || owner.taskId == id))
            val task = manager.appTasks.singleOrNull { it.taskInfo?.taskId == id }
            if (task != null) {
                val info = checkNotNull(task.taskInfo)
                check(exclusiveTask(info, component, nonce)) { "A different activity joined the owned task." }
                task.finishAndRemoveTask()
            } else {
                owner?.finish()
            }
        }
        errorRecoveryWait("restored QA task registry") {
            onMain { liveActivities().isEmpty() && taskIds(manager) == prior }
        }
    }

    private class OwnedWindow(
        val owner: Activity,
        private val component: ComponentName,
        private val scope: RouteScope,
        val root: ViewGroup,
        val fontScale: Float?,
    ) {
        private val token = checkNotNull(root.windowToken)
        fun checkFocus() {
            check(matches(owner, component, scope.nonce) && owner.isTaskRoot && !owner.isFinishing)
            check(ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) == Stage.RESUMED)
            check(root === owner.window.decorView && root.display?.displayId == Display.DEFAULT_DISPLAY)
            check(root.windowToken == token && root.applicationWindowToken == token && root.hasWindowFocus())
            check(root.isAttachedToWindow && root.isShown && root.windowVisibility == View.VISIBLE)
            check(owner.applicationContext.resources.configuration.fontScale == scope.originalScale)
            check(owner.resources.configuration.fontScale == (fontScale ?: scope.originalScale))
        }
    }

    private fun waitForTitle(window: OwnedWindow): TitleSample =
        stable("fully visible measured toolbar title") {
            window.checkFocus()
            val bar = window.root.findViewById<ViewGroup>(R.id.app_bar_layout) ?: return@stable null
            val expected = window.owner.title.toString()
            val label = bar.descendants.filterIsInstance<ParagraphView>().singleOrNull {
                it.isShown && it.getText() == expected
            } ?: return@stable null
            val paragraph = label.currentParagraph ?: return@stable null
            val bounds = label.visibleBounds() ?: return@stable null
            val intrinsics = paragraph.paragraphIntrinsics
            val resourceScale = label.resources.configuration.fontScale
            check(resourceScale == window.owner.resources.configuration.fontScale)
            check(intrinsics.density.fontScale == resourceScale)
            val sizePx = with(intrinsics.density) { intrinsics.style.fontSize.toPx() }
            val normal = Density(label.context.createConfigurationContext(Configuration().apply { fontScale = 1f }))
            val normalPx = with(normal) { intrinsics.style.fontSize.toPx() }
            check(normal.fontScale == 1f && normal.density == intrinsics.density.density)
            check(sizePx.isFinite() && (window.fontScale != 2f || sizePx > normalPx))
            check(bounds == label.bounds() && bar.bounds().contains(bounds))
            check(paragraph.height <= label.height - label.paddingTop - label.paddingBottom)
            check(!paragraph.didExceedMaxLines) { "The fixture's short toolbar title was truncated." }
            TitleSample(resourceScale, intrinsics.density.fontScale, sizePx, normalPx, bounds)
        }

    private fun routeResult(window: OwnedWindow, title: TitleSample): JSONObject = onMain {
        window.checkFocus()
        val bar = window.root.findViewById<View>(R.id.app_bar_layout)
        val content = window.root.findViewById<View>(R.id.content_container)
        val appRoot = window.root.findViewById<View>(R.id.coordinator_layout)
        val barBounds = bar.bounds()
        val contentBounds = content.bounds()
        check(appRoot.bounds().contains(barBounds) && appRoot.bounds().contains(contentBounds))
        check(barBounds.bottom == contentBounds.top && contentBounds.bottom == appRoot.bounds().bottom)
        check(content.height > content.paddingBottom)
        JSONObject().put("activity", window.owner.javaClass.name)
            .put("window", window.root.bounds().toShortString())
            .put("densityDpi", window.owner.resources.displayMetrics.densityDpi)
            .put("appBar", barBounds.toShortString()).put("content", contentBounds.toShortString())
            .put("title", title.json())
    }

    private fun waitForEditors(window: OwnedWindow): Pair<EditText, EditText> {
        lateinit var editors: Pair<EditText, EditText>
        errorRecoveryWait("real subject and body editors") {
            onMain {
                window.checkFocus()
                window.root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                val subject = window.owner.findViewById<EditText>(R.id.subject) ?: return@onMain false
                val body = window.owner.findViewById<EditText>(R.id.message_content) ?: return@onMain false
                if (!subject.isLaidOut || !body.isLaidOut || !subject.isShown || !body.isShown) return@onMain false
                editors = subject to body
                true
            }
        }
        return editors
    }

    private fun closeEmptyComposer(window: OwnedWindow, editors: Pair<EditText, EditText>) = onMain {
        window.checkFocus()
        check(editors.first.text.isEmpty() && editors.second.text.isEmpty())
        check(window.owner is MessageCompose)
        window.owner.onBackPressedDispatcher.onBackPressed()
    }

    private fun awaitIme(window: OwnedWindow, editor: EditText?, visible: Boolean): ImeSample =
        stable("owned composer IME and editor geometry") {
            window.checkFocus()
            val insets = window.root.rootWindowInsets ?: return@stable null
            val ime = insets.getInsets(WindowInsets.Type.ime())
            if (insets.isVisible(WindowInsets.Type.ime()) != visible || (ime.bottom > 0) != visible) return@stable null
            val view = window.owner.findViewById<EditText>(R.id.message_content)
            val scroll = generateSequence(view.parent) { it.parent }.filterIsInstance<NativeComposerContentView>().first()
            val viewport = scroll.visibleBounds() ?: return@stable null
            val bounds = window.owner.windowManager.currentWindowMetrics.bounds
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val safeBottom = bounds.bottom - maxOf(ime.bottom, bars.bottom)
            if (viewport.bottom > safeBottom || viewport.isEmpty) return@stable null
            val line = editor?.let {
                if (!it.hasFocus() || it.selectionStart < 0) return@stable null
                val layout = it.layout ?: return@stable null
                val row = layout.getLineForOffset(it.selectionStart)
                val editorBounds = it.bounds()
                val x = editorBounds.left + it.totalPaddingLeft - it.scrollX +
                    layout.getPrimaryHorizontal(it.selectionStart).toInt()
                val y = editorBounds.top + it.totalPaddingTop - it.scrollY
                if (x !in editorBounds.left..editorBounds.right) return@stable null
                Rect(maxOf(editorBounds.left, x - 1), y + layout.getLineTop(row),
                    minOf(editorBounds.right, x + 1), y + layout.getLineBottom(row))
            }
            if (line != null && (editor?.visibleBounds()?.contains(line) != true || !viewport.contains(line))) {
                return@stable null
            }
            ImeSample(Rect(bounds), viewport, ime.bottom, editor?.id, line)
        }

    private fun captureFrame(scope: RouteScope, window: OwnedWindow, phase: String) {
        val completed = CountDownLatch(1)
        val abandoned = AtomicBoolean(false)
        val image = AtomicReference<Bitmap?>()
        fun stamp(): Triple<Rect, Int, Int?> = onMain {
            window.checkFocus()
            val insets = checkNotNull(window.root.rootWindowInsets)
            Triple(window.root.bounds(), insets.getInsets(WindowInsets.Type.ime()).bottom, window.owner.currentFocus?.id)
        }
        val initial = stamp()
        try {
            onMain {
                window.checkFocus()
                val request = PixelCopy.Request.Builder.ofWindow(window.root).build()
                PixelCopy.request(request, window.owner.mainExecutor) { result ->
                    if (result.status == PixelCopy.SUCCESS) {
                        if (abandoned.get()) result.bitmap.recycle() else {
                            image.set(result.bitmap)
                            if (abandoned.get()) image.getAndSet(null)?.recycle()
                        }
                    }
                    completed.countDown()
                }
            }
            check(completed.await(5, TimeUnit.SECONDS))
            val bitmap = checkNotNull(image.get())
            check(bitmap.width == initial.first.width() && bitmap.height == initial.first.height())
            val png = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
            check(stamp() == initial)
            check(scope.frames.put(phase, png.toByteArray()) == null)
        } finally {
            abandoned.set(true)
            image.getAndSet(null)?.recycle()
        }
    }

    private fun publishFrames(scope: RouteScope): JSONArray {
        val output = File(context.filesDir, "visual-captures")
        check(output.isDirectory || output.mkdirs())
        val created = mutableListOf<File>()
        try {
            return JSONArray().also { frames ->
                scope.frames.forEach { (phase, png) ->
                    val file = File(output, "physical-large-text-${scope.nonce}-$phase.png")
                    check(file.createNewFile())
                    created.add(file)
                    file.writeBytes(png)
                    val sha = MessageDigest.getInstance("SHA-256").digest(png)
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    frames.put(JSONObject().put("phase", phase).put("png", file.name).put("sha256", sha))
                }
            }
        } catch (failure: Throwable) {
            created.forEach(File::delete)
            throw failure
        }
    }

    private fun <T : Any> stable(description: String, sample: () -> T?): T {
        var previous: T? = null
        var result: T? = null
        errorRecoveryWait(description) {
            onMain {
                val next = sample()
                val same = next != null && next == previous
                previous = next
                if (same) result = next
                same
            }
        }
        return checkNotNull(result)
    }

    private fun <T> onMain(work: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(work)) }
        return checkNotNull(result.get()).getOrThrow()
    }

    private fun liveActivities(): List<Activity> {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        return Stage.values().filter { it != Stage.DESTROYED }.flatMap { monitor.getActivitiesInStage(it) }
            .distinct().filter { it.packageName == context.packageName && it.applicationInfo.uid == Process.myUid() }
    }

    private class RouteScope(val nonce: String, val originalScale: Float) {
        val frames = linkedMapOf<String, ByteArray>()
    }

    private data class TitleSample(
        val resourceScale: Float, val paragraphScale: Float, val px: Float, val normalPx: Float, val bounds: Rect,
    ) {
        fun json() = JSONObject().put("resourceFontScale", resourceScale.toDouble())
            .put("paragraphFontScale", paragraphScale.toDouble()).put("resolvedSizePx", px.toDouble())
            .put("sameStyleAtOnePx", normalPx.toDouble()).put("bounds", bounds.toShortString())
    }

    private data class ImeSample(
        val windowBounds: Rect, val viewport: Rect, val imeBottom: Int, val editor: Int?, val caret: Rect?,
    ) {
        fun json() = JSONObject().put("window", windowBounds.toShortString()).put("viewport", viewport.toShortString())
            .put("imeBottomPx", imeBottom).put("editorId", editor).put("caretLine", caret?.toShortString())
    }

    private companion object {
        fun taskIds(manager: ActivityManager): Set<Int> =
            manager.appTasks.map { checkNotNull(it.taskInfo).taskId }.toSet()

        fun matches(owner: Activity, component: ComponentName, nonce: String): Boolean =
            owner.componentName == component && owner.intent?.component == component &&
                owner.intent?.getStringExtra(NONCE_EXTRA) == nonce && owner.applicationInfo.uid == Process.myUid() &&
                owner.display?.displayId == Display.DEFAULT_DISPLAY

        fun exclusiveTask(info: ActivityManager.RecentTaskInfo, component: ComponentName, nonce: String): Boolean =
            info.baseIntent.component == component && info.baseIntent.getStringExtra(NONCE_EXTRA) == nonce &&
                (info.numActivities == 1 && info.baseActivity == component && info.topActivity == component ||
                    info.numActivities == 0 && info.baseActivity == null && info.topActivity == null)

        fun View.bounds(): Rect {
            val origin = IntArray(2).also(::getLocationOnScreen)
            return Rect(origin[0], origin[1], origin[0] + width, origin[1] + height)
        }

        fun View.visibleBounds(): Rect? {
            val origin = IntArray(2).also(::getLocationOnScreen)
            val rect = Rect()
            if (!isShown || !getLocalVisibleRect(rect) || rect.isEmpty) return null
            return rect.apply { offset(origin[0], origin[1]) }
        }

        fun visibleLabel(list: RecyclerView, wanted: String): Boolean {
            val viewport = list.visibleBounds() ?: return false
            return list.descendants.any { view ->
                if (errorRecoveryText(view) != wanted) return@any false
                val bounds = view.bounds()
                if (view.visibleBounds() != bounds || !viewport.contains(bounds)) return@any false
                when (view) {
                    is ParagraphView -> view.currentParagraph?.let {
                        !it.didExceedMaxLines && it.height <= view.height - view.paddingTop - view.paddingBottom
                    } == true
                    is TextView -> view.layout?.let { layout ->
                        (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 } &&
                            layout.height <= view.height - view.totalPaddingTop - view.totalPaddingBottom
                    } == true
                    else -> false
                }
            }
        }
    }
}
