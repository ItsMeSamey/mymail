package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import android.widget.ViewAnimator
import androidx.core.view.descendants
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.SettingsListFragment
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

/** Explicit opt-in: true production home in the dedicated offline visual application only. */
@RunWith(AndroidJUnit4::class)
class HomeOverviewCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun captureActualHome() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-overview", "home-drawer", "home-archive-setup"),
        requiredScope = "isolated-demo-home",
    )

    @Test
    fun captureActualSettings() = captureOwnedAccountFixture(
        allowedFixtures = setOf("settings-main"),
        requiredScope = "isolated-demo-settings",
    )

    @Test
    fun captureActualMailboxPrivacy() = captureOwnedAccountFixture(
        allowedFixtures = setOf("settings-mailbox-privacy"),
        requiredScope = "isolated-demo-mailbox-settings",
    )

    @Test
    fun verifyOpenMessageFromInbox() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-open-message", "home-message-details"),
        requiredScope = "isolated-demo-open-message",
    )

    @Test
    fun measureReaderOpen() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-reader-timing"),
        requiredScope = "isolated-demo-reader-timing",
    )

    @Test
    fun verifyOpenedMessageReadState() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-open-mark-read"),
        requiredScope = "isolated-demo-mark-read",
    )

    @Test
    fun verifyMailboxRowBindingLifetime() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-row-binding-lifetime"),
        requiredScope = "isolated-demo-row-binding",
    )

    @Test
    fun verifyRestoredListAlias() = captureOwnedAccountFixture(
        allowedFixtures = setOf("home-restored-list-alias"),
        requiredScope = "isolated-demo-restoration",
    )

    private fun captureOwnedAccountFixture(allowedFixtures: Set<String>, requiredScope: String): Unit =
        IsolatedVisualDisplay.runIfRequested {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Visual capture is opt-in.", arguments.getString("visualCapture") == "true")
        check(arguments.getString("visualFixtureScope") == requiredScope)
        check(!arguments.getString("visualSourceRevision").isNullOrBlank()) {
            "A recorded source revision is required before seeding."
        }
        val fixture = checkNotNull(arguments.getString("visualFixture"))
        check(fixture in allowedFixtures)
        VisualFixtureAdapter.assertIsolatedPackage(instrumentation.targetContext)
        check(liveTargetActivities().isEmpty()) { "The isolated visual app already has a live Activity." }
        val session = HomeOverviewVisualFixtures.seed(instrumentation.targetContext)
        lateinit var capture: WindowCapture
        var activity: Activity? = null
        try {
            capture = WindowCapture(
                instrumentation,
                ownedSyntheticAccountIds = { listOf(session.accountId.toString()) },
            ) { session.assertOwnedAccountsOnly() }
            val home = if (fixture == "settings-mailbox-privacy") {
                IsolatedVisualDisplay.startActivity(
                    Intent(instrumentation.targetContext, AccountSettingsActivity::class.java)
                        .putExtra("accountUuid", session.accountId.toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } else if (fixture == "settings-main") {
                IsolatedVisualDisplay.startActivity(
                    Intent(instrumentation.targetContext, SettingsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } else {
                IsolatedVisualDisplay.startActivity(session.homeIntent())
            }
            activity = home
            if (fixture == "settings-mailbox-privacy") {
                check(home is AccountSettingsActivity)
                await("Real mailbox privacy controls did not bind.") {
                    session.assertOwnedAccountsOnly()
                    capture.onMain {
                        accountSettingsFragment(home)?.let { fragment ->
                            check(fragment.findPreference<Preference>("privacy_incognito_keyboard") == null) {
                                "Incognito keyboard belongs only in global Interaction settings."
                            }
                            mailboxPrivacyKeys.all { fragment.findPreference<Preference>(it) != null } &&
                                fragment.listView.isAttachedToWindow && fragment.listView.adapter != null &&
                                !fragment.listView.isComputingLayout
                        } == true
                    }
                }
                capture.onMain {
                    val list = checkNotNull(accountSettingsFragment(home)).listView
                    val positions = checkNotNull(list.adapter as? PreferencePositionCallback)
                    val position = positions.getPreferenceAdapterPosition("account_client_identity")
                    check(position >= 0) { "Mailbox privacy row is absent from the active adapter." }
                    val layout = checkNotNull(list.layoutManager as? LinearLayoutManager)
                    check(layout.orientation == RecyclerView.VERTICAL && !layout.reverseLayout && !layout.stackFromEnd)
                    // Preference scrolling only ensures one row is visible; it may anchor it at the bottom.
                    // Align the first real privacy row to the top so the following two can share the frame.
                    layout.scrollToPositionWithOffset(position, 0)
                }
                await("Mailbox privacy rows did not become visible together.") {
                    session.assertOwnedAccountsOnly()
                    capture.onMain {
                        val fragment = accountSettingsFragment(home) ?: return@onMain false
                        val list = fragment.listView
                        val visible = fullyVisibleMailboxText(list, home.window.decorView)
                        list.isShown && list.isAttachedToWindow && !list.isComputingLayout &&
                            list.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                            mailboxPrivacyKeys.all { key ->
                                fragment.findPreference<Preference>(key)?.title?.toString() in visible
                            }
                    }
                }
            } else if (fixture == "settings-main") {
                check(home is SettingsActivity)
                await("Real settings fragment did not bind its populated settings list.") {
                    session.assertOwnedAccountsOnly()
                    capture.onMain { settingsListReady(home) }
                }
            } else {
                check(home is MessageHomeActivity)
                await("Real inbox did not bind the expected demo message subjects.") {
                    session.assertOwnedAccountsOnly()
                    capture.onMain {
                        val texts = visibleText(home.window.decorView)
                        HomeOverviewVisualFixtures.expectedTextFragments.all { expected ->
                            texts.any { it.contains(expected) }
                        }
                    }
                }
            }
            if (fixture == "home-drawer") {
                capture.onMain {
                    home.findViewById<DrawerLayout>(R.id.navigation_drawer_layout)
                        .openDrawer(GravityCompat.START)
                }
                await("Real navigation drawer did not bind the synthetic account.") {
                    session.assertOwnedAccountsOnly()
                    capture.onMain {
                        home.findViewById<DrawerLayout>(R.id.navigation_drawer_layout)
                            .isDrawerOpen(GravityCompat.START) &&
                            visibleText(home.window.decorView).any { it.contains("Visual Mail") }
                    }
                }
            }
            if (fixture == "home-open-mark-read") {
                check(home is MessageHomeActivity && IsolatedVisualDisplay.isActive())
                val folder = GlobalContext.get().get<LocalStoreProvider>().getInstance(session.accountId).getFolder("inbox")
                fun read(uid: String) = checkNotNull(folder.getMessage(uid)).isSet(Flag.SEEN)
                val selected = "07-localpart-exceeds-length-limit"
                val adjacent = "06-inline-image-attachment"
                check(!read(selected) && !read(adjacent))
                verifyOpenMessageFromInbox(home, session, capture)
                await("Opening the selected message did not mark it read.") { read(selected) }
                check(!read(adjacent)) { "Prefetch marked an unopened neighboring message read." }
            } else if (fixture == "home-open-message" || fixture == "home-message-details") {
                check(home is MessageHomeActivity)
                verifyOpenMessageFromInbox(home, session, capture)
                if (fixture == "home-message-details") {
                    val panel = capture.onMain {
                        (home.window.decorView as android.view.ViewGroup).descendants.single { v ->
                            v.id == R.id.participants_container && v.isShown && v.getGlobalVisibleRect(android.graphics.Rect())
                        }
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView)
                        check(panel.performClick())
                    }
                    var sheet: androidx.fragment.app.DialogFragment? = null
                    await("Owned message details sheet") {
                        capture.onMain {
                            fun children(f: androidx.fragment.app.Fragment): List<androidx.fragment.app.Fragment> =
                                listOf(f) + f.childFragmentManager.fragments.filter { it.isAdded }.flatMap(::children)
                            sheet = home.supportFragmentManager.fragments.filter { it.isAdded }.flatMap(::children)
                                .filterIsInstance<androidx.fragment.app.DialogFragment>().singleOrNull {
                                    it.tag == "message_details" && it.activity === home && it.dialog?.window?.decorView?.hasWindowFocus() == true
                                }
                            sheet != null
                        }
                    }
                    val retained = checkNotNull(sheet)
                    capture.captureDialog(home, capture.onMain { retained.requireDialog() }, "reader-message-details")
                    capture.onMain { retained.dismiss() }
                    await("Back to reader") { capture.onMain { home.window.decorView.hasWindowFocus() } }
                }
            }
            if (fixture == "home-archive-setup") {
                check(home is MessageHomeActivity)
                ArchiveSetupVisualFixture.exercise(home, session, capture)
            } else if (fixture == "home-reader-timing") {
                check(home is MessageHomeActivity && IsolatedVisualDisplay.isActive())
                ReaderOpenTimingFixture.measure(home, session, capture)
            } else if (fixture == "home-row-binding-lifetime") {
                check(home is MessageHomeActivity)
                MailboxRowBindingFixture.verify(home, session, capture)
            } else if (fixture == "home-restored-list-alias") {
                check(home is MessageHomeActivity)
                RestoredListAliasFixture.verify(home, session, capture)
            } else {
                capture.captureActivity(home, fixture)
            }
        } finally {
            try {
                activity?.let { host ->
                    capture.onMain { host.finish() }
                    await("Home Activity must finish before removing its synthetic account.") {
                        capture.onMain {
                            host.isDestroyed ||
                                ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(host) == Stage.DESTROYED
                        }
                    }
                }
            } finally {
                // startActivitySync can fail after launch but before returning the Activity.
                // Never remove storage while any target Activity (including an unknown one) owns it.
                instrumentation.waitForIdleSync()
                check(liveTargetActivities().isEmpty()) {
                    "A visual Activity is still live; synthetic account cleanup was skipped."
                }
                session.close()
            }
        }
    }

    private fun verifyOpenMessageFromInbox(
        home: MessageHomeActivity,
        session: HomeOverviewVisualFixtures.Session,
        capture: WindowCapture,
    ) {
        val expectedSubject = "Localpart of email address exceeds 64 characters"
        capture.onMain {
            val inbox = checkNotNull(home.findViewById<RecyclerView>(R.id.message_list))
            val row = (0 until inbox.childCount).map(inbox::getChildAt).single { child ->
                visibleText(child).any { expectedSubject in it }
            }
            val message = checkNotNull((row as? ViewGroup)?.getChildAt(0)) {
                "The RecyclerView holder did not contain a message view."
            }
            check(message.performClick()) { "The real message row did not accept the click." }
        }
        lateinit var body: WebView
        var geometry = "Reader page not attached"
        await("The clicked message did not show its subject and body.", { geometry }) {
            session.assertOwnedAccountsOnly()
            capture.onMain {
                val reader = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return@onMain false
                val page = reader.descendants.filterIsInstance<ViewGroup>().firstOrNull {
                    it.id == R.id.message_view && it.findViewById<TextView>(R.id.subject)?.text?.toString() == expectedSubject
                } ?: return@onMain false
                val subject = page.findViewById<TextView>(R.id.subject)
                val scroll = page.findViewById<View>(R.id.message_scrollview)
                val animator = page.findViewById<ViewAnimator>(R.id.message_layout_animator)
                val web = page.findViewById<WebView>(R.id.message_content)
                geometry = "page=${page.width}x${page.height} scroll=${scroll.width}x${scroll.height} " +
                    "subject=${subject.width}x${subject.height} animator=${animator.displayedChild} " +
                    "web=${web?.width}x${web?.height} progress=${web?.progress}"
                if (web == null || animator.displayedChild != 2 || web.progress != 100 || web.contentHeight <= 0 ||
                    !subject.hasVisibleBounds() || !web.hasVisibleBounds()
                ) return@onMain false
                body = web
                true
            }
        }
        // Verify the seeded MIME body in the loaded document, then remove the search highlight for capture.
        var bodyMatches: Int? = null
        capture.onMain {
            body.setFindListener { _, count, done -> if (done) bodyMatches = count }
            body.findAllAsync("You should still be able to read this message.")
        }
        await("WebView did not finish searching the loaded message.") { capture.onMain { bodyMatches != null } }
        var frameReady = false
        capture.onMain {
            body.setFindListener(null)
            body.clearMatches()
            check(checkNotNull(bodyMatches) > 0) { "The displayed document did not contain the seeded email body." }
            body.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { body.postOnAnimation { frameReady = true } }
            })
        }
        await("The loaded email body did not reach a visible frame.") {
            capture.onMain { frameReady && body.hasVisibleBounds() }
        }
    }

    private fun View.hasVisibleBounds(): Boolean =
        isAttachedToWindow && isShown && windowVisibility == View.VISIBLE &&
            generateSequence(this) { it.parent as? View }.all { it.alpha > 0f } &&
            getGlobalVisibleRect(Rect())

    /** Read only the current owned list; native toggles use ParagraphView, actions use NativeText. */
    private fun fullyVisibleMailboxText(list: RecyclerView, decor: View): List<String> {
        val viewport = Rect()
        val windowBounds = Rect()
        if (!list.getGlobalVisibleRect(viewport) || !decor.getGlobalVisibleRect(windowBounds) ||
            !viewport.intersect(windowBounds) || viewport.isEmpty
        ) return emptyList()
        fun collect(view: View): List<String> {
            if (!view.isShown || !view.isAttachedToWindow) return emptyList()
            val label = when (view) {
                is TextView -> view.text.toString()
                is ParagraphView -> view.getText()
                else -> null
            }
            val bounds = Rect()
            val own = if (!label.isNullOrEmpty() && view.width > 0 && view.height > 0 &&
                view.getGlobalVisibleRect(bounds) && bounds.width() == view.width && bounds.height() == view.height &&
                viewport.contains(bounds)
            ) listOf(label) else emptyList()
            return if (view is ViewGroup) {
                own + (0 until view.childCount).flatMap { collect(view.getChildAt(it)) }
            } else own
        }
        return collect(list)
    }

    private val mailboxPrivacyKeys = listOf(
        "account_client_identity", "account_hide_mail_client", "account_hide_timezone",
    )

    private fun accountSettingsFragment(activity: AccountSettingsActivity): AccountSettingsFragment? =
        activity.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
            .singleOrNull { it.isAdded && it.isVisible }

    private fun settingsListReady(activity: SettingsActivity): Boolean {
        fun find(manager: FragmentManager): SettingsListFragment? {
            for (fragment in manager.fragments.filter { it.isAdded }) {
                if (fragment is SettingsListFragment && fragment.isVisible) return fragment
                find(fragment.childFragmentManager)?.let { return it }
            }
            return null
        }
        val fragment = find(activity.supportFragmentManager) ?: return false
        val list = fragment.view?.findViewById<RecyclerView>(R.id.settings_list) ?: return false
        if (!list.isShown || !list.isAttachedToWindow || list.isComputingLayout ||
            list.scrollState != RecyclerView.SCROLL_STATE_IDLE || list.childCount == 0 ||
            (list.adapter?.itemCount ?: 0) == 0
        ) return false
        // These are real bound top-level controls. The owned account check remains independent.
        val texts = visibleText(list)
        return listOf(R.string.display_preferences, R.string.interaction_preferences).all { resource ->
            activity.getString(resource) in texts
        }
    }

    private fun liveTargetActivities(): List<Activity> {
        val result = AtomicReference<List<Activity>>()
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            result.set(
                Stage.values().filter { it != Stage.DESTROYED }
                    .flatMap { monitor.getActivitiesInStage(it) }
                    .distinct()
                    .filter { it.packageName == HomeOverviewVisualFixtures.expectedPackage },
            )
        }
        return checkNotNull(result.get())
    }

    private fun visibleText(root: View): List<String> {
        if (!root.isShown) return emptyList()
        val own = if (root is TextView) listOf(root.text.toString()) else emptyList()
        return if (root is ViewGroup) {
            own + (0 until root.childCount).flatMap { visibleText(root.getChildAt(it)) }
        } else own
    }

    private fun await(message: String, details: () -> String = { "" }, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) { "$message ${details()}".trimEnd() }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(50)
        }
    }
}
