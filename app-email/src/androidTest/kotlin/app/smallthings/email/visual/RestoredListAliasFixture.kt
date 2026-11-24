package app.smallthings.email.visual

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.serialization.LocalMessageSearchSerializer
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListViewItem
import org.koin.core.context.GlobalContext

/** Actual saved-class reconstruction. No reflection, user accounts, search submission or screenshots. */
internal object RestoredListAliasFixture {
    private const val OLD_CLASS = "app.smallthings.email.legacy.ui.messagelist.MessageListFragment"

    fun verify(home: MessageHomeActivity, session: HomeOverviewVisualFixtures.Session, capture: WindowCapture) {
        val search = LocalMessageSearch().apply {
            addAccountId(session.accountId)
            addAllowedFolder(session.inboxFolderId)
        }
        val searchBytes = LocalMessageSearchSerializer.serialize(search)
        val settings = GlobalContext.get().get<GeneralSettingsManager>()
        val originalThreading = capture.onMain { settings.getConfig().display.inboxSettings.isThreadedViewEnabled }
        try {
            for (threaded in listOf(false, true)) {
                session.assertOwnedAccountsOnly()
                capture.onMain { setThreading(settings, threaded) }
                await(session, "Effective threading setting did not reach the requested fixture mode.") {
                    capture.onMain { settings.getConfig().display.inboxSettings.isThreadedViewEnabled == threaded }
                }
                val expectedCount = if (threaded) 6 else 7 // Seven demo messages include one two-message thread.
                val args = capture.onMain {
                    Bundle(checkNotNull(LegacyMessageListFragment.Factory.newInstance(
                        search = search, isThreadDisplay = false, threadedList = threaded,
                    ).arguments))
                }
                val first = capture.onMain { replace(home, args, null, "initial-$threaded") }
                await(session, "Alias did not render the expected grouping.") {
                    capture.onMain { messagesReady(first, expectedCount, threaded, session) }
                }
                val query = "synthetic retained query $threaded"
                await(session, "Actual search menu did not attach.") {
                    capture.onMain { searchView(home) != null }
                }
                val active = capture.onMain {
                    val adapter = checkNotNull(adapter(first))
                    val item = adapter.viewItems.filterIsInstance<MessageListViewItem.Message>()
                        .map { it.item }.single { it.messageUid == "07-localpart-exceeds-length-limit" }
                    checkNotNull(searchView(home)).apply {
                        isIconified = false
                        setQuery(query, false) // Retain a draft query; never submit or start a search.
                        clearFocus()
                    }
                    first.setActiveMessage(item.messageReference)
                    item.messageReference
                }
                val saved = capture.onMain {
                    checkNotNull(first.parentFragmentManager.saveFragmentInstanceState(first))
                }
                val restored = capture.onMain { replace(home, args, saved, "restored-$threaded") }
                await(session, "Restored alias did not recover its real list and query.") {
                    capture.onMain {
                        messagesReady(restored, expectedCount, threaded, session) &&
                            searchView(home)?.query?.toString() == query &&
                            searchEditorShows(home, query) &&
                            !restored.isSearchViewCollapsed() &&
                            adapter(restored)?.activeMessage == active
                    }
                }
                capture.onMain {
                    check(restored.javaClass.name == OLD_CLASS)
                    check(restored.javaClass.superclass == LegacyMessageListFragment::class.java)
                    check(LocalMessageSearchSerializer.serialize(restored.localSearch).contentEquals(searchBytes))
                    check(restored.requireArguments().getBoolean("showingThreadedList") == threaded)
                    check(!restored.requireArguments().getBoolean("isThreadedDisplay"))
                    check(restored.requireArguments().getBoolean("allowThreading"))
                    val resaved = Bundle()
                    restored.onSaveInstanceState(resaved)
                    check(resaved.getString("searchViewQuery") == query)
                    check(!resaved.getBoolean("searchViewIconified", true))
                    check(resaved.getString("activeMessage") == active.toIdentityString())
                }
                session.assertOwnedAccountsOnly()
            }
        } finally {
            capture.onMain {
                setThreading(settings, originalThreading)
                check(settings.getConfig().display.inboxSettings.isThreadedViewEnabled == originalThreading)
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("visualRestorationVerified", "old-class-search-threaded-flat-query-active-message")
            putString("visualRestorationLimits", "No selection, scroll, process-death or screenshot-parity claim.")
        })
    }

