package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ListView
import androidx.activity.BackEventCompat
import androidx.lifecycle.ViewModelProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.email.mailSelection
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import smallthingz.ui.R as MailUi
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.email.ManagedMailStorage
import smallthingz.ui.email.NativeSearchView
import smallthingz.ui.text.view.ParagraphView

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h640dp-mdpi")
class MailScrollAnchorTest {
    @Test fun clippedFirstRowSurvivesAdmittedRefreshInsertion() = mounted { owner ->
        val old=page("synthetic","INBOX",(0..30).map { "key:$it" })
        owner.model.page.value=old; layout(owner)
        val list=mailList(owner); val adapter=list.adapter
        assertEquals("key:0",firstKey(list))
        list.scrollListBy(12); settle()
        val before=list.getChildAt(0).top
        assertEquals(0,list.firstVisiblePosition)
        assertTrue("actual first row partially clipped: $before",before<list.paddingTop)
        val next=page("synthetic","INBOX",listOf("new")+(0..30).map { "key:$it" })
        refresh(owner,old,next); layout(owner)
        println("CLIPPED_REFRESH first=${list.firstVisiblePosition} key=${firstKey(list)} top=${list.getChildAt(0).top} before=$before")
        assertSame(adapter,list.adapter)
        assertEquals("retain visible message at clipped first row","key:0",firstKey(list))
        assertEquals(1,list.firstVisiblePosition)
        assertEquals(before,list.getChildAt(0).top)
    }
    @Test fun unscrolledTopShowsNewMessage() = mounted { owner ->
        val old=page("synthetic","INBOX",(0..30).map { "key:$it" })
        owner.model.page.value=old;layout(owner)
        val list=mailList(owner)
        assertEquals(0,list.firstVisiblePosition);assertEquals(list.paddingTop,list.getChildAt(0).top)
        val next=page("synthetic","INBOX",listOf("new")+(0..30).map { "key:$it" })
        refresh(owner,old,next);layout(owner)
        assertEquals("new",firstKey(list));assertEquals(0,list.firstVisiblePosition);assertEquals(list.paddingTop,list.getChildAt(0).top)
    }
    @Test fun unifiedRefreshKeepsOriginalAccountWhenIndicesReorder() = mounted { owner ->
        val old=unified(listOf("one","two"),listOf("same" to 0,"same" to 1)+(0..30).map { "other:$it" to 0 })
        owner.model.page.value=old;layout(owner)
        val list=mailList(owner);val adapter=list.adapter
        list.scrollListBy(12);settle();val before=list.getChildAt(0).top
        assertEquals(0,list.firstVisiblePosition);assertTrue(before<list.paddingTop)
        assertEquals(0,(adapter.getItem(0) as JSONObject).getInt("accountIndex"))
        val next=unified(listOf("two","one"),listOf("same" to 0,"new" to 1,"same" to 1)+(0..30).map { "other:$it" to 1 })
        owner.model.page.value=next;layout(owner)
        val current=adapter.getItem(list.firstVisiblePosition) as JSONObject
        println("UNIFIED_REFRESH first=${list.firstVisiblePosition} account=${current.optInt("accountIndex")} key=${current.optString("key")} top=${list.getChildAt(0).top}")
        assertSame(adapter,list.adapter)
        assertEquals("same",current.getString("key")); assertEquals("stable original account",1,current.getInt("accountIndex"))
        assertEquals(2,list.firstVisiblePosition);assertEquals(before,list.getChildAt(0).top)
    }
    @Test fun mailtoWaitsForExistingEditorSettingsAndWorkerWithoutResubmitting() = mounted(focused = true) { owner ->
        val model = owner.model
        val parsed = java.util.concurrent.CopyOnWriteArrayList<String>()
        val parser: (String) -> JSONObject = { link ->
            parsed.add(link)
            JSONObject().put("editor", JSONObject().put("subject", "Incoming").put("to", "a+b@fixture.invalid"))
        }
        ReflectionHelpers.setField(model, "parseLink", parser)
        val deliver = MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }
        val link = "mailto:a+b@fixture.invalid?subject=Incoming"
        fun receive(action: String, uri: String, flags: Int = 0) {
            deliver.invoke(owner, Intent(action, Uri.parse(uri)).setFlags(flags))
        }
        val old = JSONObject().put("subject", "Keep this")
        owner.editor = Composer(owner, old)
        receive(Intent.ACTION_MAIN, link)
        receive(Intent.ACTION_VIEW, "https://fixture.invalid")
        receive(Intent.ACTION_VIEW, "mailto://fixture.invalid")
        receive(Intent.ACTION_SENDTO, link, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        receive(Intent.ACTION_SENDTO, link)
        layout(owner)
        assertSame(old, model.draft)
        assertTrue(parsed.isEmpty())
        model.busy.value = true
        owner.editor!!.close()
        owner.settings()
        model.javaClass.getDeclaredMethod("finishOperation", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(model, true)
        layout(owner)
        assertEquals("settings", model.route)
        assertTrue(parsed.isEmpty())
        owner.mailbox()
        val deadline = System.nanoTime() + 2_000_000_000
        while (owner.editor == null && System.nanoTime() < deadline) { Thread.sleep(5); settle() }
        assertEquals(listOf(link), parsed)
        assertEquals("Incoming", model.draft?.optString("subject"))
        assertEquals("a+b@fixture.invalid", model.draft?.optString("to"))
        assertNull(model.readyLink.value)
        owner.editor!!.close()
        layout(owner)
        assertNull(owner.editor)
        assertEquals(1, parsed.size)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pendingMessageShowsEnvelopeAndOnlyNewestBody() = mounted(focused = true) { owner ->
        val model = owner.model
        val held = java.util.concurrent.CountDownLatch(1)
        val started = List(2) { java.util.concurrent.CountDownLatch(1) }
        val returned = java.util.concurrent.CountDownLatch(2)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        fun fixture() = visualInbox().put("cached", true).put("live", false)
        val cache: (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "read") {
                val n = requests.getAndIncrement()
                if (n < 2) {
                    started[n].countDown()
                    check(held.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    returned.countDown()
                }
                fixture().put("selected", request.getInt("id")).put("body", "Body $n")
            } else fixture()
        }
        // Force out-of-order completions in the fake cache only. Production JNI stays serialized.
        ReflectionHelpers.setField(model, "previewDispatcher", kotlinx.coroutines.Dispatchers.IO)
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(fixture().getJSONObject("draftOwner")))
        model.busy.value = true
        val mailbox = fixture()
        model.page.value = mailbox
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        layout(owner)
        val list = mailList(owner)
        val first = mailbox.getJSONArray("rows").getJSONObject(0)
        val second = mailbox.getJSONArray("rows").getJSONObject(1)
        fun loading() = views(owner.window.decorView).any { it.isShown && it.contentDescription == "Loading message" }
        val bitmap = android.graphics.Bitmap.createBitmap(360, 640, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        fun draw(start: Long, phase: String) {
            layout(owner)
            owner.window.decorView.draw(canvas)
            println("synthetic $phase draw us=" + (System.nanoTime() - start) / 1000)
        }
        try {
            val start = System.nanoTime()
            assertTrue(list.getChildAt(0).performClick())
            val intent = requireNotNull(model.openingRow.value)
            draw(start, "envelope")
            assertEquals(first.getString("subject"), intent.subject)
            assertEquals(first.getString("sender"), intent.sender)
            assertEquals(first.getString("preview"), intent.preview)
            model.openRow(mailbox, first)
            assertSame(intent, model.openingRow.value)
            assertTrue(loading())
            assertTrue(list.isEnabled)
            assertTrue(started[0].await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, requests.get())
            captureMailScreen(owner, "pending-message")
            assertTrue(list.getChildAt(1).performClick())
            layout(owner)
            assertEquals(second.getString("key"), model.openingRow.value?.key)
            assertTrue(started[1].await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(loading())
            val last = System.nanoTime()
            assertTrue(list.getChildAt(0).performClick())
            assertTrue(requireNotNull(model.openingRow.value).generation > intent.generation)
            assertFalse(model.cancelOpening(intent.generation))
            val deadline = last + 3_000_000_000L
            while (!model.reading && System.nanoTime() < deadline) { Thread.sleep(5); settle() }
            draw(last, "latest body")
            assertEquals("Body 2", model.page.value.optString("body"))
            assertFalse(loading())
            captureMailScreen(owner, "latest-body")
            owner.onBackPressedDispatcher.onBackPressed()
            layout(owner)
            assertFalse(model.reading)
        } finally { held.countDown(); bitmap.recycle() }
        assertTrue(returned.await(2, java.util.concurrent.TimeUnit.SECONDS))
        layout(owner)
        assertFalse(model.reading)
        assertNull(model.openingRow.value)
        assertEquals("Body 2", model.page.value.optString("body"))
    }

    @Test fun pendingMessageBackCancelsCacheMissAndPermitsRetry() = mounted(focused = true) { owner ->
        val model = owner.model
        val mailbox = visualInbox().put("cached", true).put("live", false)
        val misses = java.util.concurrent.atomic.AtomicInteger()
        val cache: (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "read") {
                misses.incrementAndGet()
                JSONObject().put("error", "Not cached. Refresh to reconnect.")
            } else mailbox
        }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(mailbox.getJSONObject("draftOwner")))
        model.busy.value = true
        model.page.value = mailbox
        layout(owner)
        var previous = 0L
        repeat(2) { attempt ->
            assertTrue(mailList(owner).getChildAt(0).performClick())
            val limit = System.nanoTime() + 2_000_000_000L
            while (misses.get() <= attempt && System.nanoTime() < limit) { Thread.sleep(5); settle() }
            layout(owner)
            assertEquals(attempt + 1, misses.get())
            val current = requireNotNull(model.openingRow.value).generation
            assertTrue(current > previous)
            previous = current
            owner.onBackPressedDispatcher.onBackPressed()
            layout(owner)
            assertNull(model.openingRow.value)
            assertFalse(model.navigationWaiting)
            assertFalse(model.reading)
            assertTrue(mailList(owner).isEnabled)
        }
    }

    @Test fun supersededSnapshotSkipsBodyAndKeepsChecksWhileOffline() = mounted(focused = true) { owner ->
        val model = owner.model
        fun fixture() = visualInbox().put("cached", true).put("live", false)
        val mailbox = fixture()
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val reads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cache: (JSONObject) -> JSONObject = { request ->
            when (request.getString("action")) {
                "cache" -> {
                    entered.countDown()
                    check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    fixture()
                }
                "read" -> {
                    reads.add(request.getString("key"))
                    fixture().put("selected", request.getInt("id")).put("body", "Offline copy")
                }
                else -> error("Unexpected request")
            }
        }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(mailbox.getJSONObject("draftOwner")))
        model.busy.value = true
        model.page.value = mailbox
        layout(owner)
        val list = mailList(owner)
        try {
            assertTrue(list.getChildAt(0).performClick())
            assertTrue(entered.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(list.getChildAt(2).performLongClick())
            layout(owner)
            assertTrue(list.getChildAt(1).performClick())
            layout(owner)
            assertEquals("3", model.openingRow.value?.key)
            assertEquals(setOf(2), ReflectionHelpers.getField<Set<Int>>(list.adapter, "selection"))
            assertTrue(reads.isEmpty())
        } finally { resume.countDown() }
        val limit = System.nanoTime() + 2_000_000_000L
        while (!model.reading && System.nanoTime() < limit) { Thread.sleep(5); settle() }
        layout(owner)
        assertEquals(listOf("3"), reads.toList())
        assertTrue(model.reading)
        assertEquals("Offline copy", model.page.value.getString("body"))
        assertEquals(setOf(2), ReflectionHelpers.getField<Set<Int>>(list.adapter, "selection"))
    }

    @Test fun trashOnlyCancelsThePendingMessageItRemoves() = mounted(focused = true) { owner ->
        val model = owner.model
        val mailbox = visualInbox().put("cached", true).put("live", false)
        val rows = mailbox.getJSONArray("rows")
        val cache: (JSONObject) -> JSONObject = { JSONObject().put("error", "Not cached. Refresh to reconnect.") }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(mailbox.getJSONObject("draftOwner")))
        model.busy.value = true
        model.page.value = mailbox
        layout(owner)
        model.openRow(mailbox, rows.getJSONObject(0))
        val first = requireNotNull(model.openingRow.value)
        fun trash(id: Int) = requireNotNull(model.transfer(mailbox, listOf(rows.getJSONObject(id)), "trash", null))
        val undoOther = trash(1)
        assertSame(first, model.openingRow.value)
        val undoFirst = trash(0)
        assertNull(model.openingRow.value)
        assertFalse(model.navigationWaiting)
        assertEquals(setOf(-1 to "7", -1 to "3"), model.hidden.value)
        undoFirst()
        undoOther()
        layout(owner)
        assertTrue(model.hidden.value.isEmpty())
        assertFalse(model.reading)
        assertNull(model.openingRow.value)
    }

