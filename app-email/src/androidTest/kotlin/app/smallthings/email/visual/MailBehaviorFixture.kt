package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.app.common.feature.account.AccountRemover
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal class MailBehaviorFixture private constructor(
    val first: HomeOverviewVisualFixtures.Session,
    val second: AccountId,
    val homeIntent: Intent,
) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val manager = GlobalContext.get().get<LegacyAccountManager>()
    val capture = WindowCapture(instrumentation, { listOf(first.accountId.toString(), second.toString()) }) { guard() }

    fun guard(allowMissing: Boolean = false) {
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val accounts = manager.findAll()
        val expected = setOf(first.accountId, second)
        check(accounts.all { it.id in expected && it.incomingServerSettings.type == "demo" &&
            it.outgoingServerSettings.type == "demo" && it.oAuthState == null && it.automaticCheckIntervalMinutes == -1 })
        for (account in accounts) {
            check(account.folderPushMode == app.smallthings.email.core.android.account.FolderMode.NONE &&
                account.folderSyncMode == app.smallthings.email.core.android.account.FolderMode.NONE &&
                !account.isNotifyNewMail && !account.isNotifySync)
            val raw = account.profile.avatar.avatarImageUri ?: continue
            val uri = Uri.parse(raw)
            val path = File(checkNotNull(uri.path)).canonicalFile
            check(account.id == second && uri.scheme == "file" &&
                path.parentFile == File(context.filesDir, "account_avatars").canonicalFile &&
                path.name.startsWith(second.toString() + "-"))
        }
        if (!allowMissing) check(accounts.map { it.id }.toSet() == expected)
    }

    fun launch(intent: Intent): Activity {
        guard()
        check(IsolatedVisualDisplay.isActive())
        return IsolatedVisualDisplay.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun finish(activity: Activity) {
        capture.onMain { IsolatedVisualDisplay.checkActivity(activity); activity.finish() }
        until("owned activity destruction") { capture.onMain { activity.isDestroyed } }
    }

    fun until(description: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        do {
            if (ready()) return
            SystemClock.sleep(35)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for " + description)
    }

    fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.isEnabled && view.getLocalVisibleRect(Rect())

    fun text(view: View): String? = when (view) {
        is TextView -> view.text?.toString()
        is ParagraphView -> view.getText().toString()
        else -> null
    }

    fun label(root: View, value: String): View? {
        val views = if (root is ViewGroup) sequenceOf(root) + root.descendants else sequenceOf(root)
        return views.firstOrNull { v ->
            visible(v) && listOf(text(v), v.contentDescription?.toString(), v.tooltipText?.toString(),
                v.createAccessibilityNodeInfo()?.contentDescription?.toString()).any { it?.lines()?.map(String::trim)?.contains(value) == true }
        }
    }

    fun res(key: String): Int = context.resources.getIdentifier(key, "id", context.packageName).also { check(it != 0) }
    fun string(key: String): String = context.getString(context.resources.getIdentifier(key, "string", context.packageName).also { check(it != 0) })

    fun tap(
        host: Activity,
        window: View,
        afterDispatch: ((target: View, action: Int, x: Float, y: Float) -> Unit)? = null,
        locate: () -> View?,
    ) {
        guard()
        until("visible action target") {
            capture.onMain {
                val v = locate()?.takeIf { visible(it) && it.rootView === window } ?: return@onMain false
                IsolatedVisualDisplay.beforeLocalInput(host, window)
                val rect = Rect().also { check(v.getLocalVisibleRect(it)) }
                val at = IntArray(2).also(v::getLocationInWindow)
                val origin = IntArray(2).also(window::getLocationInWindow)
                val x = at[0] - origin[0] + rect.exactCenterX()
                val y = at[1] - origin[1] + rect.exactCenterY()
                check(x >= 0 && x < window.width && y >= 0 && y < window.height)
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        check(window.dispatchTouchEvent(event))
                        afterDispatch?.invoke(v, action, x, y)
                    } finally { event.recycle() }
                }
                true
            }
        }
    }

    fun click(host: Activity, window: View, value: String) = tap(host, window) { label(window, value) }

    fun popup(host: Activity): View {
        var found: View? = null
        until("focused owned popup") {
            found = capture.onMain {
                IsolatedVisualDisplay.checkActivity(host)
                WindowInspector.getGlobalWindowViews().singleOrNull {
                    it !== host.window.decorView && it.display?.displayId == host.display?.displayId &&
                        it.context.packageName == context.packageName && visible(it) && it.hasWindowFocus()
                }
            }
            found != null
        }
        return checkNotNull(found)
    }

    private fun seedSecond() {
        val a = checkNotNull(manager.findById(first.accountId))
        val name = "Work Mail"
        val email = "work@example.invalid"
        manager.createSync(a.copy(id = second, accountNumber = a.accountNumber + 1, name = name, email = email,
            identities = a.identities.map { it.copy(email = email) },
            profile = a.profile.copy(id = second, name = name, avatar = AvatarDto(second, AvatarTypeDto.MONOGRAM, "WM", null, null)),
            inboxFolderId = null, autoExpandFolderId = null, isFinishedSetup = false))
        guard()
        val koin = GlobalContext.get()
        runBlocking { koin.get<SpecialLocalFoldersCreator>().createSpecialLocalFolders(second) }
        val backend = koin.get<BackendManager>().getBackend(second)
        check(backend is DemoBackend && !backend.isPushCapable)
        backend.refreshFolderList()
        val folder = koin.get<LocalStoreProvider>().getInstance(second).getFolder("inbox").also { it.open() }
        checkNotNull(manager.updateSync(second) {
            it.copy(inboxFolderId = folder.databaseId, autoExpandFolderId = folder.databaseId, isFinishedSetup = true)
        })
    }

    companion object {
        @OptIn(ExperimentalUuidApi::class)
        fun run(route: String, scope: String = "isolated-mail-behavior", test: MailBehaviorFixture.() -> Unit) {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("visualCapture") == "true")
            check(args.getString("visualFixtureScope") == scope && args.getString("visualFixture") == route)
            check(args.getString("visualDisplayIsolation") == "private-own-focus" && args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
            val ins = InstrumentationRegistry.getInstrumentation()
            val context = ins.targetContext
            fun assertNoActivity() = ins.runOnMainSync {
                val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                    monitor.getActivitiesInStage(stage).any { it.packageName == context.packageName }
                })
            }
            VisualFixtureAdapter.assertEmptyFixture(context)
            assertNoActivity()
            val first = HomeOverviewVisualFixtures.seed(context)
            val fixture = MailBehaviorFixture(first, AccountId(Uuid.random()), first.homeIntent())
            try {
                fixture.seedSecond()
                IsolatedVisualDisplay.runIfRequested { fixture.test() }
            } finally {
                assertNoActivity()
                fixture.guard(allowMissing = true)
                ins.waitForIdleSync()
                val marker = CountDownLatch(1)
                GlobalContext.get().get<MessagingController>().putBackground("fixture mail behavior cleanup", null) { marker.countDown() }
                check(marker.await(10, TimeUnit.SECONDS))
                ins.waitForIdleSync()
                if (fixture.manager.findById(fixture.second) != null) GlobalContext.get().get<AccountRemover>().removeAccount(fixture.second)
                first.close()
            }
        }
    }
}