    private fun setThreading(settings: GeneralSettingsManager, enabled: Boolean) {
        settings.update { current ->
            val display = current.display
            current.copy(display = display.copy(inboxSettings = display.inboxSettings.copy(
                isThreadedViewEnabled = enabled,
            )))
        }
    }

    private fun replace(
        home: MessageHomeActivity,
        args: Bundle,
        saved: Fragment.SavedState?,
        tag: String,
    ): LegacyMessageListFragment {
        val manager = home.supportFragmentManager
        val previous = checkNotNull(manager.findFragmentById(R.id.message_list_container))
        check(previous is LegacyMessageListFragment)
        check(previous.isAdded && previous.isVisible)
        val alias = manager.fragmentFactory.instantiate(home.classLoader, OLD_CLASS)
        check(alias.javaClass.name == OLD_CLASS && alias is LegacyMessageListFragment)
        check(alias.javaClass.superclass == LegacyMessageListFragment::class.java)
        alias.arguments = Bundle(args)
        alias.setInitialSavedState(saved)
        previous.isActive = false
        manager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.message_list_container, alias)
            .addToBackStack("visual-alias-$tag")
            .commit()
        check(manager.executePendingTransactions())
        // The real Activity's registered back-stack listener refreshes its retained list bridge.
        check(manager.findFragmentById(R.id.message_list_container) === alias)
        return alias
    }

    private fun messagesReady(
        fragment: LegacyMessageListFragment,
        expectedCount: Int,
        threaded: Boolean,
        session: HomeOverviewVisualFixtures.Session,
    ): Boolean {
        if (!fragment.isAdded || !fragment.isVisible || !fragment.isActive) return false
        val adapter = adapter(fragment) ?: return false
        val messages = adapter.viewItems.filterIsInstance<MessageListViewItem.Message>().map { it.item }
        if (messages.size != expectedCount) return false
        check(messages.all { it.account.id == session.accountId && it.folderId == session.inboxFolderId })
        check(messages.all { it.messageUid in HomeOverviewVisualFixtures.expectedInboxMessageIds })
        return if (threaded) messages.count { it.threadCount == 2 } == 1 else
            messages.map { it.messageUid }.toSet() == HomeOverviewVisualFixtures.expectedInboxMessageIds
    }

    private fun adapter(fragment: LegacyMessageListFragment): MessageListAdapter? =
        fragment.view?.let { root ->
            views(root).filterIsInstance<RecyclerView>().firstOrNull {
                it.isAttachedToWindow && it.isShown && !it.isComputingLayout && it.childCount > 0 &&
                    it.adapter is MessageListAdapter
            }?.adapter as? MessageListAdapter
        }

    private fun searchToolbar(home: MessageHomeActivity): NativeMailToolbar? =
        views(home.window.decorView).filterIsInstance<NativeMailToolbar>()
            .singleOrNull { it.isAttachedToWindow && it.isShown }

    // The menu owns the NativeSearchView model; its separate native presentation is attached.
    private fun searchView(home: MessageHomeActivity): NativeSearchView? =
        searchToolbar(home)?.menu?.findItem(R.id.search)?.actionView as? NativeSearchView

    private fun searchEditorShows(home: MessageHomeActivity, query: String): Boolean =
        searchToolbar(home)?.let { toolbar ->
            views(toolbar).filterIsInstance<EditText>()
                .any { it.isAttachedToWindow && it.isShown && it.text.toString() == query }
        } == true

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }

    private fun await(session: HomeOverviewVisualFixtures.Session, message: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (true) {
            session.assertOwnedAccountsOnly()
            if (ready()) return
            check(SystemClock.uptimeMillis() < deadline) { message }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(50)
        }
    }
}
