package app.smallthings.email.visual

import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.mail.message.list.R as RowR
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListViewItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.component.KoinScopeComponent
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.dsl.module

private const val SCOPE_ID = "isolated-mailbox-row-binding"
private const val TRANSACTION = "isolated-mailbox-row-binding-screen"

/** Uses the actual fragment's rendering and lifecycle code, with two scoped dependencies. */
class RowBindingFixtureFragment : LegacyMessageListFragment(), KoinScopeComponent {
    override val scope: Scope get() = GlobalContext.get().getScope(SCOPE_ID)
}

internal object MailboxRowBindingFixture {
    fun verify(home: MessageHomeActivity, session: HomeOverviewVisualFixtures.Session, capture: WindowCapture) {
        session.assertOwnedAccountsOnly()
        val koin = GlobalContext.get()
        val reads = AtomicInteger()
        val delegate = koin.get<GeneralSettingsManager>()
        val counting = object : GeneralSettingsManager by delegate {
            override fun getConfig(): GeneralSettings {
                if (Looper.myLooper() == Looper.getMainLooper()) reads.incrementAndGet()
                return delegate.getConfig()
            }
        }
        val actions = MutableStateFlow(
            mapOf(session.accountId to SwipeActions(SwipeAction.ToggleRead, SwipeAction.ToggleStar)),
        )
        val fixtureModule = module {
            scope(named(SCOPE_ID)) {
                scoped<GeneralSettingsManager> { counting }
                scoped<DomainContract.UseCase.BuildSwipeActions> { DomainContract.UseCase.BuildSwipeActions { actions } }
            }
        }
        val manager = home.supportFragmentManager
        val screen = RowBindingFixtureFragment()
        koin.loadModules(listOf(fixtureModule))
        try {
            val scope = koin.createScope(SCOPE_ID, named(SCOPE_ID))
            try {
                capture.onMain {
                    val current = manager.findFragmentById(R.id.message_list_container) as LegacyMessageListFragment
                    screen.arguments = Bundle(current.requireArguments())
                    current.isActive = false
                    manager.beginTransaction().setReorderingAllowed(true)
                        .replace(R.id.message_list_container, screen)
                        .addToBackStack(TRANSACTION)
                        .commit()
                    check(manager.executePendingTransactions())
                }
                awaitOwnedRows(screen, session, capture)
                // Both positive controls must succeed before checking zero-work counters.
                check(reads.get() > 0)
                check(actions.subscriptionCount.value == 1)
                val firstReads = capture.onMain { bindRows(screen, reads) }
                capture.onMain {
                    manager.beginTransaction().setMaxLifecycle(screen, Lifecycle.State.CREATED).commitNow()
                    check(screen.isAdded && screen.view == null)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                val retiredSubscribers = actions.subscriptionCount.value
                capture.onMain {
                    manager.beginTransaction().setMaxLifecycle(screen, Lifecycle.State.RESUMED).commitNow()
                    check(manager.findFragmentById(R.id.message_list_container) === screen)
                }
                awaitOwnedRows(screen, session, capture)
                val secondReads = capture.onMain { bindRows(screen, reads) }
                val resumedSubscribers = actions.subscriptionCount.value
                check(firstReads == 0 && secondReads == 0 && retiredSubscribers == 0 && resumedSubscribers == 1) {
                    "Settings reads for each bind pass = $firstReads, $secondReads. " +
                        "Swipe subscribers with the view active, destroyed and recreated = 1, $retiredSubscribers, $resumedSubscribers."
                }
            } finally {
                try {
                    capture.onMain {
                        if (manager.backStackEntryCount > 0 &&
                            manager.getBackStackEntryAt(manager.backStackEntryCount - 1).name == TRANSACTION
                        ) check(manager.popBackStackImmediate())
                    }
                } finally {
                    scope.close()
                }
            }
        } finally {
            koin.unloadModules(listOf(fixtureModule))
        }
    }

    private fun awaitOwnedRows(
        screen: RowBindingFixtureFragment,
        session: HomeOverviewVisualFixtures.Session,
        capture: WindowCapture,
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (true) {
            session.assertOwnedAccountsOnly()
            if (capture.onMain {
                val list = screen.view?.findViewById<RecyclerView>(R.id.message_list)
                val adapter = list?.adapter as? MessageListAdapter
                val rows = adapter?.viewItems?.filterIsInstance<MessageListViewItem.Message>().orEmpty()
                check(rows.all {
                    it.item.account.id == session.accountId && it.item.folderId == session.inboxFolderId &&
                        it.item.messageUid in HomeOverviewVisualFixtures.expectedInboxMessageIds
                })
                list != null && list.isAttachedToWindow && !list.isComputingLayout && list.childCount > 0 && rows.size >= 2
            }) return
            check(SystemClock.uptimeMillis() < deadline) { "The synthetic mailbox did not render." }
            SystemClock.sleep(30)
        }
    }

    private fun bindRows(screen: RowBindingFixtureFragment, reads: AtomicInteger): Int {
        val list = screen.requireView().findViewById<RecyclerView>(R.id.message_list)
        val adapter = list.adapter as MessageListAdapter
        val rows = adapter.viewItems
        val positions = rows.indices.filter {
            rows[it] is MessageListViewItem.Message && list.findViewHolderForAdapterPosition(it) != null
        }
        check(positions.isNotEmpty())
        fun label(position: Int): TextView = checkNotNull(list.findViewHolderForAdapterPosition(position))
            .itemView.findViewById(RowR.id.message_list_first_line)
        val expected = positions.associateWith { label(it).text.toString() }
        // Use the attached RecyclerView's actual layout pipeline and verify each marked label was rebound.
        // A single main turn excludes unrelated queued settings emissions and lifecycle notifications.
        val before = reads.get()
        repeat(3) { pass ->
            positions.forEach { position ->
                label(position).text = "fixture pending rebind $pass"
                adapter.notifyItemChanged(position, "fixture-content-refresh")
            }
            list.requestLayout()
            list.measure(
                View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(list.height, View.MeasureSpec.EXACTLY),
            )
            list.layout(list.left, list.top, list.right, list.bottom)
            positions.forEach { position ->
                check(label(position).text.toString() == expected.getValue(position)) {
                    "The real RecyclerView did not rebind a marked synthetic message row."
                }
            }
        }
        return reads.get() - before
    }
}
