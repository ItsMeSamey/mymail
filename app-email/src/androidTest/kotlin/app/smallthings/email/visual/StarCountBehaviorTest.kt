package app.smallthings.email.visual

import android.graphics.Rect
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.Toolbar
import android.view.ViewGroup
import androidx.core.view.GravityCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.drawerlayout.widget.DrawerLayout
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.update
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeTopBarAction

@RunWith(AndroidJUnit4::class)
class StarCountBehaviorTest {
    @Test
    fun drawerCountsTrackPreferenceAndMessageMutationsAcrossAccounts() = MailBehaviorFixture.run("drawer-star-count-behavior") {
        val koin = GlobalContext.get()
        val settings = koin.get<GeneralSettingsManager>()
        val original = settings.getConfig().display.inboxSettings.isShowStarredCount
        val originalNavigation = settings.getConfig().interaction.messageViewPostMarkAsUnreadNavigation
        fun configure(showStars: Boolean, navigation: PostMarkAsUnreadNavigation) = settings.update { s ->
            s.copy(display = s.display.copy(inboxSettings = s.display.inboxSettings.copy(isShowStarredCount = showStars)),
                interaction = s.interaction.copy(messageViewPostMarkAsUnreadNavigation = navigation))
        }
        val counts = koin.get<MessageCountsProvider>()
        val folder = koin.get<LocalStoreProvider>().getInstance(first.accountId).getFolder("inbox").also { it.open() }
        val initial = folder.messages
        check(initial.map { it.uid }.toSet() == HomeOverviewVisualFixtures.expectedInboxMessageIds)
        val firstUid = "07-localpart-exceeds-length-limit"
        val nextUid = "06-inline-image-attachment"
        val firstTitle = "Localpart of email address exceeds 64 characters"
        val nextTitle = "Inline image attachment"
        folder.setFlags(initial, setOf(Flag.SEEN), true)
        folder.setFlags(initial, setOf(Flag.FLAGGED), false)
        folder.setFlags(listOf(checkNotNull(folder.getMessage(firstUid))), setOf(Flag.FLAGGED), true)
        fun assertStore(starred: Set<String>, unread: Set<String> = emptySet()) {
            until("individual message flags and account counts") {
                val rows = folder.messages
                val current = counts.getMessageCounts(first.accountId)
                rows.map { it.uid }.toSet() == HomeOverviewVisualFixtures.expectedInboxMessageIds &&
                    rows.filterNot { it.isSet(Flag.SEEN) }.map { it.uid }.toSet() == unread &&
                    rows.filter { it.isSet(Flag.FLAGGED) }.map { it.uid }.toSet() == starred &&
                    current.starred == starred.size && current.unread == unread.size &&
                    counts.getMessageCounts(second).let { it.starred == 0 && it.unread == 0 }
            }
        }
        try {
            configure(false, PostMarkAsUnreadNavigation.ReturnToMessageList)
            var home = launch(homeIntent) as MessageHomeActivity
            fun decor() = home.window.decorView as ViewGroup
            fun drawer() = home.findViewById<DrawerLayout>(res("navigation_drawer_layout"))
            fun setDrawer(open: Boolean) {
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor())
                    if (open) drawer().openDrawer(GravityCompat.START) else drawer().closeDrawer(GravityCompat.START)
                }
                until("drawer open=" + open) {
                    capture.onMain { if (open) drawer().isDrawerOpen(GravityCompat.START) else !drawer().isDrawerVisible(GravityCompat.START) }
                }
            }
            fun panel(): ViewGroup = drawer().children.filterIsInstance<ViewGroup>().single {
                (it.layoutParams as DrawerLayout.LayoutParams).gravity != 0
            }
            fun list(): RecyclerView? = panel().descendants.filterIsInstance<RecyclerView>().singleOrNull {
                it.id == res("navigation_drawer_native_list") && visible(it) && it.alpha == 1f
            }
            fun row(name: String): ViewGroup? = list()?.children?.filterIsInstance<ViewGroup>()?.singleOrNull { root ->
                root.descendants.any { visible(it) && text(it) == name }
            }
            fun badge(name: String, count: Int, unread: Int = 0) {
                until("drawer row " + name + " shows " + count + " starred and " + unread + " unread") {
                    capture.onMain {
                        val target = row(name) ?: return@onMain false
                        val values = target.descendants.filter(::visible).mapNotNull { text(it)?.toIntOrNull() }.toList()
                        values == listOf(count, unread).filter { it > 0 }
                    }
                }
            }
            fun switchHeader(name: String) = tap(home, decor()) {
                val p = panel()
                p.descendants.firstOrNull { v -> visible(v) && text(v) == name &&
                    generateSequence(v.parent as? View) { it.parent as? View }.none { it is RecyclerView } }
            }
            fun checkDrawer(count: Int, unread: Int = 0, captureId: String? = null) {
                setDrawer(true)
                badge("Inbox", count, unread)
                if (captureId != null) capture.captureActivity(home, "$captureId-folders")
                switchHeader("Visual Mail")
                badge("Visual Mail", count, unread)
                badge("Work Mail", 0)
                if (captureId != null) capture.captureActivity(home, "$captureId-accounts")
                switchHeader(string("navigation_drawer_dropdown_avount_view_selection_title"))
                badge("Inbox", count, unread)
                setDrawer(false)
            }
            fun toggleSetting(value: Boolean) {
                val prefs = launch(GeneralSettingsActivity.getIntent(context, "display_preferences")) as GeneralSettingsActivity
                until("visible starred-count preference") {
                    capture.onMain {
                        val f = prefs.supportFragmentManager.fragments.filterIsInstance<GeneralSettingsFragment>()
                            .singleOrNull { it.isVisible && it.view != null } ?: return@onMain false
                        val recycler = f.listView
                        val position = (recycler.adapter as? PreferencePositionCallback)?.getPreferenceAdapterPosition("show_starred_count") ?: -1
                        if (position < 0) return@onMain false
                        val v = recycler.findViewHolderForAdapterPosition(position)?.itemView
                        if (v != null && visible(v)) true else {
                            (recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                            false
                        }
                    }
                }
                click(prefs, prefs.window.decorView, string("show_starred_count_title"))
                until("persisted show starred count=" + value) { settings.getConfig().display.inboxSettings.isShowStarredCount == value }
                finish(prefs)
                until("return to same home activity") { capture.onMain { decor().hasWindowFocus() } }
            }
            fun listStar(title: String) = tap(home, decor()) {
                val list = home.findViewById<RecyclerView>(res("message_list"))
                list.children.singleOrNull { it.findViewById<View>(res("message_list_first_line"))?.let(::text) == title }
                    ?.findViewById(res("message_list_star"))
            }
            assertStore(setOf(firstUid))
            checkDrawer(0)
            toggleSetting(true)
            checkDrawer(1)
            listStar(nextTitle)
            assertStore(setOf(firstUid, nextUid))
            checkDrawer(2)
            click(home, decor(), firstTitle)
            until("identified active reader") { capture.onMain {
                home.findViewById<ViewGroup>(res("message_view_container"))?.let { label(it, firstTitle) } != null
            } }
            tap(home, decor()) { home.findViewById(res("flagged")) }
            assertStore(setOf(nextUid))
            capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor()); home.onBackPressedDispatcher.onBackPressed() }
            checkDrawer(1)
            listStar(nextTitle)
            assertStore(emptySet())
            checkDrawer(0)
            listStar("Thread")
            val starredThread = setOf("03-thread-1", "04-thread-2")
            assertStore(starredThread)
            checkDrawer(2)

            click(home, decor(), firstTitle)
            fun actionSnapshot(): String = runCatching {
                val allowed = HomeOverviewVisualFixtures.expectedInboxMessageIds
                val container = home.supportFragmentManager.fragments.filterIsInstance<MessageViewContainerFragment>().singleOrNull { it.isAdded }
                val selected = container?.messageReference?.uid?.takeIf { it in allowed }
                val resumed = container?.childFragmentManager?.fragments?.filterIsInstance<MessageViewFragment>()
                    ?.filter { it.isResumed }?.mapNotNull { child ->
                        child.messageReference.uid.takeIf { it in allowed }?.let { uid ->
                            "$uid(menuVisible=${child.isMenuVisible},viewState=${child.viewLifecycleOwner.lifecycle.currentState})"
                        }
                    }
                val toggleId = res("toggle_unread")
                val toggle = home.findViewById<View>(toggleId)
                val bounds = Rect().also { toggle?.getGlobalVisibleRect(it) }
                val item = home.findViewById<Toolbar>(res("toolbar"))?.menu?.findItem(toggleId)
                "selected=$selected resumed=$resumed parentActive=${container?.isActive} " +
                    "buttonDescription=${toggle?.contentDescription} buttonBounds=$bounds " +
                    "itemIdentity=${System.identityHashCode(item)} itemVisible=${item?.isVisible} " +
                    "itemEnabled=${item?.isEnabled} itemTitle=${item?.title} " +
                    "listVisible=${home.findViewById<RecyclerView>(res("message_list"))?.let(::visible)}"
            }.getOrElse { "snapshot unavailable: " + it.javaClass.simpleName }
            val inputProbe = mutableListOf<String>()
            fun snapshotInput(target: View, phase: String, x: Float? = null, y: Float? = null) {
                // Same installed app and original touch path. Inspect only its retained button and bbab190 controller.
                inputProbe += runCatching {
                    val toolbar = home.findViewById<Toolbar>(res("toolbar"))
                    val button = target as NativeTopBarAction
                    check(button === toolbar.findViewById<View>(res("toggle_unread")))
                    val leaf = button.accessibilityAction
                    check(leaf.javaClass.name == "smallthingz.ui.components.NativeTopBarActionLeaf")
                    fun field(owner: Any, name: String): Any? =
                        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
                    fun read(block: () -> Any?): String =
                        runCatching { block().toString() }.getOrElse { "unknown(" + it.javaClass.simpleName + ")" }

                    val item = toolbar.menu.findItem(button.id)
                    val captured = read {
                        val callback = requireNotNull(field(leaf, "click"))
                        val matches = callback.javaClass.declaredFields.asSequence().filter {
                            !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive
                        }.mapNotNull { it.apply { isAccessible = true }.get(callback) as? MenuItem }.toList()
                        if (matches.size != 1 || item == null) "unknown(captures=" + matches.size + ")"
                        else "matches=" + (matches.single() === item)
                    }
                    val pointerState = read {
                        val controller = requireNotNull(field(leaf, "controller"))
                        val pointer = field(controller, "pointer")
                        val press = pointer?.let { requireNotNull(field(it, "press")) }
                        "owns=" + field(controller, "ownsTouchStream") + " generation=" + field(controller, "generation") +
                            " pointer=" + (pointer != null) + " enabledAtDown=" + pointer?.let { field(it, "enabledAtDown") } +
                            " local=" + press?.let { field(it, "x").toString() + "," + field(it, "y") }
                    }
                    val bounds = Rect().also { leaf.getGlobalVisibleRect(it) }
                    "$phase target=($x,$y) bounds=$bounds leafEnabled=${leaf.isEnabled} " +
                        "leafWindowFocus=${leaf.hasWindowFocus()} liveItem=${System.identityHashCode(item)} $captured $pointerState"
                }.getOrElse { "$phase unavailable(" + it.javaClass.simpleName + ")" }
            }
            var beforeTap = "target not reached"
            tap(home, decor(), afterDispatch = { target, action, x, y ->
                snapshotInput(target, if (action == MotionEvent.ACTION_DOWN) "down" else "up", x, y)
            }) {
                val page = home.findViewById<ViewGroup>(res("message_view_container"))
                if (page != null && label(page, firstTitle) != null) home.findViewById<View>(res("toggle_unread"))
                    ?.also { beforeTap = actionSnapshot(); inputProbe.clear(); snapshotInput(it, "before") } else null
            }
            val afterTap = capture.onMain { actionSnapshot() }
            try {
                assertStore(starredThread, unread = setOf(firstUid))
            } catch (failure: IllegalStateException) {
                // Report only messages from the fixed local DemoBackend fixture. Preserve the primary assertion.
                runCatching {
                    guard()
                    val rows = folder.messages
                    val allowed = HomeOverviewVisualFixtures.expectedInboxMessageIds
                    check(rows.all { it.uid in allowed })
                    val actualUnread = rows.filterNot { it.isSet(Flag.SEEN) }.map { it.uid }.sorted()
                    val actualStarred = rows.filter { it.isSet(Flag.FLAGGED) }.map { it.uid }.sorted()
                    val primary = counts.getMessageCounts(first.accountId)
                    val other = counts.getMessageCounts(second)
                    val state = capture.onMain {
                        IsolatedVisualDisplay.checkActivity(home)
                        val reader = home.findViewById<ViewGroup>(res("message_view_container"))
                        val list = home.findViewById<RecyclerView>(res("message_list"))
                        val toggle = home.findViewById<View>(res("toggle_unread"))
                        "listVisible=${list?.let(::visible)} readerVisible=${reader?.let(::visible)} " +
                            "firstTitleVisible=${reader?.let { label(it, firstTitle) != null }} " +
                            "toggleVisible=${toggle?.let(::visible)} focused=${home.window.decorView.hasWindowFocus()}"
                    }
                    val navigation = settings.getConfig().interaction.messageViewPostMarkAsUnreadNavigation
                    failure.addSuppressed(AssertionError(
                        "Synthetic inbox rows=${rows.size}/${allowed.size}, expectedUnread=$firstUid actualUnread=$actualUnread, " +
                            "expectedStarred=${starredThread.sorted()} actualStarred=$actualStarred, " +
                            "primaryStarred=${primary.starred} primaryUnread=${primary.unread} " +
                            "secondaryStarred=${other.starred} secondaryUnread=${other.unread} navigation=$navigation $state before=[$beforeTap] after=[$afterTap] input=$inputProbe",
                    ))
                }.onFailure { failure.addSuppressed(it) }
                throw failure
            }
            until("manual unread returns to the inbox") { capture.onMain {
                home.findViewById<RecyclerView>(res("message_list"))?.let(::visible) == true
            } }
            checkDrawer(2, unread = 1, captureId = "drawer-star-and-unread")
            click(home, decor(), firstTitle)
            assertStore(starredThread)
            capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor()); home.onBackPressedDispatcher.onBackPressed() }
            checkDrawer(2)
            setDrawer(true)
            switchHeader("Visual Mail")
            tap(home, decor()) { row("Work Mail")?.let { label(it, "Work Mail") } }
            until("second account selected") { capture.onMain { !drawer().isDrawerVisible(GravityCompat.START) } }
            setDrawer(true)
            badge("Inbox", 0)
            switchHeader("Work Mail")
            badge("Visual Mail", 2)
            badge("Work Mail", 0)
            tap(home, decor()) { row("Visual Mail")?.let { label(it, "Visual Mail") } }
            until("first account selected") { capture.onMain { !drawer().isDrawerVisible(GravityCompat.START) } }
            checkDrawer(2)
            toggleSetting(false)
            checkDrawer(0)
            finish(home)
            home = launch(homeIntent) as MessageHomeActivity
            checkDrawer(0)
            assertStore(setOf("03-thread-1", "04-thread-2"))
        } finally {
            configure(original, originalNavigation)
            until("original isolated preference restored") { settings.getConfig().let {
                it.display.inboxSettings.isShowStarredCount == original && it.interaction.messageViewPostMarkAsUnreadNavigation == originalNavigation
            } }
        }
    }
}
