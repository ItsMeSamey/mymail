package app.smallthings.email.legacy.ui.messageview

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.MutableLiveData
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.android.R as ThemeR
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messagelist.MessageListViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(application = ReaderTestApp::class, sdk = [28, 35])
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderSnapBackPreparationTest : LegacyUiRobolectricTest() {
    class Host : FragmentActivity(), MessageViewContainerFragment.MessageViewContainerListener {
        val selections = mutableListOf<MessageReference>()

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(ThemeR.style.Theme2_Main_DayNight)
            super.onCreate(savedInstanceState)
        }

        override fun setActiveMessage(messageReference: MessageReference) {
            selections += messageReference
        }
    }

    private enum class Route { SNAP_BACK, FILTERED_ORIGIN, SWIPE_ONLY, SELECT_TARGET, SELECT_OTHER, REORDER, REPLACE_ROW, INVALIDATE }

    @Test fun snapBackKeepsIndependentNextRead() = exercise(Route.SNAP_BACK)
    @Test fun snapBackKeepsNextReadForRetainedMiddlePage() = exercise(Route.FILTERED_ORIGIN)
    @Test fun snapBackRetiresSwipeOnlyRead() = exercise(Route.SWIPE_ONLY)
    @Test fun settlingOnTargetKeepsItsRead() = exercise(Route.SELECT_TARGET)
    @Test fun selectingAnotherPageCancelsOldRead() = exercise(Route.SELECT_OTHER)
    @Test fun pendingReorderCancelsOldNeighborRead() = exercise(Route.REORDER)
    @Test fun changedDatabaseRowCancelsPendingRead() = exercise(Route.REPLACE_ROW)
    @Test fun changedCacheGenerationCancelsPendingRead() = exercise(Route.INVALIDATE)

    private fun exercise(route: Route) = runTest {
        val account = AccountIdFactory.create()
        val rows = (1L..4L).map { id ->
            val ref = MessageReference(account, 12, id.toString())
            mock<MessageListItem>().also {
                whenever(it.messageReference).thenReturn(ref)
                whenever(it.uniqueId).thenReturn(id)
                whenever(it.databaseId).thenReturn(id)
            }
        }
        val origin = rows[1].messageReference
        val target = rows[2].messageReference
        val initial = MessageListInfo(rows, false, false, false, false)
        val live = MutableLiveData(initial)
        val viewModel = mock<MessageListViewModel>()
        whenever(viewModel.getMessageListLiveData()).thenReturn(live)
        val controller = Robolectric.buildActivity(Host::class.java).create()
        var pagerToClose: MessageReaderPager? = null
        try {
            val host = controller.get()
            val reader = MessageViewContainerFragment.newInstance(origin, false)
            host.supportFragmentManager.beginTransaction().add(reader, "reader").commitNow()
            reader.onCreateView(host.layoutInflater, null, null)
            reader.setViewModel(viewModel)

            // Drive both idle callbacks with an explicit pager position and scroll state.
            val viewPager = mock<ViewPager2>()
            var position = 1
            var state = ViewPager2.SCROLL_STATE_IDLE
            whenever(viewPager.currentItem).thenAnswer { position }
            whenever(viewPager.scrollState).thenAnswer { state }
            ReflectionHelpers.setField(reader, "mountedPagerView", viewPager)
            ReflectionHelpers.setField(reader, "viewStateRestored", true)
            val callbacks = ReflectionHelpers.getField<ViewPager2.OnPageChangeCallback>(reader, "pageChangeCallback")
            val install = MessageViewContainerFragment::class.java.declaredMethods.single { it.name == "installPages" }
            install.isAccessible = true
            val pager = MessageReaderPager(
                this, MessageReaderFragmentIds(), origin, null, StandardTestDispatcher(testScheduler),
            ) { mailbox, selected, diff ->
                position = selected
                install.invoke(reader, mailbox, selected, diff)
            }
            pagerToClose = pager
            ReflectionHelpers.setField(reader, "pager", pager)
            val reads = mutableMapOf<MessageReference, CompletableDeferred<Unit>>()
            val preparation = ReaderPagePreparation { source ->
                check(source.reference !in reads)
                CompletableDeferred<Unit>().also { reads[source.reference] = it }
            }
            ReflectionHelpers.setField(reader, "documentPreparation", preparation)
            reader.isActive = true
            pager.submit(initial.readerMailbox)
            fun publish(info: MessageListInfo) {
                live.value = info
                reader.onReaderListChanged(info)
            }
            if (route == Route.FILTERED_ORIGIN) {
                publish(initial.copy(messageListItems = rows - rows[1]))
                runCurrent()
                assertEquals(1, position)
            }
            if (route != Route.SWIPE_ONLY) {
                reader.prepareNextInFolder(origin)
                reader.prepareNextInFolder(origin)
                assertEquals(listOf(target, rows[0].messageReference), reads.keys.toList())
            }
            state = ViewPager2.SCROLL_STATE_DRAGGING
            callbacks.onPageScrollStateChanged(state)
            callbacks.onPageScrolled(position, 0.2f, 20)
            if (route != Route.SWIPE_ONLY) assertTrue(reads.getValue(rows[0].messageReference).isCancelled)
            val read = reads.getValue(target)
            assertTrue(read.isActive)
            when (route) {
                Route.REORDER -> publish(initial.copy(messageListItems = listOf(rows[0], rows[1], rows[3], rows[2])))
                Route.REPLACE_ROW -> {
                    val replacement = mock<MessageListItem>()
                    whenever(replacement.messageReference).thenReturn(target)
                    val originalId = rows[2].uniqueId
                    whenever(replacement.uniqueId).thenReturn(originalId)
                    whenever(replacement.databaseId).thenReturn(99L)
                    publish(initial.copy(messageListItems = listOf(rows[0], rows[1], replacement, rows[3])))
                }
                Route.INVALIDATE -> ReaderHtmlCache.shared.clear()
                Route.SELECT_TARGET -> position = 2
                Route.SELECT_OTHER -> position = 3
                else -> Unit
            }
            state = ViewPager2.SCROLL_STATE_SETTLING
            callbacks.onPageScrollStateChanged(state)
            if (route != Route.SELECT_OTHER) callbacks.onPageSelected(position)
            state = ViewPager2.SCROLL_STATE_IDLE
            callbacks.onPageScrollStateChanged(state)
            callbacks.onPageSelected(position)
            val completes = route in setOf(Route.SNAP_BACK, Route.FILTERED_ORIGIN, Route.SELECT_TARGET)
            assertEquals("original gated read", completes, read.complete(Unit))
            assertEquals("one start per source", if (route == Route.SWIPE_ONLY) 1 else 2, reads.size)
            val selected = when (route) {
                Route.SELECT_TARGET -> listOf(origin, target)
                Route.SELECT_OTHER -> listOf(origin, rows[3].messageReference)
                else -> listOf(origin)
            }
            assertEquals(selected, host.selections)
            runCurrent()
        } finally {
            pagerToClose?.close()
            controller.destroy()
        }
    }
}