    @Test fun trashInAnotherUnifiedAccountWithSameKeyPreservesPendingRead() = mounted(focused = true) { owner ->
        val model = owner.model
        val mailbox = unified(listOf("one", "two"), listOf("same" to 0, "same" to 1))
        val rows = mailbox.getJSONArray("rows")
        val cache: (JSONObject) -> JSONObject = { JSONObject().put("error", "Not cached. Refresh to reconnect.") }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, mailbox.getJSONArray("accountCounts").objects().map { it.getJSONObject("owner") })
        model.busy.value = true
        model.page.value = mailbox
        layout(owner)
        model.openRow(mailbox, rows.getJSONObject(0))
        val pending = requireNotNull(model.openingRow.value)
        val undo = requireNotNull(model.transfer(mailbox, listOf(rows.getJSONObject(1)), "trash", null))
        assertSame(pending, model.openingRow.value)
        assertEquals(setOf(1 to "same"), model.hidden.value)
        undo()
        assertTrue(model.cancelOpening(pending.generation))
    }

    @Test fun rapidArrowsAdvanceWhileFirstReadIsBlocked() = mounted(focused = true) { owner ->
        val keys = listOf("first", "second", "third", "fourth")
        fun page() = page("one", "INBOX", keys).put("cached", true).put("live", false)
        val model = owner.model
        val held = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        val cache: (JSONObject) -> JSONObject = { request ->
            if (request.getString("action") == "read") {
                started.countDown()
                held.await(3, java.util.concurrent.TimeUnit.SECONDS)
                page().put("selected", request.getInt("id")).put("body", request.getString("key"))
            } else page()
        }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(page().getJSONObject("draftOwner")))
        model.busy.value = true
        model.page.value = page()
        layout(owner)
        fun down() {
            assertTrue(owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
        }
        try {
            down()
            settle()
            assertTrue(started.await(1, java.util.concurrent.TimeUnit.SECONDS))
            repeat(3) { down() }
            // Refresh replaces every row before the next animation frame.
            refresh(owner, model.page.value, page())
            settle()
            assertFalse(model.reading)
        } finally { held.countDown() }
        val deadline = System.nanoTime() + 2_000_000_000
        while (!model.reading && System.nanoTime() < deadline) { Thread.sleep(5); settle() }
        assertEquals("fourth", model.page.value.optString("body"))
        assertEquals(3, model.page.value.optInt("selected"))
    }

    @Test fun keyboardAndTouchKeepChecksIndependentOfReadsAndHideTrashWhileRefreshing() = mounted(focused = true) { owner ->
        val keys = listOf("first", "second", "third")
        fun mailbox() = page("one", "INBOX", keys).put("trash", true).put("cached", true).put("live", false)
        val model = owner.model
        val cache: (JSONObject) -> JSONObject = { request ->
            when (request.getString("action")) {
                "cache" -> mailbox()
                "read" -> mailbox().put("selected", request.getInt("id")).put("body", "Header\n\n${request.getString("key")}")
                else -> error("Unexpected request")
            }
        }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, listOf(mailbox().getJSONObject("draftOwner")))
        model.busy.value = true
        model.operationKind.value = MailModel.OperationKind.REFRESH
        model.page.value = mailbox()
        layout(owner)
        val list = mailList(owner)
        fun checks(): Set<Int> = ReflectionHelpers.getField(list.adapter, "selection")
        fun key(code: Int) {
            assertTrue(owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            layout(owner)
        }
        fun awaitRead(expected: String) {
            val deadline = System.nanoTime() + 2_000_000_000
            while ((!model.reading || model.page.value.optString("body").substringAfter("\n\n") != expected) && System.nanoTime() < deadline) {
                Thread.sleep(5)
                settle()
            }
            layout(owner)
            assertTrue(model.reading)
            assertEquals(expected, model.page.value.getString("body").substringAfter("\n\n"))
            assertTrue(model.busy.value)
        }
        assertFalse(model.reading)
        assertTrue(checks().isEmpty())
        assertTrue(list.getChildAt(0).performLongClick())
        layout(owner)
        assertTrue(list.getChildAt(1).performClick())
        awaitRead("second")
        assertEquals(setOf(0), checks())
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitRead("third")
        assertEquals(setOf(0), checks())
        key(KeyEvent.KEYCODE_SPACE)
        assertEquals(setOf(0, 2), checks())
        key(KeyEvent.KEYCODE_DPAD_UP)
        awaitRead("second")
        key(KeyEvent.KEYCODE_FORWARD_DEL)
        awaitRead("second")
        assertEquals(setOf(-1 to "first", -1 to "third"), model.hidden.value)
        assertTrue(checks().isEmpty())
        owner.onBackPressedDispatcher.onBackPressed()
        layout(owner)
        assertEquals(1, mailList(owner).count)
        assertEquals("second", firstKey(list))
        model.send("read", 0)
        settle()
        assertFalse(model.reading)
        assertTrue(list.getChildAt(0).performClick())
        awaitRead("second")
        assertEquals(1, list.count)
    }

    @Test fun unifiedArrowKeysAndDeleteRespectOwnersWithMatchingUids() = mounted(focused = true) { owner ->
        val users = listOf("one", "two")
        val model = owner.model
        fun mailbox() = unified(users, listOf("same" to 0, "same" to 1))
        var source = ""
        val cache: (JSONObject) -> JSONObject = { request ->
            when (request.getString("action")) {
                "cache", "read" -> {
                    request.optJSONObject("id")?.let { source = it.getString("user") }
                    page(source, "INBOX", listOf("same")).put("cached", true).put("live", false)
                        .put("trash", true).apply {
                            if (request.getString("action") == "read") put("selected", 0).put("body", "Header\n\n$source")
                        }
                }
                "unified" -> mailbox()
                else -> error("Unexpected request")
            }
        }
        ReflectionHelpers.setField(model, "cachePage", cache)
        model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(model, mailbox().getJSONArray("accountCounts").objects().map { it.getJSONObject("owner") })
        model.busy.value = true
        model.page.value = mailbox()
        layout(owner)
        fun press(key: Int, ready: () -> Boolean) {
            assertTrue(owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            val deadline = System.nanoTime() + 2_000_000_000
            while (!ready() && System.nanoTime() < deadline) { Thread.sleep(5); settle() }
            layout(owner)
            assertTrue(ready())
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN) { model.reading && model.activeUser == "one" }
        press(KeyEvent.KEYCODE_SPACE) { model.reading }
        press(KeyEvent.KEYCODE_DPAD_DOWN) { model.reading && model.activeUser == "two" }
        assertEquals("Header\n\ntwo", model.page.value.getString("body"))
        press(KeyEvent.KEYCODE_FORWARD_DEL) { model.reading && model.activeUser == "two" && model.hiddenFor(model.listPage()).isNotEmpty() }
        owner.onBackPressedDispatcher.onBackPressed()
        val deadline = System.nanoTime() + 2_000_000_000
        while (!model.page.value.optBoolean("unified") && System.nanoTime() < deadline) { Thread.sleep(5); settle() }
        layout(owner)
        val list = mailList(owner)
        assertEquals(setOf(0 to "same"), model.hidden.value)
        assertEquals(1, list.count)
        assertEquals(1, (list.adapter.getItem(0) as JSONObject).getInt("accountIndex"))
    }

    @Test fun accountFolderChecklistKeepsInboxVisible() = mounted(focused = true) { owner ->
        val mailbox = page("one", "INBOX", listOf("message"))
        mailbox.getJSONArray("folders").put(JSONObject().put("id", 1).put("key", "Work/A").put("name", "A"))
        owner.model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(owner.model, listOf(mailbox.getJSONObject("draftOwner")))
        owner.model.page.value = mailbox
        owner.model.settingsIndex = 0
        owner.serverSettings()
        layout(owner)
        val choice = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .single { it.isShown && it.titleView.text.toString() == "Folders" }
        assertTrue(choice.performClick())
        layout(owner)
        val rows = views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeToggleRow>()
            .filter { it.isShown }.toList()
        assertEquals(2, rows.size)
        assertFalse(rows.first().isEnabled)
        val prefs = MailAccountPreferences(owner, "fixture.invalid", "one")
        assertTrue("initially visible", prefs.hiddenFolders.isEmpty())
        assertTrue("initially checked", ReflectionHelpers.getField<Boolean>(rows.last(), "rowChecked"))
        assertTrue(rows.last().performClick())
        settle()
        assertFalse("unchecked after tap", ReflectionHelpers.getField<Boolean>(rows.last(), "rowChecked"))
        assertEquals("activity preferences", setOf(UnifiedFolders.digest("Work/A")), prefs.hiddenFolders)
        assertEquals(setOf(UnifiedFolders.digest("Work/A")), owner.model.hiddenFolders("fixture.invalid", "one"))
        assertTrue(rows.last().performClick())
        settle()
        assertTrue(owner.model.hiddenFolders("fixture.invalid", "one").isEmpty())
    }

    @Test fun unifiedHeadingOpensFolderChoices() = mounted(focused = true) { owner ->
        val view = unified(listOf("one"), listOf("message" to 0))
            .put("unifiedFolder", "sent").put("folder", 1)
            .put("folders", JSONArray().put(JSONObject().put("key", "inbox").put("name", "Inbox"))
                .put(JSONObject().put("key", "sent").put("name", "Sent")))
        owner.model.page.value = view
        layout(owner)
        val anchor = ReflectionHelpers.getField<View>(owner.toolbar, "headingHost")
        assertTrue(anchor.contentDescription.toString().contains("Unified Sent"))
        assertTrue(anchor.performClick())
        layout(owner)
        val options = views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeDropdown<*>>()
            .map { ReflectionHelpers.getField<CharSequence?>(it, "optionAccessibilityLabel")?.toString() }.toSet()
        assertTrue(options.containsAll(listOf("Inbox", "Sent")))
    }

    @Test fun unifiedSelectionTracksBothOwnersThroughReordering() = mounted { owner ->
        val original = unified(listOf("one", "two"), listOf("same" to 0, "same" to 1, "other" to 1))
        owner.model.page.value = original
        layout(owner)
        val list = mailList(owner)
        val selection = list.adapter.javaClass.getDeclaredField("selection").apply { isAccessible = true }
            .get(list.adapter) as Set<*>
        fun select(title: String) {
            val menu = owner.toolbar.menu
            val item = (0 until menu.size()).map(menu::getItem).single { it.title.toString() == title }
            assertTrue(menu.performIdentifierAction(item.itemId, 0))
            layout(owner)
        }
        assertTrue(list.getChildAt(0).performLongClick())
        layout(owner)
        select("Select account messages")
        assertEquals(setOf(0), selection)
        assertTrue(list.getChildAt(1).performLongClick())
        layout(owner)
        assertEquals(setOf(0, 1), selection)
        owner.model.page.value = unified(listOf("two", "one"), listOf("other" to 0, "same" to 0, "same" to 1))
        layout(owner)
        assertEquals(setOf(1, 2), selection)
        select("Select all")
        assertEquals(setOf(0, 1, 2), selection)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun addAccountStartsWithEmailAndOnlyShowsFieldsForTheCurrentProvider() = mounted(focused = true) { owner ->
        fun draw() = repeat(2) { layout(owner) }
        fun fields() = views(owner.motion.surface().front).filterIsInstance<android.widget.EditText>()
            .filter { it.isShown }.toList()
        fun provider() = views(owner.motion.surface().front).filterIsInstance<NativeSettingsRow>()
            .single { it.titleView.text.toString() == "Provider" }.valueView.text.toString()
        fun next() {
            val action = owner.toolbar.menu.getItem(0)
            assertEquals("Continue", action.title.toString())
            assertTrue(owner.toolbar.menu.performIdentifierAction(action.itemId, 0))
            draw()
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        owner.accounts()
        draw()
        assertEquals("add-account", owner.model.route)
        val email = fields().single()
        assertEquals("Automatic", provider())
        email.setText("demo@GMAIL.COM")
        draw()
        assertEquals("Google", provider())
        assertEquals(1, fields().size)
        captureMailScreen(owner, "add-account")
        email.setText("demo@outlook.co.uk")
        draw()
        assertEquals("Microsoft", provider())
        email.setText("demo@fastmail.com")
        draw()
        assertEquals("IMAP over TLS", provider())
        val manual = fields()
        assertEquals(3, manual.size)
        assertEquals("imap.fastmail.com", manual[1].text.toString())
        captureMailScreen(owner, "add-imap")
        manual.last().setText("fixture")
        manual[1].setText("imap.example.org")
        assertEquals("", manual.last().text.toString())
        manual.last().setText("fixture")
        email.setText("other@fastmail.com")
        assertEquals("", manual.last().text.toString())
        email.setText("demo@live.com")
        draw()
        assertEquals(1, fields().size)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        owner.settings()
        draw()
        assertTrue(views(owner.motion.surface().front).filterIsInstance<NativeSettingsRow>()
            .single { it.titleView.text.toString() == "Add account" }.performClick())
        draw()
        assertEquals("settings-add-account", owner.model.route)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertEquals("settings", owner.model.route)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()

        var result = kotlinx.coroutines.CompletableDeferred<MailSetup?>()
        val queries = mutableListOf<String>()
        owner.addAccount { name -> queries += name; result.await() }
        draw()
        val custom = fields().single()
        custom.setText("demo")
        next()
        assertTrue(queries.isEmpty())
        custom.setText("demo@workspace.test")
        next()
        next()
        assertEquals(listOf("workspace.test"), queries)
        assertEquals("Checking…", provider())
        custom.setText("demo@outlook.com")
        result.complete(discoverMail("gmail.com"))
        draw()
        assertEquals("Microsoft", provider())
        custom.setText("demo@workspace.test")
        next()
        assertEquals("Google", provider())
        assertEquals("add-account", owner.model.route)
        result = kotlinx.coroutines.CompletableDeferred()
        custom.setText("demo@example.test")
        next()
        result.complete(null)
        draw()
        assertEquals("IMAP over TLS", provider())
        assertEquals("imap.example.test", fields()[1].text.toString())
        fields()[1].setText("mail.example.test")
        fields()[2].setText("fixture")
        custom.setText("other@example.test")
        draw()
        assertEquals("mail.example.test", fields()[1].text.toString())
        assertEquals("", fields()[2].text.toString())
        result = kotlinx.coroutines.CompletableDeferred()
        custom.setText("demo@work.test")
        next()
        owner.onBackPressedDispatcher.onBackPressed()
        result.complete(discoverMail("gmail.com"))
        draw()
        assertNotEquals("add-account", owner.model.route)
        assertTrue(owner.model.accounts.value.isEmpty())

        // Recreate from the retained, non-password fields only.
        owner.model.accountEntry = AccountEntry("other@example.test", SetupProvider.AUTO,
            MailSetup("imap", "imap.example.test"), "mail.example.test")
        owner.addAccount()
        draw()
        assertEquals(listOf("other@example.test", "mail.example.test", ""), fields().map { it.text.toString() })
        assertNull(owner.model.accountEntry)
    }

    private fun visualInbox(): JSONObject {
        val fixture = page("one", "Inbox", listOf("7", "3", "1", "4", "9", "8", "6"))
        fixture.put("trash", true).getJSONArray("folders")
            .put(JSONObject().put("id", 1).put("name", "Archive").put("key", "Archive"))
            .put(JSONObject().put("id", 2).put("name", "Trash").put("key", "Trash"))
        val senders = listOf("Morgan Pierce", "Denise Wu", "Lakeview Library", "Ash Hill", "Oak Studio", "Westside Cinema", "Ben Curtis")
        val titles = listOf("Revised floor plans", "Lunch on Friday?", "Saturday at the library", "Your receipt", "Workshop photos", "Tickets for Thursday", "Project handoff")
        val snippets = listOf("I’ve attached the updated drawings for the north entrance. There’s now room for two extra bikes.",
            "How is 12:30? I can meet you in the courtyard or inside by the stairs.",
            "The reading room is open this Saturday from 9 am. The book club starts at noon.",
            "Thank you for your order.", "Some favourites from our class last week. Can you send me yours?",
            "Show this email at the door to pick up your tickets before 7:00.",
            "We reviewed the timeline yesterday. I’ve updated the final milestone in the document.")
        fixture.getJSONArray("rows").objects().forEachIndexed { i, row ->
            row.put("sender", senders[i]).put("subject", titles[i]).put("preview", snippets[i])
                .put("date", System.currentTimeMillis() - i * 3600000L).put("read", i != 0 && i != 5).put("star", i == 3)
        }
        return fixture
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h480dp-mdpi")
    fun compactStorageKeepsCategoriesReachable() = mounted(focused = true) { owner ->
        val entries = ManagedMailStorage.Category.entries.filter { it != ManagedMailStorage.Category.OTHER }
            .mapIndexed { i, kind -> ManagedMailStorage.Item(kind.name, kind, "Fixture", (i + 1L) * 102400, 1000L, false) }
        val snapshot = ManagedMailStorage.Snapshot::class.java.declaredConstructors.single { it.parameterCount == 4 }
            .newInstance(entries, false, Any(), emptyMap<String, Any>()) as ManagedMailStorage.Snapshot
        owner.storageSettings { snapshot }
        repeat(3) { layout(owner, 320, 480) }
        val visible = views(owner.window.decorView).filter { it.isShown }.toList()
        val chart = visible.filterIsInstance<smallthingz.ui.email.EmailStorageChart>().single()
        assertTrue(chart.height <= 160)
        val rows = visible.filterIsInstance<NativeSettingsRow>().filter { row -> entries.any { it.category.label == row.titleView.text.toString() } }
        assertEquals(entries.size, rows.size)
        assertTrue(rows.all { it.height >= 48 })
        captureMailScreen(owner, "storage-compact")
        assertTrue(rows.last().performClick())
        repeat(2) { layout(owner, 320, 480) }
        assertEquals(1, mailList(owner).count)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun emptyMailboxAndSearchOfferRelevantActions() = mounted(focused = true) { owner ->
        fun draw() = repeat(2) { layout(owner, 320, 480) }
        fun action(label: String) = views(owner.window.decorView).single {
            it.isShown && it.isClickable && it.contentDescription == label
        }
        owner.model.page.value = page("synthetic", "INBOX", emptyList())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        assertTrue(action("Refresh").height >= 48)
        captureMailScreen(owner, "empty-mailbox")
        owner.model.page.value = visualInbox()
        draw()
        val item = owner.toolbar.menu.findItem(99)
        assertTrue(item.expandActionView())
        val search = item.actionView as NativeSearchView
        search.setQuery("unmatched-fixture", false)
        draw()
        assertEquals(0, mailList(owner).count)
        val clear = action("Clear search")
        assertTrue(clear.height >= 48)
        captureMailScreen(owner, "empty-search")
        assertTrue(clear.performClick())
        draw()
        assertEquals("", owner.model.filter)
        assertEquals(7, mailList(owner).count)
        assertFalse(clear.isShown)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun composeClearsMessagesOnCompactScreens() = mounted(focused = true) { owner ->
        owner.model.page.value = visualInbox()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        for ((width, height) in listOf(320 to 480, 360 to 640, 480 to 320, 720 to 900)) {
            fun draw() = repeat(2) { layout(owner, width, height) }
            draw()
            val list = mailList(owner)
            repeat(12) { list.scrollListBy(-80) }
            draw()
            val compose = views(owner.window.decorView).single { it.isShown && it.contentDescription == "Compose" }
            fun top(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[1]
            captureMailScreen(owner, "inbox-$width-$height")
            val button = compose as smallthingz.ui.components.NativeMaterialButtonView
            val host = compose.parent as android.widget.FrameLayout
            assertSame("No extra compose row", list.parent.parent, host)
            assertEquals(owner.dp(54), compose.width)
            assertEquals(owner.dp(54), compose.height)
            assertEquals("No visible label", null, button.label.parent)
            assertEquals("", button.label.getText().toString())
            assertEquals("Compose", compose.tooltipText.toString())
            // Robolectric has no compositor, so the standalone host may not
            // advertise a live node. Ask the actual accessibility delegate to populate one.
            val node = android.view.accessibility.AccessibilityNodeInfo()
            button.mergedRowAccessibility.onInitializeAccessibilityNodeInfo(button, node)
            assertEquals("Compose", node.contentDescription?.toString())
            assertTrue(compose.isEnabled && compose.isClickable)
            assertTrue("List reaches beneath floating action", top(list) + list.height > top(compose))
            assertTrue("Tail clearance allows final item above compose", list.paddingBottom >= compose.height)
            assertTrue("Compose sits at end", compose.right > host.width / 2)
            assertTrue("Compose sits at bottom", compose.bottom > host.height / 2)
            val first = list.getChildAt(0)
            val subject = first.findViewById<View>(MailUi.id.message_list_second_line)
            val preview = first.findViewById<View>(MailUi.id.message_list_preview)
            val star = first.findViewById<View>(MailUi.id.message_list_star)
            val gap = top(preview) - top(subject) - subject.height
            assertTrue("Subject gap at $width x $height was $gap", gap in 0..2)
            assertTrue(star.width >= 48 && star.height >= 48 && star.isClickable)
            repeat(12) { list.scrollListBy(80) }
            draw()
            captureMailScreen(owner, "last-$width-$height")
            assertEquals(list.count - 1, list.lastVisiblePosition)
            assertTrue(top(list) + list.getChildAt(list.childCount - 1).bottom <= top(compose))
            owner.model.busy.value = true
            draw()
            assertEquals(owner.dp(54), compose.width)
            assertTrue(compose.isEnabled)
            owner.model.busy.value = false
            draw()
            assertEquals(owner.dp(54), compose.width)
        }
        val search = owner.toolbar.menu.findItem(99)
        assertTrue(search.expandActionView())
        repeat(2) { layout(owner) }
        assertEquals(0, mailList(owner).paddingBottom)
        assertTrue(search.collapseActionView())
        repeat(2) { layout(owner) }
        assertTrue(mailList(owner).paddingBottom >= owner.dp(54))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk=[35], qualifiers="w360dp-h640dp-night-mdpi")
    fun darkInboxKeepsReadAndUnreadSelectionsLegible() = mounted(focused = true) { owner ->
        owner.model.page.value = visualInbox()
        fun draw() = repeat(2) { layout(owner) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        assertTrue(android.graphics.Color.luminance(owner.palette.surface) < .25f)
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(owner.palette.onSurface, owner.palette.mailSelection) >= 4.5)
        val list = mailList(owner)
        assertTrue(list.getChildAt(0).performLongClick())
        draw()
        assertTrue(list.getChildAt(2).performLongClick())
        draw()
        for (position in 0..2) {
            val checked = list.getChildAt(position).findViewById<View>(MailUi.id.message_list_selected)
            assertEquals("Check mark for row $position", position != 1, checked.isShown)
        }
        captureMailScreen(owner, "dark-selection")
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun sortAndSettingsUseAnchoredChoicesWithGearOnTheRight() = mounted(focused = true) { owner ->
        owner.model.page.value = visualInbox()
        fun draw() = repeat(2) { layout(owner) }
        fun pick(label: String) {
            val option = views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeDropdown<*>>()
                .single { it.isShown && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                    it.createAccessibilityNodeInfo().contentDescription?.toString() == label }
            assertTrue(option.performClick())
            repeat(12) { settle() }
        }
        fun gear() = requireNotNull(owner.toolbar.findViewById<View>(MailUi.id.home_settings))
        draw()
        val actions = owner.toolbar.menu.run { (0 until size()).map { getItem(it) }.filter { it.isVisible } }
        assertEquals(listOf("Search", "Sort by", "Settings"), actions.map { it.title.toString() })
        val sort = actions[1]
        for (width in listOf(320, 960, 360)) {
            repeat(2) { layout(owner, width) }
            val gearX = IntArray(2).also { gear().getLocationOnScreen(it) }[0]
            val sortIcon = requireNotNull(owner.toolbar.findViewById<View>(sort.itemId))
            val sortX = IntArray(2).also { sortIcon.getLocationOnScreen(it) }[0]
            assertTrue("gear is trailing at $width, x=$gearX", width - gearX - gear().width in 0..24)
            assertTrue(sortX + sortIcon.width <= gearX)
            assertFalse(owner.toolbar.canShowOverflowMenu())
        }
        val first = mailList(owner).getChildAt(0)
        assertFalse(first.findViewById<View>(MailUi.id.message_list_selected).isShown)
        assertTrue(first.findViewById<View>(MailUi.id.message_list_avatar_image).isShown)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        captureMailScreen(owner, "inbox")
        assertTrue(owner.toolbar.menu.performIdentifierAction(sort.itemId, 0))
        draw()
        captureMailScreen(owner, "sort")
        pick("Oldest first")
        assertEquals(MailPageOrder.Oldest, owner.mailSettings.pageOrder)
        assertEquals("6", firstKey(mailList(owner)))
        assertTrue(owner.toolbar.menu.performIdentifierAction(MailUi.id.home_settings, 0))
        draw()
        captureMailScreen(owner, "settings")
        assertTrue(views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .single { it.isShown && it.titleView.text.toString() == "Message preview" }.performClick())
        draw()
        val settingsMenu = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<smallthingz.ui.components.NativePopupMenu<*>>().single { it.isAttachedToWindow }
        val leaf = views(settingsMenu).filterIsInstance<ParagraphView>()
            .single { it.getText() == "3 lines" && it.parent?.javaClass?.simpleName == "NativeMenuRowView" }
        val windowRoot = ReflectionHelpers.callInstanceMethod<Any>(owner.window.decorView, "getViewRootImpl")
        val focus = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowViewRootImpl>(windowRoot)
        focus.callWindowFocusChanged(false)
        settingsMenu.dispatchWindowFocusChanged(true)
        val origin=IntArray(2).also(settingsMenu::getLocationOnScreen)
        val point=IntArray(2).also(leaf::getLocationOnScreen)
        val x=point[0]-origin[0]+leaf.width/2f
        val y=point[1]-origin[1]+leaf.height/2f
        val at=android.os.SystemClock.uptimeMillis()
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
            val event=android.view.MotionEvent.obtain(at,android.os.SystemClock.uptimeMillis(),action,x,y,0).apply {
                source=android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            try { assertTrue(settingsMenu.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        assertEquals(2, owner.mailSettings.previewLines)
        focus.callWindowFocusChanged(true)
        repeat(12) { settle() }
        assertEquals(3, owner.mailSettings.previewLines)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertTrue(mailList(owner).isShown)
    }

    @Test fun predictiveBackRevealsInboxAndSettingsWithoutChangingRouteUntilCommit() =
        mounted(focused = true, animations = true) { owner ->
            val dispatcher = owner.onBackPressedDispatcher
            val left = BackEventCompat.EDGE_LEFT
            val right = BackEventCompat.EDGE_RIGHT
            fun event(edge: Int, progress: Float) = BackEventCompat(
                if (edge == left) progress * 360f else (1f - progress) * 360f, 200f, progress, edge)
            fun start(edge: Int = left) = dispatcher.dispatchOnBackStarted(event(edge, 0f))
            fun drag(progress: Float, edge: Int = left) = dispatcher.dispatchOnBackProgressed(event(edge, progress))
            fun settleMotion() {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(275))
                layout(owner)
            }
            fun cancel() {
                dispatcher.dispatchOnBackCancelled()
                settleMotion()
                assertEquals(0f, owner.toolbar.translationX, 0f)
                assertEquals(1f, owner.toolbar.alpha, 0f)
            }
            val items = (0..28).map { "Message $it" }
            owner.model.page.value = page("one", "INBOX", items)
            layout(owner)
            val inbox = mailList(owner)
            inbox.setSelectionFromTop(6, -5)
            layout(owner)
            val anchor = firstKey(inbox)
            owner.model.reading = true
            owner.model.page.value = page("one", "INBOX", items).put("selected", 6)
                .put("body", "Mail\n\nA private fixture.")
            settleMotion()
            val reader = views(owner.window.decorView).filterIsInstance<MessageReader>().single()
            assertTrue(reader.isShown)
            assertFalse(inbox.isShown)
            assertEquals(items[7], owner.adjacentMessage(1)?.getString("key"))
            assertEquals(items[5], owner.adjacentMessage(-1)?.getString("key"))
            start()
            drag(.6f)
            val dragged = reader.translationX
            assertTrue(dragged > 0 && inbox.isShown && owner.model.reading)
            val behind = requireNotNull(owner.motion.surface().behind)
            val offset = behind.translationX
            assertTrue(offset < 0f)
            fun rebind() {
                owner.model.page.value = page("one", "INBOX", items).put("selected", 6)
                    .put("body", "Mail\n\nA private fixture.")
                layout(owner)
                assertTrue(inbox.isShown)
            }
            rebind()
            assertEquals(offset, behind.translationX, 0f)
            drag(.2f)
            assertTrue(reader.translationX > 0 && reader.translationX < dragged)
            cancel()
            assertEquals(0f, reader.translationX, 0f)
            assertEquals(0f, behind.translationX, 0f)
            assertFalse(inbox.isShown)
            assertTrue(owner.model.reading)
            start(right)
            drag(.65f, right)
            assertTrue(reader.translationX < 0)
            val rightOffset = behind.translationX
            assertTrue(rightOffset > 0f)
            rebind()
            dispatcher.onBackPressed()
            assertFalse(owner.model.reading)
            assertTrue(inbox.isShown)
            assertEquals(rightOffset, behind.translationX, .01f)
            settleMotion()
            assertEquals(0f, behind.translationX, .01f)
            assertFalse(owner.model.reading)
            assertEquals(anchor, firstKey(inbox))
            assertTrue(inbox.isShown)

            owner.settings()
            settleMotion()
            val settings = owner.motion.surface().front
            val category = ManagedMailStorage.Category.MAILBOX
            val meta = ManagedMailStorage.Item("1", category, "Index", 512L, 1234L, false)
            val snapshot = ManagedMailStorage.Snapshot::class.java.declaredConstructors.single { it.parameterCount == 4 }
                .newInstance(listOf(meta), false, Any(), emptyMap<String, Any>()) as ManagedMailStorage.Snapshot
            owner.storageSettings { snapshot }
            settleMotion()
            val storage = owner.motion.surface().front
            assertFalse(settings.isAttachedToWindow)
            start()
            drag(.25f)
            assertTrue(settings.isShown && storage.translationX > 0)
            cancel()
            assertEquals("storage", owner.model.route)
            assertFalse(settings.isAttachedToWindow)
            val row = views(storage).filterIsInstance<NativeSettingsRow>().first { it.titleView.text.toString() == category.label }
            assertTrue(row.performClick())
            settleMotion()
            val detail = requireNotNull(owner.motion.nested)
            start()
            drag(.35f)
            assertTrue(detail.front.translationX > 0 && detail.behind?.isShown == true)
            assertFalse(settings.isAttachedToWindow)
            dispatcher.onBackPressed()
            settleMotion()
            assertNull(owner.motion.nested)
            assertEquals("storage", owner.model.route)
            start()
            drag(.85f)
            dispatcher.onBackPressed()
            settleMotion()
            assertEquals("settings", owner.model.route)
            start()
            drag(.5f)
            assertTrue(inbox.isShown)
            cancel()
            assertEquals("settings", owner.model.route)
            assertFalse(inbox.isShown)
            dispatcher.onBackPressed()
            settleMotion()
            assertTrue(inbox.isShown)
            assertEquals(anchor, firstKey(inbox))
        }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun detailsAndAttachmentsNavigateWithoutDialogsAndKeepTheReader() = mounted(focused = true) { owner ->
        val model = owner.model
        fun part(name: String, id: Int) = JSONObject().put("name", name).put("id", id).put("size", 1)
        val message = page("one", "Inbox", listOf("12"))
            .put("selected", 0).put("body", "Header\n\nHere are the revised drawings. Please check the entrance.")
            .put("files", JSONArray().put(part("floor-plan.pdf", 1)).put(part("entrance.png", 2)))
            .put("headers", JSONObject().put("to", JSONArray().put(JSONObject().put("name", "Leon")
                .put("address", "leon@example.invalid"))))
        message.getJSONArray("rows").getJSONObject(0).put("sender", "Morgan Pierce")
            .put("address", "morgan@example.invalid").put("subject", "Revised floor plans")
            .put("date", System.currentTimeMillis()).put("attachments", true)
        message.put("replyFields", JSONObject().put("to", "morgan@example.invalid"))
        message.put("trash", true).getJSONArray("folders")
            .put(JSONObject().put("name", "Archive").put("key", "Archive").put("id", 1))
        model.reading = true
        model.page.value = message
        fun draw() = repeat(3) { layout(owner) }
        fun rows() = views(owner.motion.surface().front).filterIsInstance<NativeSettingsRow>().toList()
        fun all() = owner.toolbar.menu.run { (0 until size()).map(::getItem).single { it.title == "Save all" } }
        fun save() = views(owner.motion.surface().front)
            .filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
            .single { it.contentDescription == "Save floor-plan.pdf" }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        val reader = owner.motion.surface().front
        assertTrue(reader is MessageReader)
        val menu = owner.toolbar.menu
        val visible = views(owner.toolbar).filterIsInstance<NativeTopBarAction>().filter { it.isShown }.map { it.id }.toSet()
        val actions = (0 until menu.size()).map(menu::getItem)
        assertTrue(actions.any { it.title == "Archive" })
        assertEquals(listOf("Trash"), actions.filter { it.itemId in visible }.map { it.title.toString() })
        val replyButtons = views(reader).filterIsInstance<NativeTopBarAction>().filter { it.isShown }.toList()
        assertEquals(2, replyButtons.size)
        for (button in replyButtons) {
            val bitmap = android.graphics.Bitmap.createBitmap(button.width, button.height, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                button.draw(android.graphics.Canvas(bitmap))
                val blank = (0 until button.width).count { android.graphics.Color.alpha(bitmap.getPixel(it, button.height / 2)) == 0 }
                assertTrue("Reader actions must share the header surface", blank >= button.width / 3)
            } finally { bitmap.recycle() }
        }
        captureMailScreen(owner, "reader")
        owner.messageDetails(message)
        draw()
        assertEquals("message-details", model.route)
        assertSame(reader, owner.motion.surface().behind)
        captureMailScreen(owner, "details")
        assertTrue(rows().single { it.titleView.text.toString() == "From" }.performClick())
        draw()
        assertTrue(views(owner.window.decorView).filterIsInstance<smallthingz.ui.components.NativeDropdown<*>>()
            .any { it.isShown && it.createAccessibilityNodeInfo().contentDescription?.toString() == "Copy address" })
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertEquals("message-details", model.route)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertSame(reader, owner.motion.surface().front)
        model.busy.value = true
        owner.attachments(message)
        draw()
        assertEquals("attachments", model.route)
        assertSame(reader, owner.motion.surface().behind)
        assertEquals(listOf("floor-plan.pdf", "entrance.png"), rows().map { it.titleView.text.toString() })
        assertTrue(rows().all { it.isShown && it.isEnabled })
        assertTrue(all().isEnabled && save().isEnabled)
        captureMailScreen(owner, "attachments")
        assertNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        assertTrue(save().performClick())
        val firstRequest = checkNotNull(model.documentPicker.pending).owner as MailDocumentRequest.Save
        assertEquals("floor-plan.pdf", firstRequest.parts.single().name)
        val firstLaunch = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, firstLaunch.intent.action)
        model.busy.value = false
        draw()
        val staleSave = save()
        val staleAll = all()
        // Equal data on a new page must retire every handle owned by the old one.
        model.page.value = JSONObject(message.toString())
        draw()
        assertFalse(owner.inPage)
        assertFalse(staleSave.isAttachedToWindow)
        assertFalse(staleSave.performClick())
        (staleAll as androidx.appcompat.view.menu.MenuItemImpl).invoke()
        assertSame(firstRequest, model.documentPicker.pending?.owner)
        assertNull(shadowOf(owner).nextStartedActivityForResult)
        // A late old result after A→B cannot authorize the new reader or touch a destination.
        val untouched = java.io.File.createTempFile("mail-picker-untouched", ".txt", owner.cacheDir)
        untouched.writeText("fixture")
        try {
            assertTrue(owner.activityResultRegistry.dispatchResult(firstLaunch.requestCode, android.app.Activity.RESULT_OK,
                Intent().setData(android.net.Uri.fromFile(untouched))))
            assertNull(model.documentPicker.pending)
            assertEquals("fixture", untouched.readText())
        } finally { untouched.delete() }
        owner.attachments(model.page.value)
        draw()
        assertTrue(owner.toolbar.menu.performIdentifierAction(all().itemId, 0))
        val secondReceipt = checkNotNull(model.documentPicker.pending)
        assertEquals(listOf("floor-plan.pdf", "entrance.png"), (secondReceipt.owner as MailDocumentRequest.Save).parts.map { it.name })
        val secondLaunch = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, secondLaunch.intent.action)
        assertNotEquals(firstLaunch.requestCode, secondLaunch.requestCode)
        owner.activityResultRegistry.dispatchResult(firstLaunch.requestCode, android.app.Activity.RESULT_OK,
            Intent().setData(android.net.Uri.parse("content://fixture.invalid/stale")))
        assertSame(secondReceipt, model.documentPicker.pending)
        assertTrue(owner.activityResultRegistry.dispatchResult(secondLaunch.requestCode, android.app.Activity.RESULT_CANCELED, null))
        assertNull(model.documentPicker.pending)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertTrue(reader.isShown && model.reading)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun storageDeletesOnlyTheChosenFixtureAndReturnsWhenCategoryEmpties() = mounted(focused = true) { owner ->
        val file = java.io.File.createTempFile("storage-fixture", ".img", owner.cacheDir)
        file.writeText("sample")
        val images = ManagedMailStorage.Category.IMAGES
        val item = ManagedMailStorage.Item("image:fixture", images, "Image", file.length(), 1000L, true)
        val unknown = item.copy(id = "other", label = "Unrecognized data", category = ManagedMailStorage.Category.OTHER, removable = false)
        val zero = item.copy(id = "empty", category = ManagedMailStorage.Category.MAILBOX, bytes = 0L, removable = false)
        fun scan(): ManagedMailStorage.Snapshot {
            val entries = listOfNotNull(unknown, zero, item.takeIf { file.exists() })
            return ManagedMailStorage.Snapshot::class.java.declaredConstructors.single { it.parameterCount == 4 }
                .newInstance(entries, false, Any(), emptyMap<String, Any>()) as ManagedMailStorage.Snapshot
        }
        fun rows() = views(owner.motion.surface().front)
            .filterIsInstance<NativeSettingsRow>().filter { it.isShown }.associateBy { it.titleView.text.toString() }
        fun draw() = repeat(2) { layout(owner) }
        fun confirm(label: String) {
            assertTrue(rows().getValue(item.label).performClick())
            val dialog = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            val decor = requireNotNull(dialog.window).decorView
            repeat(3) { settle() }
            val button = views(decor).filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                .single { it.label.getText() == label }
            assertTrue(button.performClick())
            repeat(14) { settle() }
            draw()
        }
        try {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
            owner.storageSettings(remove = { snapshot, id ->
                assertEquals(item.id, id)
                assertSame(item, snapshot.entries(images).single())
                assertTrue(file.delete())
                ManagedMailStorage.DeleteResult.DELETED
            }) { scan() }
            draw()
            assertEquals(setOf(images.label), rows().keys)
            val key = views(rows().getValue(images.label)).filterIsInstance<android.widget.ImageView>().single()
            val icon = android.graphics.Bitmap.createBitmap(key.width, key.height, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                key.draw(android.graphics.Canvas(icon))
                assertEquals(smallthingz.ui.email.EmailStorageChart.categoryColor(images.ordinal, owner.palette),
                    icon.getPixel(icon.width / 2, icon.height / 2))
            } finally { icon.recycle() }
            assertTrue(rows().getValue(images.label).performClick())
            draw()
            captureMailScreen(owner, "category")
            confirm("Cancel")
            assertTrue(file.exists())
            confirm("Remove")
            assertFalse(file.exists())
            assertNull(owner.motion.nested)
            assertTrue(rows().isEmpty())
            assertTrue(owner.toolbar.menu.getItem(0).isVisible)
        } finally { file.delete() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun mailboxOrderAndStorageRefreshFollowTheVisiblePage() = mounted(focused = true) { owner ->
        val page = page("one", "INBOX", listOf("message")).put("older", true)
        page.getJSONArray("rows").getJSONObject(0).put("read", false).put("star", true)
        owner.model.page.value = page
        fun draw() { repeat(2) { layout(owner) } }
        fun commands() = owner.toolbar.menu.run { (0 until size()).map { getItem(it) }.filter { it.isVisible } }
        draw()
        val actions = commands()
        assertEquals(listOf("Search", "Sort by", "Settings"), actions.map { it.title.toString() })
        assertFalse(owner.toolbar.canShowOverflowMenu())
        fun x(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }[0]
        val positions = actions.map { item ->
            val search = item.actionView as? NativeSearchView
            // Search renders a separate presentation, without the menu item's ID.
            val action = views(owner.toolbar).filterIsInstance<NativeTopBarAction>().filter { it.isShown }.single {
                if (search == null) it.id == item.itemId
                else views(it).any { child -> child.contentDescription?.toString() == search.queryHint.toString() }
            }
            x(action)
        }
        assertTrue(positions.zipWithNext().all { (a,b) -> a < b })
        val category = ManagedMailStorage.Category.IMAGES
        val entries = List(80) { i ->
            ManagedMailStorage.Item("image:$i", category, "Image $i", 1024L, 1000L - i, true)
        }
        val extras = listOf(ManagedMailStorage.Category.MESSAGES to 170, ManagedMailStorage.Category.MAILBOX to 46,
            ManagedMailStorage.Category.ATTACHMENTS to 105, ManagedMailStorage.Category.DRAFTS to 32)
            .map { (kind, kb) -> ManagedMailStorage.Item(kind.name, kind, "Fixture", kb * 1024L, 1000L, false) }
        // Supply metadata only. No file paths or deletion receipts enter this test.
        val inventory = ManagedMailStorage.Snapshot::class.java.declaredConstructors.single { it.parameterCount == 4 }
            .newInstance(entries + extras, false, Any(), emptyMap<String, Any>()) as ManagedMailStorage.Snapshot
        var scans = 0
        owner.storageSettings { scans++; inventory }
        fun heading(text: String) = views(owner.toolbar).filterIsInstance<ParagraphView>()
            .single { it.isShown && it.getText() == text }
        fun rows() = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>().filter { it.isShown }
        draw()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        draw()
        captureMailScreen(owner, "storage")
        val refresh = commands().single()
        assertEquals("Refresh storage", refresh.title.toString())
        assertNotNull(refresh.icon)
        assertFalse(owner.toolbar.canShowOverflowMenu())
        assertTrue(owner.toolbar.menu.performIdentifierAction(refresh.itemId, 0))
        draw()
        assertEquals(2, scans)
        assertTrue(rows().single { it.titleView.text.toString() == category.label }.performClick())
        draw()
        val title = heading(category.label)
        val size = android.text.format.Formatter.formatFileSize(owner, inventory.totals.getValue(category))
        val trailing = heading(size)
        assertTrue(title.width > 0 && trailing.width > 0)
        assertTrue(x(title) + title.width <= x(trailing))
        assertTrue(commands().none { it.title == "Refresh storage" })
        assertTrue(rows().none { it.titleView.text.toString() in setOf("All categories", category.label) })
        val list = mailList(owner)
        assertEquals(entries.size, list.count)
        assertTrue(list.childCount in 1 until list.count)
        assertTrue(rows().any { it.titleView.text.toString() == entries.first().label })
        list.setSelection(entries.lastIndex)
        draw()
        assertEquals(entries.lastIndex, list.lastVisiblePosition)
        assertTrue(rows().any { it.titleView.text.toString() == entries.last().label })
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertTrue(heading("Storage").width > 0)
        assertFalse(views(owner.toolbar).filterIsInstance<ParagraphView>().any { it.isShown && it.getText() == size })
        assertEquals("Refresh storage", commands().single().title.toString())
        assertEquals(1, rows().count { it.titleView.text.toString() == category.label })
        assertEquals(2, scans)
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        assertTrue(commands().none { it.title == "Refresh storage" })
    }

    @Test
    @Config(qualifiers = "w960dp-h640dp-land-mdpi")
    fun wideUnifiedSettingsAndMixedSelectionUseInlineIcons() = mounted(focused = true) { owner ->
        val users = listOf("one", "two", "three")
        val page = unified(users, listOf("same" to 2, "same" to 0, "same" to 1))
        val sources = page.getJSONArray("accountCounts").objects()
        sources.forEachIndexed { index, source ->
            val folders = source.getJSONArray("folders")
            for (name in listOf("Archive", "Spam", "Work")) {
                folders.put(JSONObject().put("id", folders.length()).put("key", "$index/$name").put("name", name))
            }
        }
        owner.model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
            .invoke(owner.model, sources.map { it.getJSONObject("owner") })
        owner.model.page.value = page
        fun draw() = layout(owner, 960)
        fun inlineAction(id: Int) = views(owner.toolbar).filterIsInstance<NativeTopBarAction>()
            .single { it.id == id && it.isShown }.also {
                assertTrue(it.width > 0 && it.height > 0)
                assertNotNull(it.iconPainter)
            }
        draw()
        assertEquals(3, mailList(owner).count)
        assertFalse(owner.toolbar.canShowOverflowMenu())
        assertEquals(View.VISIBLE, owner.toolbar.windowVisibility)
        assertTrue(owner.toolbar.hasWindowFocus())
        assertTrue(inlineAction(MailUi.id.home_settings).accessibilityAction.performClick())
        draw()
        assertEquals("settings", owner.model.route)
        val rows = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .filter { it.isShown }.map { it.titleView.text.toString() }.toList()
        assertTrue(rows.containsAll(users))
        owner.onBackPressedDispatcher.onBackPressed()
        draw()
        val list = mailList(owner)
        assertTrue(list.getChildAt(0).performLongClick())
        draw()
        assertTrue(owner.toolbar.menu.performIdentifierAction(MailUi.id.select_all, 0))
        draw()
        val selection = list.adapter.javaClass.getDeclaredField("selection").apply { isAccessible = true }
            .get(list.adapter) as Set<*>
        assertEquals(setOf(0, 1, 2), selection)
        val menu = owner.toolbar.menu
        val commands = (0 until menu.size()).map(menu::getItem).filter { it.isVisible }
        assertEquals(setOf("Mark unread", "Trash", "Move to", "Copy to", "Archive", "Move to spam",
            "Star", "Select all"), commands.map { it.title.toString() }.toSet())
        commands.forEach {
            assertNotNull(it.title.toString(), it.icon)
            if (it.title in listOf("Archive", "Trash")) inlineAction(it.itemId)
            else assertFalse(views(owner.toolbar).filterIsInstance<NativeTopBarAction>().any { v -> v.isShown && v.id == it.itemId })
        }
    }

    private fun unified(users:List<String>,keys:List<Pair<String,Int>>):JSONObject = JSONObject().put("unified",true)
        .put("accountCounts",JSONArray(users.mapIndexed { index,user -> JSONObject().put("index",index).put("folder",0)
            .put("owner",JSONObject().put("host","fixture.invalid").put("user",user))
            .put("folders",JSONArray().put(JSONObject().put("key","INBOX").put("name","Inbox"))) }))
        .put("rows",JSONArray(keys.mapIndexed { index,(key,account) -> JSONObject().put("id",index).put("key",key)
            .put("folder",0).put("accountIndex",account).put("subject",key).put("sender","Synthetic").put("read",true) }))
    private fun firstKey(list:ListView)=(list.adapter.getItem(list.firstVisiblePosition) as JSONObject).getString("key")
    private fun mailList(owner:MainActivity)=views(owner.window.decorView).filterIsInstance<ListView>().single { it.isShown }
    private fun refresh(owner:MainActivity,old:JSONObject,next:JSONObject) {
        val scope=owner.model.javaClass.getDeclaredMethod("scope",JSONObject::class.java).apply{isAccessible=true}
        val before=scope.invoke(owner.model,old) as MailNavigationScope
        val after=scope.invoke(owner.model,next) as MailNavigationScope
        assertTrue(before.samePage(after))
        @Suppress("UNCHECKED_CAST") val receipt=owner.model.javaClass.getDeclaredField("refreshSelection").apply{isAccessible=true}.get(owner.model) as MailRefreshSelectionReceipt<JSONObject>
        receipt.record(true,true,true,old,next,owner.model.page.value,before,after)
        owner.model.page.value=next
        assertSame(old,owner.model.refreshSelectionOrigin(next))
    }
    private fun page(user:String,folder:String,keys:List<String>):JSONObject = JSONObject().put("folder",0).put("number",1).put("live",true)
        .put("folders",JSONArray().put(JSONObject().put("id",0).put("key",folder).put("name",folder)))
        .put("draftOwner",JSONObject().put("host","fixture.invalid").put("user",user))
        .put("owner",JSONArray().put("fixture.invalid").put(user))
        .put("rows",JSONArray(keys.mapIndexed { index,key -> JSONObject().put("id",index).put("key",key).put("subject",key).put("sender","Synthetic").put("read",true) }))
    private fun mounted(focused: Boolean = false, animations: Boolean = false, test:(MainActivity)->Unit) {
        RuntimeEnvironment.getApplication().getSharedPreferences("appearance",0).edit().clear().commit()
        val set=ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType).apply{isAccessible=true}
        val get=ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply{isAccessible=true}
        val old=get.invoke(null) as Float; set.invoke(null, if (animations) 1f else 0f)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        // AndroidViewModelFactory.getInstance can retain a previous Robolectric Application.
        val activity = controller.get()
        val factory = ViewModelProvider.AndroidViewModelFactory(RuntimeEnvironment.getApplication())
        ViewModelProvider(activity.viewModelStore, factory)[MailModel::class.java]
        controller.setup().visible()
        try {
            val owner = controller.get()
            assertSame(owner.applicationContext, owner.model.getApplication<android.app.Application>())
            if (focused) {
                controller.windowFocusChanged(true)
                // Robolectric leaves the attached, focused window marked GONE without a compositor.
                val info = ReflectionHelpers.getField<Any>(owner.window.decorView, "mAttachInfo")
                ReflectionHelpers.setField(info, "mWindowVisibility", View.VISIBLE)
            }
            assertFalse(MailEngine.available)
            assertTrue(owner.model.accounts.value.isEmpty())
            test(owner)
        }
        finally{controller.pause().stop().destroy();set.invoke(null,old)}
    }
    private fun layout(owner: MainActivity, width: Int = 360, height: Int = 640) {
        val root = owner.window.decorView
        settle()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
        settle()
    }
    private fun settle()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
    private fun views(v:View):Sequence<View> = sequence{yield(v);if(v is ViewGroup)for(i in 0 until v.childCount)yieldAll(views(v.getChildAt(i)))}
}
