package app.smallthings.email.visual

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.core.view.GravityCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.drawerlayout.widget.DrawerLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.app.common.feature.account.AccountRemover
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import app.smallthings.email.legacy.ui.R
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class DrawerAccountCaptureFixture {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @OptIn(ExperimentalUuidApi::class)
    @Test fun captureActualDrawerStates() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-drawer-accounts")
        check(args.getString("visualFixture") == "home-drawer-accounts")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        assertNoLiveActivities()
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val primary = HomeOverviewVisualFixtures.seed(context)
        val second = AccountId(Uuid.random())
        val ids = setOf(primary.accountId, second)
        fun guard(requireBoth: Boolean = true) {
            VisualFixtureAdapter.assertIsolatedPackage(context)
            val accounts = manager.findAll()
            check(ids.size == 2 && accounts.all { it.id in ids })
            if (requireBoth) check(accounts.map { it.id }.toSet() == ids)
            check(accounts.all {
                it.incomingServerSettings.type == "demo" && it.outgoingServerSettings.type == "demo" &&
                    it.folderPushMode == FolderMode.NONE && it.folderSyncMode == FolderMode.NONE &&
                    it.automaticCheckIntervalMinutes == -1 && it.oAuthState == null &&
                    !it.isNotifyNewMail && !it.isNotifySync && it.profile.avatar.avatarImageUri == null
            })
        }
        try {
            val intent = primary.homeIntent()
            val first = checkNotNull(manager.findById(primary.accountId))
            val name = "Work Mail"
            val email = "work@example.invalid"
            manager.createSync(first.copy(
                id = second, accountNumber = first.accountNumber + 1, name = name, email = email,
                identities = first.identities.map { it.copy(email = email) },
                profile = first.profile.copy(id = second, name = name, color = 0xff96563e.toInt(),
                    avatar = AvatarDto(second, AvatarTypeDto.MONOGRAM, "WM", null, null)),
                inboxFolderId = null, autoExpandFolderId = null, isFinishedSetup = false,
            ))
            guard()
            runBlocking { koin.get<SpecialLocalFoldersCreator>().createSpecialLocalFolders(second) }
            val backend = koin.get<BackendManager>().getBackend(second)
            check(backend is DemoBackend && !backend.isPushCapable)
            backend.refreshFolderList()
            val inbox = koin.get<LocalStoreProvider>().getInstance(second).getFolder("inbox").also { it.open() }.databaseId
            check(inbox > 0)
            checkNotNull(manager.updateSync(second) { it.copy(inboxFolderId = inbox, autoExpandFolderId = inbox, isFinishedSetup = true) })
            IsolatedVisualDisplay.runIfRequested {
                check(IsolatedVisualDisplay.isActive())
                val capture = WindowCapture(instrumentation, { ids.map { it.toString() } }) { guard() }
                val home = IsolatedVisualDisplay.startActivity(intent) as MessageHomeActivity
                exercise(home, capture, name) { guard() }
            }
        } finally {
            assertNoLiveActivities()
            guard(requireBoth = false)
            if (manager.findById(second) != null) koin.get<AccountRemover>().removeAccount(second)
            primary.assertOwnedAccountsOnly()
            primary.close()
        }
    }

    private fun assertNoLiveActivities() {
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                monitor.getActivitiesInStage(stage).any { it.packageName == HomeOverviewVisualFixtures.expectedPackage }
            })
        }
    }

    private fun exercise(home: MessageHomeActivity, capture: WindowCapture, second: String, guard: () -> Unit) {
        val drawer = capture.onMain { home.findViewById<DrawerLayout>(R.id.navigation_drawer_layout) }
        val panel = capture.onMain {
            drawer.children.filterIsInstance<ViewGroup>().single { (it.layoutParams as DrawerLayout.LayoutParams).gravity != 0 }
        }
        fun waitFor(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 8_000
            while (!capture.onMain(condition)) {
                check(SystemClock.uptimeMillis() < deadline) { message }
                SystemClock.sleep(20)
            }
        }
        fun input(action: () -> Unit) {
            guard()
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView)
                action()
            }
        }
        fun open() {
            input { drawer.openDrawer(GravityCompat.START) }
            waitFor("Drawer did not finish opening") { drawer.isDrawerOpen(GravityCompat.START) }
        }
        fun closeFinished() = waitFor("Drawer did not finish closing") { !drawer.isDrawerVisible(GravityCompat.START) }
        fun control(label: String): View? {
            val text = panel.descendants.filterIsInstance<TextView>().singleOrNull {
                it.text.toString() == label && it.isShown && it.getGlobalVisibleRect(Rect())
            } ?: return null
            return generateSequence<View>(text) { it.parent as? View }.firstOrNull { it.isClickable }
        }
        fun click(label: String) = input { check(checkNotNull(control(label)).performClick()) }
        fun selected(label: String) = waitFor("Expected selected drawer row: " + label) { control(label)?.isSelected == true }

        open()
        selected("Inbox")
        capture.captureActivity(home, "home-drawer-selected-inbox")
        click("Outbox")
        closeFinished()
        open()
        selected("Outbox")
        capture.captureActivity(home, "home-drawer-selected-outbox")
        val header = capture.onMain { checkNotNull(control("Visual Mail")) as ViewGroup }
        click("Visual Mail")
        selected("Visual Mail")
        val baseline = capture.captureActivity(home, "home-drawer-selected-first-account")
        guard()
        val motion = capture.onMain { HeaderCapture(home, header, second) }
        try {
            input {
                motion.start()
                check(checkNotNull(control(second)).performClick())
            }
            if (motion.enabled) motion.result.get(5, TimeUnit.SECONDS)
            closeFinished()
            open()
            waitFor("Second account did not become the active header") { control(second) === header }
            selected("Inbox")
            capture.captureActivity(home, "home-drawer-switched-account")
            click(second)
            selected(second)
            capture.captureActivity(home, "home-drawer-selected-second-account")
            guard()
            if (motion.enabled) motion.write(baseline)
        } finally {
            capture.onMain { motion.close() }
        }
    }

    /** Read one genuinely rendered frame from this private window while the selected header is moving. */
    private inner class HeaderCapture(val home: MessageHomeActivity, val header: ViewGroup, val label: String) {
        val enabled = ValueAnimator.areAnimatorsEnabled()
        val result = CompletableFuture<Unit>()
        private val decor = home.window.decorView
        private val observer = decor.viewTreeObserver
        private val metadata = JSONObject()
        private var closed = false
        private var bitmap: Bitmap? = null
        private var commit: Runnable? = null
        private val listener = ViewTreeObserver.OnPreDrawListener {
            if (commit == null && !closed && !result.isDone) {
                runCatching {
                    val text = header.descendants.filterIsInstance<TextView>().firstOrNull { it.text.toString() == label }
                    val pane = text?.let { generateSequence<View>(it) { view -> view.parent as? View }
                        .takeWhile { view -> view !== header }.firstOrNull { view ->
                            view.alpha > 0.03f && view.alpha < 0.85f && view.translationX > 1f && view.getGlobalVisibleRect(Rect())
                        } }
                    if (pane != null) captureCommittedFrame(pane)
                }.onFailure { result.completeExceptionally(it) }
            }
            true
        }
        fun start() {
            if (!enabled) return
            check(decor.isHardwareAccelerated && observer.isAlive)
            observer.addOnPreDrawListener(listener)
        }
        private fun checkPose(view: View) {
            check(view.isAttachedToWindow && view.isShown && view.alpha > 0f && view.alpha < 1f &&
                view.translationX > 0f && view.getGlobalVisibleRect(Rect()))
        }
        private fun captureCommittedFrame(pane: View) {
            metadata.put("eligibleAlpha", pane.alpha.toDouble()).put("eligibleTranslationXPx", pane.translationX.toDouble())
            val boundWindow = checkNotNull(IsolatedVisualDisplay.snapshot(home, decor))
            val callback = Runnable {
                decor.post {
                    if (closed) return@post
                    runCatching {
                        check(checkNotNull(IsolatedVisualDisplay.snapshot(home, decor)) == boundWindow)
                        checkPose(pane)
                        metadata.put("requestAlpha", pane.alpha.toDouble()).put("requestTranslationXPx", pane.translationX.toDouble())
                        val image = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                        PixelCopy.request(home.window, image, { status ->
                            if (closed) {
                                image.recycle()
                            } else {
                                runCatching {
                                    check(status == PixelCopy.SUCCESS && IsolatedVisualDisplay.snapshot(home, decor) == boundWindow)
                                    checkPose(pane)
                                    metadata.put("copiedAlpha", pane.alpha.toDouble()).put("copiedTranslationXPx", pane.translationX.toDouble())
                                    bitmap = image
                                    result.complete(Unit)
                                }.onFailure { image.recycle(); result.completeExceptionally(it) }
                            }
                        }, Handler(Looper.getMainLooper()))
                    }.onFailure { result.completeExceptionally(it) }
                }
            }
            commit = callback
            observer.registerFrameCommitCallback(callback)
        }
        fun write(baseline: File) {
            val pixels = checkNotNull(bitmap)
            val json = JSONObject(File(baseline.parentFile, baseline.nameWithoutExtension + ".json").readText())
            val png = File(baseline.parentFile, "fork-home-drawer-account-transient-" + SystemClock.uptimeMillis() + ".png")
            png.outputStream().use { check(pixels.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val hash = MessageDigest.getInstance("SHA-256").digest(png.readBytes()).joinToString("") { "%02x".format(it) }
            json.put("fixture", "home-drawer-account-transient").put("captureMethod", "PixelCopy.Window.frameCommit")
                .put("png", png.name).put("pngSha256", hash).put("motion", metadata)
                .put("createdAtEpochMillis", System.currentTimeMillis()).put("settledBeforePng", baseline.name)
            File(png.parentFile, png.nameWithoutExtension + ".json").writeText(json.toString(2))
            instrumentation.sendStatus(0, Bundle().apply { putString("visualDrawerMotion", png.absolutePath) })
        }
        fun close() {
            closed = true
            if (observer.isAlive) {
                observer.removeOnPreDrawListener(listener)
                commit?.let(observer::unregisterFrameCommitCallback)
            }
            bitmap?.recycle()
        }
    }
}
