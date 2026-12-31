package app.smallthingz.bettermail

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest=Config.NONE, sdk=[35])
class UnifiedMailboxRouteTest {
    private val a = "mail-a.example.invalid" to "same@example.invalid"
    private val b = "mail-b.example.invalid" to "same@example.invalid"
    // Both accounts deliberately carry the SAME provider-local UID/epoch.
    private val uid = "imap:11:7"
    private fun owner(id:Pair<String,String>) = JSONObject().put("host",id.first).put("user",id.second)
    private fun record(id:Pair<String,String>) = owner(id).put("syntheticMarker",id.first)
    private fun folders(vararg keys:String) = JSONArray(keys.map { JSONObject().put("key",it) })
    private fun source(index:Int,id:Pair<String,String>,folder:Int=0,keys:Array<String> = arrayOf("INBOX","Archive")) =
        JSONObject().put("index",index).put("owner",owner(id)).put("folder",folder).put("folders",folders(*keys))
    private fun row(id:Int,index:Int,folder:Int=0,key:String=uid) =
        JSONObject().put("id",id).put("accountIndex",index).put("folder",folder).put("sourceId",0).put("key",key)
    private fun page(aIndex:Int=0,bIndex:Int=1,aFolder:Int=0) =
        JSONObject().put("unified",true)
            .put("accountCounts",JSONArray(listOf(
                source(bIndex,b),
                source(aIndex,a,aFolder,if(aFolder==0) arrayOf("INBOX","Archive") else arrayOf("Archive","INBOX"))
            )))
            .put("rows",JSONArray(listOf(row(0,aIndex,aFolder),row(1,bIndex))))
    private fun cache(id:Pair<String,String>,selected:Int=1) =
        JSONObject().put("cached",true).put("live",false).put("owner",JSONArray(listOf(id.first,id.second)))
            .put("draftOwner",owner(id)).put("folder",selected).put("folders",folders("Archive","INBOX"))
            .put("rows",JSONArray(listOf(JSONObject().put("id",0).put("key","imap:11:8"),
                JSONObject().put("id",1).put("key",uid))))
    @Test fun largeRefreshFindsMovedSelectionAndRejectsAmbiguousTail() {
        val target = checkNotNull(UnifiedMailboxRoute.row(page(), 0))
        val refreshed = page(aIndex = 7, bIndex = 0, aFolder = 1)
        val rows = JSONArray()
        repeat(4096) { i -> rows.put(row(i, 7, 1, "imap:11:${i + 100}")) }
        rows.put(3, row(3, 0)) // Same UID in another account.
        rows.put(2048, row(2048, 7, 1))
        refreshed.put("rows", rows)
        assertEquals(2048, UnifiedMailboxRoute.find(refreshed, target))
        rows.put(4095, row(4095, 7, 1))
        assertNull(UnifiedMailboxRoute.find(refreshed, target))
        rows.put(4095, JSONObject.NULL)
        assertNull(UnifiedMailboxRoute.find(refreshed, target))
        rows.put(4095, row(4095, 0, key = "imap:11:12345"))
        rows.put(2048, row(2047, 7, 1))
        assertNull(UnifiedMailboxRoute.find(refreshed, target))
    }

    @Test fun backgroundPreviewsOnlyFillMatchingVisibleEnvelopes() {
        fun envelope(row: JSONObject) = row.put("mid", "m@example.invalid").put("bytes", 128)
            .put("subject", "Old subject").put("preview", "Old subject")
        val patch = JSONObject().put("key", uid).put("mid", "m@example.invalid")
            .put("size", 128).put("preview", "Cached body")
        val reply = JSONObject().put("previewFolder", "INBOX").put("previewRows", JSONArray().put(patch))
        val view = page(aIndex = 5, bIndex = 2, aFolder = 1)
        val rows = view.getJSONArray("rows")
        val first = envelope(rows.getJSONObject(0)).put("star", true)
        val other = envelope(rows.getJSONObject(1))
        val result = fillMailPreviews(view, a, reply)
        val changed = result.getJSONArray("rows").getJSONObject(0)
        assertEquals("Cached body", changed.getString("preview"))
        assertTrue(changed.getBoolean("star"))
        assertSame(other, result.getJSONArray("rows").getJSONObject(1))
        assertEquals("Old subject", first.getString("preview"))
        assertSame(result, fillMailPreviews(result, a, reply))
        assertSame(view, fillMailPreviews(view, a, reply.put("previewFolder", "Archive")))
        reply.put("previewFolder", "INBOX")
        for ((field, value) in listOf("mid" to "different", "size" to 129, "key" to "imap:12:7")) {
            val stale = JSONObject(patch.toString()).put(field, value)
            assertSame(view, fillMailPreviews(view, a, JSONObject(reply.toString())
                .put("previewRows", JSONArray().put(stale))))
        }

        val single = cache(a)
        envelope(single.getJSONArray("rows").getJSONObject(1)).put("mid", JSONObject.NULL).put("preview", "")
        patch.put("mid", JSONObject.NULL)
        assertSame(single, fillMailPreviews(single, b, reply))
        val updated = fillMailPreviews(single, a, reply)
        assertTrue(updated.getBoolean("warmed"))
        assertEquals("Cached body", updated.getJSONArray("rows").getJSONObject(1).getString("preview"))
        assertSame(single, fillMailPreviews(single, a, reply.put("previewRows", JSONArray().put(patch).put(patch))))
    }

    @Test fun warmSingleAccountUpdatesItsUnifiedPreviewBeforeTheNextProvider() {
        val unified = page()
        val original = unified.getJSONArray("rows").getJSONObject(0).put("bytes", 123).put("mid", JSONObject.NULL)
        val warmed = cache(a).put("warmed", true)
        warmed.getJSONArray("rows").getJSONObject(1).put("preview", "Ready now")
            .put("bytes", 123).put("mid", JSONObject.NULL)
        val updated = fillMailPreviews(unified, a, warmed)
        assertEquals("Ready now", updated.getJSONArray("rows").getJSONObject(0).getString("preview"))
        assertFalse(original.has("preview"))
        assertSame(unified, fillMailPreviews(unified, b, warmed))
        assertSame(unified, fillMailPreviews(unified, a, warmed.put("folder", 0)))
    }

    private fun capture(page:JSONObject=page(),dest:Int?=null) =
        checkNotNull(UnifiedMailboxRoute.capture(page,listOf(page.getJSONArray("rows").getJSONObject(0)),dest))

    private fun unifiedFolder(slot: String) = page().apply {
        val selected = if (slot == "inbox") 0 else 1
        put("unifiedFolder", slot).put("folder", selected).put("folders", folders("inbox", "archive"))
        getJSONArray("accountCounts").objects().forEach { source ->
            source.put("folder", selected).put("cached", true)
            val actual = source.getJSONArray("folders")
            actual.getJSONObject(0).put("unifiedFolder", "inbox")
            actual.getJSONObject(1).put("unifiedFolder", "archive")
            if (source.getInt("index") == 1) actual.getJSONObject(1).put("key", "Archiv")
        }
        getJSONArray("rows").objects().forEach { it.put("folder", selected) }
    }

    @Test fun switchingAndRenewingNeverPromoteAccounts() {
        val records = listOf(record(a), record(b))
        assertSame(records, orderedAccounts(records, records.last(), records.last()))
        val renewed = record(b).put("generation", 2)
        val rotated = orderedAccounts(records, records.last(), renewed)
        assertSame(records.first(), rotated.first())
        assertSame(renewed, rotated.last())
        val third = record("mail-c.example.invalid" to "three@example.invalid")
        assertEquals(rotated + third, orderedAccounts(rotated, third, third))
    }

    @Test fun drawerKeysAreDistinctFromProviderIndexesAndCachePaths() = runBlocking {
        val view = unifiedFolder("archive")
        assertEquals("inbox", UnifiedFolders.choice(view, 0))
        assertEquals("archive", UnifiedFolders.choice(view, 1))
        assertNull(UnifiedFolders.choice(view, 2))
        assertEquals("Archiv", UnifiedMailboxRoute.source(view, b)?.folderKey)
        val target = checkNotNull(CachedMailNavigation.reader(view, 0))
        val result = target.open("/fixture", JSONArray(), true) { request ->
            if (request.getString("action") == "cache") {
                assertEquals("Archive", request.getJSONObject("changes").getString("folderKey"))
                cache(a, 0)
            } else {
                assertEquals(0, request.getInt("folder"))
                cache(a, 0).put("selected", request.getInt("id")).put("body", "Archive")
            }
        }
        assertEquals(1, result?.optInt("selected"))
        assertNull(target.open("/fixture", JSONArray(), true) { cache(a, 1) })
        assertNull(CachedMailNavigation(null, "archive").open("/fixture", JSONArray(), false) {
            assertEquals("archive", it.getString("unifiedFolder"))
            unifiedFolder("inbox")
        })
        val moved = checkNotNull(UnifiedMailboxRoute.batch(view, JSONArray(listOf(0)), JSONArray(listOf(uid)), 0))
        assertEquals("INBOX", moved.destination)
        assertEquals(1, UnifiedMailboxRoute.remap(moved, cache(a, 0))?.destination)
        val source = view.getJSONArray("accountCounts").getJSONObject(1)
        source.getJSONArray("folders").getJSONObject(1).put("unifiedFolder", "sent")
        assertNull(UnifiedMailboxRoute.row(view, 0))
    }

    @Test fun missingPagesExcludeCachedAndUnavailableOwnersAndPreserveCustomCase() {
        val view = unifiedFolder("archive")
        val sources = view.getJSONArray("accountCounts")
        assertTrue(UnifiedFolders.missing(view).isEmpty())
        sources.getJSONObject(1).put("refreshRequired", true)
        assertEquals(setOf(a), UnifiedFolders.missing(view))
        assertNotNull(UnifiedMailboxRoute.row(view, 0))
        sources.getJSONObject(1).remove("refreshRequired")
        sources.getJSONObject(1).put("cached", false)
        assertEquals(setOf(a), UnifiedFolders.missing(view))
        assertNull(UnifiedMailboxRoute.row(view, 0))
        sources.getJSONObject(0).put("cached", false).put("folder", JSONObject.NULL)
        assertEquals(setOf(a), UnifiedFolders.missing(view))
        sources.getJSONObject(0).put("folders", JSONObject.NULL)
        assertEquals(setOf(a, b), UnifiedFolders.missing(view))
        val account = cache(a)
        val folders = account.getJSONArray("folders")
        folders.getJSONObject(0).put("unifiedFolder", "custom:Projects/A")
        folders.getJSONObject(1).put("unifiedFolder", "custom:Projects/a")
        assertEquals(1, UnifiedFolders.index(account, "custom:Projects/a"))
        assertNull(UnifiedFolders.index(account, "custom:projects/a"))
        folders.getJSONObject(1).put("unifiedFolder", "custom:Projects/A")
        assertNull(UnifiedFolders.index(account, "custom:Projects/A"))
    }

    @Test fun hiddenFoldersAreScopedToOneAccountAndNeverHideInbox() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = MailAccountPreferences(app, a.first, a.second)
        val archived = UnifiedFolders.digest("Archive")
        assertEquals("66f4804ee23ddc092d1bae43cb88186aa541187fff7c1cc8a4aa17e59a9f4123", archived)
        assertNotEquals(archived, UnifiedFolders.digest("archive"))
        prefs.hiddenFolders = setOf(archived, UnifiedFolders.digest("INBOX"))
        try {
            val folders = cache(a).getJSONArray("folders")
            assertFalse(UnifiedFolders.visible(folders.getJSONObject(0), prefs.hiddenFolders))
            assertTrue(UnifiedFolders.visible(folders.getJSONObject(1), prefs.hiddenFolders))
            var request: JSONObject? = null
            val model = MailModel(app) { request = it; unifiedFolder("inbox") }
            assertTrue(model.restoreCachedInbox(listOf(record(a), record(b))))
            val ids = checkNotNull(request).getJSONArray("id")
            val hidden = ids.getJSONObject(0).getJSONArray("hiddenFolders")
            assertTrue((0 until hidden.length()).any { hidden.getString(it) == archived })
            assertFalse(ids.getJSONObject(1).has("hiddenFolders"))
            assertFalse(ids.toString().contains("syntheticMarker"))
            assertEquals("Archiv", model.settingsFolders(1)[1].getString("key"))
        } finally { prefs.clear() }
    }

    @Test fun batchRebindKeepsSelectionOrderAndRejectsLateDuplicates() {
        val view = page()
        val pageRows = view.getJSONArray("rows")
        val first = pageRows.getJSONObject(0)
        val next = row(2, 0, key = "imap:11:8")
        pageRows.put(next)
        // The other account has the same UID as first. It must not be counted.
        val selected = listOf(first, next)
        val route = checkNotNull(UnifiedMailboxRoute.capture(view, selected, 1))
        val mapped = checkNotNull(UnifiedMailboxRoute.remap(route, cache(a)))
        assertEquals(listOf(1, 0), mapped.positions)
        assertEquals(0, mapped.destination)
        assertNull(UnifiedMailboxRoute.remap(route.copy(rows = route.rows + route.rows.first()), cache(a)))
        assertNull(UnifiedMailboxRoute.capture(view, listOf(first, first)))
        assertNull(UnifiedMailboxRoute.capture(view, listOf(first, pageRows.getJSONObject(1))))
        assertNull(UnifiedMailboxRoute.capture(view, listOf(first, row(2, 0, key = "stale"))))
        pageRows.put(row(3, 0))
        assertNull(UnifiedMailboxRoute.capture(view, selected))
        assertNull(UnifiedMailboxRoute.row(view, first))
        pageRows.put(3, JSONObject.NULL)
        assertNull(UnifiedMailboxRoute.capture(view, selected))
        for (bad in listOf(row(2, 0), JSONObject.NULL)) {
            val snapshot = cache(a)
            snapshot.getJSONArray("rows").put(bad)
            assertNull(UnifiedMailboxRoute.remap(route, snapshot))
        }
        val missing = cache(a)
        missing.getJSONArray("rows").getJSONObject(0).put("key", "imap:12:8")
        assertNull(UnifiedMailboxRoute.remap(route, missing))
    }

    @Test fun originalPageOwnerNotMutableIndexAndExactDestinationRemap() = runBlocking {
        val original = page(aIndex=0,bIndex=1)
        val route = capture(original,1)
        var records = listOf(record(b),record(a)) // user reordered, old row.accountIndex=0 would choose B.
        val opened = mutableListOf<Pair<String,String>>()
        val admission = UnifiedMailboxRoute.admit(route,{records}) { chosen ->
            opened += checkNotNull(UnifiedMailboxRoute.owner(chosen))
            records = listOf(record(a),record(b)) // changes again during actual worker await
            cache(a)
        }
        assertEquals(listOf(a),opened)
        assertNotNull(admission)
        assertEquals(a,UnifiedMailboxRoute.owner(admission!!.record))
        assertEquals(1,admission.remapped.folder) // inbox reindexed 0->1
        assertEquals(listOf(1),admission.remapped.positions) // uid reindexed 0->1
        assertEquals(0,admission.remapped.destination) // Archive reindexed 1->0
        assertEquals("Archive",route.destination)
    }

    @Test fun sharedWorkerSupersessionFencesOldModelMutationDetachAndCredentialRead() = runBlocking {
        val epoch=NativeMailboxEpoch()
        val original=checkNotNull(epoch.enter())
        val same=epoch.enter(original,required=true,changesContext=false)
        assertSame(original,same) // actual warm retains owner identity
        assertTrue(epoch.owns(original))
        val next=checkNotNull(epoch.enter(original,required=true))
        assertNotSame(original,next)
        // Original cache token cannot detach, mutate or authorize reading
        // another model's newly admitted native context.
        assertNull(epoch.enter(original,required=true))
        assertNull(epoch.enter(null,required=true))
        assertFalse(epoch.owns(original))
        assertTrue(epoch.owns(next))
        val newest=checkNotNull(epoch.enter())
        assertNull(epoch.enter(next,required=true))
        assertSame(newest,epoch.enter(newest,required=true,changesContext=false))
    }

    @Test fun awaitedOriginalCacheMayBeSupersededBeforeCleanupWithoutAnotherEffect() = runBlocking {
        val epoch=NativeMailboxEpoch()
        var original:NativeMailboxEpoch.Lease?=null
        var replacement:NativeMailboxEpoch.Lease?=null
        val route=capture()
        val result=UnifiedMailboxRoute.admit(route,{listOf(record(a),record(b))}) {
            original=epoch.enter() // actual native cache effect has begun
            replacement=epoch.enter() // another model's new context, original await still outstanding
            cache(b) // wrong returned owner, must fail route
        }
        assertNull(result)
        var detachCalls=0
        if (epoch.enter(original,required=true)!=null) detachCalls++
        assertEquals(0,detachCalls)
        assertTrue(epoch.owns(replacement))
        // If no supersession occurred the exact original cleanup is
        // admitted once, its successor invalidates original permanently.
        val own=checkNotNull(epoch.enter())
        if (epoch.enter(own,required=true)!=null) detachCalls++
        assertEquals(1,detachCalls)
        assertNull(epoch.enter(own,required=true))
    }

    @Test fun missingDuplicatePendingOwnerRefusedBeforeAndAfterCacheCall() = runBlocking {
        val route=capture()
        var calls=0
        val initial=listOf(
            listOf(record(b)),
            listOf(record(a),record(a),record(b)),
            listOf(record(a).put("pending","fixture"),record(b)),
            listOf(record(a),record(a).put("pending","fixture")),
        )
        for(records in initial) assertNull(UnifiedMailboxRoute.admit(route,{records}) { calls++; cache(a) })
        assertEquals(0,calls)
        for(after in initial) {
            var records=listOf(record(a),record(b))
            val result=UnifiedMailboxRoute.admit(route,{records}) { calls++; records=after;cache(a) }
            assertNull(result)
        }
        assertEquals(initial.size,calls)
    }

    @Test fun wrongCacheOwnerFolderDuplicateOrMalformedReceiptRefusedAfterOpen() = runBlocking {
        val route=capture()
        val good=cache(a)
        val wrongs=listOf(
            cache(b), cache(a).put("draftOwner",owner(b)),
            cache(a).put("owner",JSONArray(listOf(b.first,b.second))),
            cache(a).also { it.remove("owner") },
            cache(a).put("folder",0), cache(a).put("live",true),
            cache(a).put("cached","true"),
            cache(a).put("unified","true"),
            cache(a).put("folders",folders("Archive","INBOX","INBOX")),
            cache(a).put("rows",JSONArray(listOf(JSONObject().put("id",0).put("key",uid),JSONObject().put("id",1).put("key",uid)))),
            cache(a).also { it.getJSONArray("rows").getJSONObject(1).put("id","1") },
            cache(a).also { it.getJSONArray("rows").getJSONObject(1).put("key","imap:22:7") },
        )
        var calls=0
        for(wrong in wrongs) assertNull(UnifiedMailboxRoute.admit(route,{ listOf(record(a),record(b)) }) { calls++;wrong })
        assertEquals(wrongs.size,calls)
        assertNotNull(UnifiedMailboxRoute.remap(route,good))
    }

    @Test fun deferredReadAndHiddenTransferFindPageOwnerAfterIndexAndFolderReorder() {
        val old=page()
        val ref=checkNotNull(UnifiedMailboxRoute.row(old,0))
        val next=page(aIndex=9,bIndex=4,aFolder=1)
        assertEquals(9,UnifiedMailboxRoute.source(next,a)?.index)
        assertEquals("INBOX",UnifiedMailboxRoute.source(next,a)?.folderKey)
        assertEquals(0,UnifiedMailboxRoute.find(next,ref))
        assertFalse(UnifiedMailboxRoute.same(ref,checkNotNull(UnifiedMailboxRoute.row(next,1))))
        val stale=JSONObject(next.toString()).also { it.getJSONArray("rows").getJSONObject(0).put("accountIndex",4).put("folder",0) }
        assertNull(UnifiedMailboxRoute.find(stale,ref))
        // A stale copied row id can't refer to the current other account.
        assertNull(UnifiedMailboxRoute.row(next,old.getJSONArray("rows").getJSONObject(0)))
    }

    @Test fun sharedNamesAndSpecialFoldersMapToEachOwnersKeys() {
        val view = page(aIndex = 8, bIndex = 3, aFolder = 1)
        fun folder(name: String, key: String) = JSONObject().put("name", name).put("key", key)
        val sources = view.getJSONArray("accountCounts")
        sources.getJSONObject(0).put("folders", JSONArray(listOf(
            folder("Inbox", "INBOX"), folder("Archive", "b1"), folder("Junk", "b2"))))
        sources.getJSONObject(1).put("folders", JSONArray(listOf(
            folder("Archive", "a1"), folder("Inbox", "INBOX"), folder("Spam", "a2"))))
        val entries = view.getJSONArray("rows").objects()
        val options = MailDestinations(view, entries)
        assertEquals(mapOf(8 to "a1", 3 to "b1"), options.archive)
        assertEquals(mapOf(8 to "a2", 3 to "b2"), options.spam)
        assertEquals(listOf("Archive" to options.archive), options.common)
        sources.getJSONObject(0).getJSONArray("folders").put(folder("Archives", "b3"))
        assertNull(MailDestinations(view, entries).archive)
    }

    @Test fun mixedSelectionValidatesEveryOwnerBeforeHidingAndUndoesAsOne() {
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication())
        val records = MailModel::class.java.getDeclaredField("records").apply { isAccessible = true }
        val view = page(aIndex = 8, bIndex = 3, aFolder = 1)
        model.page.value = view
        model.busy.value = true
        val entries = view.getJSONArray("rows").objects()
        records.set(model, listOf(record(a)))
        assertNull(model.transfer(view, entries, "trash", null))
        assertTrue(model.hidden.value.isEmpty())
        records.set(model, listOf(record(b), record(a)))
        assertNull(model.transfer(view, entries, "move", mapOf(8 to "Archive")))
        assertNull(model.transfer(view, entries, "move", mapOf(8 to "Archive", 3 to "INBOX")))
        assertTrue(model.hidden.value.isEmpty())
        val undo = checkNotNull(model.transfer(view, entries, "move", mapOf(8 to "Archive", 3 to "Archive")))
        assertEquals(setOf(8 to uid, 3 to uid), model.hidden.value)
        assertNull(model.transfer(view, entries.takeLast(1), "trash", null))
        undo()
        assertTrue(model.hidden.value.isEmpty())
        val undoAgain = checkNotNull(model.transfer(view, entries, "trash", null))
        undo()
        assertEquals(setOf(8 to uid, 3 to uid), model.hidden.value)
        undoAgain()
        assertTrue(model.hidden.value.isEmpty())
        for (operation in listOf("read", "unread", "star", "unstar"))
            assertNotNull(model.transfer(view, entries, operation, null))
        assertNotNull(model.transfer(view, entries, "copy", mapOf(8 to "Archive", 3 to "Archive")))
        assertTrue(model.hidden.value.isEmpty())
    }

    @Test fun backRestoresMergedListImmediatelyAndCancelsLateOpening() {
        val held = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(1)
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { input ->
            when (input.optString("action")) {
                "cache" -> cache(b)
                "read" -> {
                    started.countDown()
                    try {
                        check(held.await(3, java.util.concurrent.TimeUnit.SECONDS))
                        cache(b).put("selected", input.getInt("id")).put("body", "Should stay closed")
                    } finally { finished.countDown() }
                }
                else -> error("Unexpected offline request")
            }
        }
        val origin = page()
        fun set(name: String, value: Any) = MailModel::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.set(model, value)
        set("records", listOf(record(a), record(b)))
        set("readerOrigin", origin)
        set("fromUnified", true)
        model.page.value = cache(a).put("selected", 1)
        model.reading = true
        model.busy.value = true
        try {
            model.openRow(origin, origin.getJSONArray("rows").getJSONObject(1))
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            model.leaveReader()
            assertSame(origin, model.page.value)
            assertFalse(model.reading)
            assertFalse(model.navigationWaiting)
            held.countDown()
            assertTrue(finished.await(2, java.util.concurrent.TimeUnit.SECONDS))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(model.reading)
            assertSame(origin, model.page.value)
            assertTrue(model.busy.value)
        } finally { held.countDown() }
        assertFalse(UnifiedMailboxRoute.ownersCurrent(origin, listOf(record(b))))
        assertFalse(UnifiedMailboxRoute.ownersCurrent(origin, listOf(record(a), record(b).put("pending", true))))
    }

    @Test fun delayedReaderCannotReplaceNextMessageAfterTrashOrUndo() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        var bound = a
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { request ->
            when (request.getString("action")) {
                "cache" -> {
                    bound = checkNotNull(UnifiedMailboxRoute.owner(request.getJSONObject("id")))
                    cache(bound)
                }
                "read" -> {
                    if (bound == a) {
                        entered.countDown()
                        check(gate.await(3,java.util.concurrent.TimeUnit.SECONDS))
                    }
                    cache(bound).put("selected", request.getInt("id")).put("body",bound.first)
                }
                else -> error("Not a cache preview")
            }
        }
        fun set(name: String, value: Any) = MailModel::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.set(model,value)
        set("records",listOf(record(a),record(b)))
        val origin = page()
        origin.getJSONArray("rows").put(row(2,0,key = "imap:11:8").put("sourceId",1))
        val order = origin.getJSONArray("rows").objects()
        set("fromUnified",true)
        set("readerOrigin",origin)
        val current = cache(a).put("selected",1)
        model.page.value = current
        model.reading = true
        model.busy.value = true
        try {
            model.openRow(origin,order[2])
            assertTrue(entered.await(2,java.util.concurrent.TimeUnit.SECONDS))
            val anchor = TransferReader(origin,order,checkNotNull(model.readerRow(order)))
            val undo = checkNotNull(model.transfer(current,listOf(current.getJSONArray("rows").getJSONObject(1)),
                "trash",null,keepReader = true))
            model.openRow(origin,checkNotNull(anchor.next(model.hiddenFor(origin))))
            undo()
            gate.countDown()
            val deadline = System.nanoTime() + 2_000_000_000
            while (model.page.value === current && System.nanoTime() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertSame(order[1], model.readerRow(order))
            assertEquals(b.first, model.page.value.getString("body"))
            assertTrue(model.hiddenFor(origin).isEmpty())
        } finally { gate.countDown() }
    }

    @Test fun rapidTrashInUnifiedReaderSkipsPendingRowsAcrossOwnersAndUndoRestoresOnlyItsRow() {
        var bound = a
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { input ->
            when (input.getString("action")) {
                "cache" -> {
                    bound = checkNotNull(UnifiedMailboxRoute.owner(input.getJSONObject("id")))
                    cache(bound)
                }
                "read" -> cache(bound).put("selected", input.getInt("id")).put("body", bound.first)
                else -> error("Unexpected navigation")
            }
        }
        fun set(name: String, value: Any) = MailModel::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.set(model,value)
        set("records", listOf(record(b), record(a)))
        val origin = page(8,3)
        origin.getJSONArray("rows").put(row(2,8,key = "imap:11:8").put("sourceId",1))
        val order = origin.getJSONArray("rows").objects()
        set("readerOrigin",origin)
        set("fromUnified", true)
        model.page.value = cache(a).put("selected",1)
        model.reading = true
        model.busy.value = true
        fun trashAndAdvance(expected: JSONObject): () -> Unit {
            val reader = model.page.value
            val row = reader.getJSONArray("rows").getJSONObject(reader.getInt("selected"))
            val anchor = TransferReader(origin,order,checkNotNull(model.readerRow(order)))
            val undo = checkNotNull(model.transfer(reader,listOf(row),"trash",null,keepReader = true))
            val next = checkNotNull(anchor.next(model.hiddenFor(origin)))
            assertSame(expected,next)
            model.openRow(origin, next)
            val deadline = System.nanoTime() + 2_000_000_000
            while (model.page.value === reader && System.nanoTime() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertSame(origin,model.listPage())
            assertSame(expected,model.readerRow(order))
            assertTrue(model.reading)
            return undo
        }
        val undoA = trashAndAdvance(order[1])
        assertEquals(b.first,model.page.value.getString("body"))
        assertEquals(setOf(8 to uid),model.hiddenFor(origin))
        val undoB = trashAndAdvance(order[2])
        assertEquals(a.first,model.page.value.getString("body"))
        assertEquals(setOf(8 to uid,3 to uid),model.hiddenFor(origin))
        val anchor = TransferReader(origin,order,order[2])
        assertNull(anchor.next(model.hiddenFor(origin) + (8 to "imap:11:8")))
        undoB()
        assertSame(order[1],anchor.next(model.hiddenFor(origin) + (8 to "imap:11:8")))
        assertEquals(setOf(8 to uid), model.hiddenFor(origin))
        undoA()
        assertTrue(model.hiddenFor(origin).isEmpty())
    }

    @Test fun onlySuccessfulRemovalStaysHiddenInTheOriginalUnifiedReaderOrder() {
        for (success in listOf(false,true)) {
            val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication())
            fun field(name: String) = MailModel::class.java.getDeclaredField(name).apply { isAccessible = true }
            val origin = page()
            field("records").set(model,listOf(record(a),record(b)))
            field("readerOrigin").set(model,origin)
            field("fromUnified").set(model,true)
            model.page.value = cache(a).put("selected",1)
            model.reading = true
            model.busy.value = true
            val old = model.page.value
            val undo = checkNotNull(model.transfer(old,listOf(old.getJSONArray("rows").getJSONObject(1)),
                "trash",null,keepReader = true))
            val queued = (field("transfers").get(model) as Collection<*>).single()
            field("runningTransfer").set(model,queued)
            model.page.value = cache(b).put("selected",1)
            val response = cache(a).put("live",true).put("cached",false).put("rows",JSONArray())
            if (!success) response.put("error","Transfer failed")
            MailModel::class.java.getDeclaredMethod("confirmRemoval",JSONObject::class.java)
                .apply { isAccessible = true }.invoke(model,response)
            val finish = MailModel::class.java.getDeclaredMethod("finishOperation",Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            finish.invoke(model,false)
            assertEquals(if (success) setOf(0 to uid) else emptySet(), model.hiddenFor(origin))
            assertTrue(model.hiddenFor(model.page.value).isEmpty())
            model.reading = false
            finish.invoke(model,false)
            assertTrue(model.hiddenFor(origin).isEmpty())
            undo()
        }
    }

    @Test fun adjacentPeekValidatesOfflineIdentityAcrossAccountsAndIgnoresLateResults() = runBlocking {
        var calls = 0
        var transform: (JSONObject) -> Unit = {}
        val ui = Thread.currentThread()
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { request ->
            calls++
            assertNotSame(ui, Thread.currentThread())
            assertEquals("cache-peek", request.getString("action"))
            assertFalse(request.toString().contains("syntheticMarker"))
            assertEquals("INBOX", request.getString("folderKey"))
            val owner = request.getJSONObject("owner")
            JSONObject().put("key", request.getString("key")).put("owner", owner)
                .put("number", request.getInt("number")).put("folderKey", "INBOX")
                .put("body",owner.getString("host")).put("files",JSONArray()).apply { transform(this) }
        }
        fun set(name: String, value: Any) = MailModel::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.set(model, value)
        set("records", listOf(record(b), record(a)))
        val reader = cache(a).put("selected", 1).put("number", 7)
        val adjacent = reader.getJSONArray("rows").getJSONObject(0).put("read", false)
        model.page.value = reader
        model.reading = true
        assertNull(model.peekMessage(JSONObject(adjacent.toString())))
        assertEquals(0, calls)
        transform = { assertEquals(7, it.getInt("number")) }
        val text = checkNotNull(model.peekMessage(adjacent))
        assertEquals(a.first, text.getString("body"))
        assertEquals(1,text.length())
        assertFalse(adjacent.getBoolean("read"))
        val origin = page()
        set("fromUnified", true)
        set("readerOrigin", origin)
        val other = origin.getJSONArray("rows").getJSONObject(1)
        transform = { assertEquals(1, it.getInt("number")) }
        assertEquals(b.first, model.peekMessage(other)?.getString("body"))
        for ((key,value) in mapOf("owner" to owner(a), "key" to "imap:12:7", "number" to 3, "folderKey" to "Archive")) {
            transform = { it.put(key,value) }
            assertNull(model.peekMessage(other))
        }
        transform = { model.reading = false; model.reading = true }
        assertNull(model.peekMessage(other))
        assertSame(reader, model.page.value)
        assertSame(origin, model.listPage())
        assertEquals(1, reader.getInt("selected"))
        assertFalse(model.busy.value)
    }

    @Test fun startupUsesOnlyLocalAccountIdentitiesAndCannotReplaceReader() = runBlocking {
        var request: JSONObject? = null
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { input ->
            request = input
            page()
        }
        model.busy.value = true
        val local = listOf(record(a), record(b))
        assertTrue(model.restoreCachedInbox(local))
        assertTrue(model.page.value.getBoolean("unified"))
        assertEquals(2, model.accounts.value.size)
        assertEquals("unified", request?.getString("action"))
        assertFalse(request.toString().contains("syntheticMarker"))
        val reader = cache(b).put("selected", 1)
        model.page.value = reader
        model.reading = true
        assertFalse(model.restoreCachedInbox(local))
        assertSame(reader, model.page.value)
    }

    @Test fun stalledWorkerDoesNotBlockCacheSwitchReadTrashUndoOrUnified() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        MailEngine.worker.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
            entered.countDown()
            gate.await(10, java.util.concurrent.TimeUnit.SECONDS)
        })
        try {
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { request ->
                when (request.getString("action")) {
                    "cache" -> cache(checkNotNull(UnifiedMailboxRoute.owner(request.getJSONObject("id"))))
                    "read" -> cache(b).put("selected", request.getInt("id")).put("body", "Local body")
                    "unified" -> unifiedFolder(request.getString("unifiedFolder"))
                    else -> error("Network action on local thread")
                }
            }
            MailModel::class.java.getDeclaredField("records").apply { isAccessible = true }
                .set(model, listOf(record(a), record(b)))
            model.page.value = cache(a)
            // An unowned lease exercises the real finalization queue without
            // ever allowing the synthetic worker to invoke native mail.
            val lease = java.util.concurrent.atomic.AtomicReference<NativeMailboxEpoch.Lease?>()
            MailModel::class.java.getDeclaredMethod("finishRead", lease.javaClass)
                .apply { isAccessible = true }.invoke(model, lease)
            assertFalse(model.busy.value)
            fun awaitPage(predicate: (JSONObject) -> Boolean) {
                val deadline = System.nanoTime() + 2_000_000_000
                while (!predicate(model.page.value) && System.nanoTime() < deadline) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    Thread.sleep(5)
                }
                assertTrue(predicate(model.page.value))
                assertEquals(1L, gate.count)
            }
            model.signIn(1)
            awaitPage { UnifiedMailboxRoute.snapshotOwner(it) == b }
            assertEquals(b.first, model.activeHost)
            assertFalse(model.busy.value)
            model.busy.value = true
            model.send("read", 1)
            awaitPage { it.optString("body") == "Local body" }
            assertTrue(model.reading)
            val shown = model.page.value
            MailModel::class.java.getDeclaredMethod("publishPage", JSONObject::class.java)
                .apply { isAccessible = true }.invoke(model, cache(a))
            assertSame(shown, model.page.value)
            val undo = checkNotNull(model.transfer(shown, listOf(shown.getJSONArray("rows").getJSONObject(1)), "trash", null))
            assertEquals(setOf(-1 to uid), model.hidden.value)
            model.unified()
            awaitPage { it.optBoolean("unified") }
            assertEquals(setOf(1 to uid), model.hidden.value)
            val inbox = model.page.value
            model.unifiedFolder(inbox, 1)
            awaitPage { it.optString("unifiedFolder") == "archive" }
            assertTrue(model.hidden.value.isEmpty()) // Same account and UID, different folder.
            model.unifiedFolder(model.page.value, 0)
            awaitPage { it.optString("unifiedFolder") == "inbox" }
            assertEquals(setOf(1 to uid), model.hidden.value)
            undo()
            assertTrue(model.hidden.value.isEmpty())
            assertTrue(model.events.tryReceive().isFailure)
        } finally { gate.countDown() }
    }

    @Test fun refreshDuringWorkCoalescesAndDoesNotCrossFolderBoundaries() {
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication())
        fun finish() = model.javaClass.getDeclaredMethod("finishOperation", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(model, true)
        assertFalse(MailEngine.available)
        model.page.value = cache(a).put("number", 1)
        model.busy.value = true
        repeat(5) { model.requestRefresh() }
        assertTrue(model.events.tryReceive().isFailure)
        model.page.value = cache(a).put("number", 1)
        finish()
        // Each actual dispatch in this isolated app reports one missing library.
        assertEquals("Mail engine unavailable", model.events.tryReceive().getOrNull()?.optString("error"))
        assertTrue(model.events.tryReceive().isFailure)
        model.busy.value = true
        model.requestRefresh()
        model.page.value = cache(a, 0).put("number", 1)
        finish()
        assertTrue(model.events.tryReceive().isFailure)
    }

    @Test fun cachedAccountNavigationRequestsExactProviderFolderDuringSync() {
        val model = MailModel(org.robolectric.RuntimeEnvironment.getApplication()) { request ->
            check(request.getJSONObject("changes").getString("folderKey") == "Archive")
            cache(a, 0)
        }
        MailModel::class.java.getDeclaredField("records").apply { isAccessible = true }.set(model, listOf(record(a)))
        model.page.value = cache(a)
        model.busy.value = true
        model.send("folder", 0)
        val deadline = System.nanoTime() + 2_000_000_000
        while (model.page.value.optInt("folder") != 0 && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("Archive", UnifiedMailboxRoute.folderKey(model.page.value))
        assertTrue(model.busy.value)
        assertFalse(model.reading)
    }

    @Test fun detachedBodyDecodeReleasesCacheWorkerAndHonorsCancellation() = runBlocking {
        val worker = CachedMailNavigation.dispatcher
        val decoding = java.util.concurrent.CountDownLatch(1)
        val proceed = java.util.concurrent.CountDownLatch(1)
        val payloads = arrayOfNulls<ByteArray>(3).apply { this[1] = ByteArray(64 * 1024) }
        val slow = async(worker) {
            val native = Thread.currentThread()
            CachedMailNavigation.afterRead(payloads) {
                decoding.countDown()
                assertNotSame(native, Thread.currentThread())
                check(proceed.await(5, java.util.concurrent.TimeUnit.SECONDS))
                payloads[1]!!.decodeToString()
            }
        }
        try {
            assertTrue(decoding.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val next = async(worker) {
                val native = Thread.currentThread()
                CachedMailNavigation.afterRead(arrayOfNulls(3)) { assertSame(native, Thread.currentThread()) }
                "ready"
            }
            assertEquals("ready", withTimeout(2000) { next.await() })
            slow.cancel()
        } finally { proceed.countDown() }
        slow.join()
        assertTrue(slow.isCancelled)
    }

    @Test fun supersededNativeReadDoesNotStartDecoding() = runBlocking {
        val decoded = java.util.concurrent.atomic.AtomicBoolean(false)
        val job = async(CachedMailNavigation.dispatcher) {
            coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            CachedMailNavigation.afterRead(arrayOfNulls(3)) { decoded.set(true) }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(decoded.get())
    }

    @Test fun cachedEnvelopeAloneCannotReplaceThePendingReader() = runBlocking {
        val target = checkNotNull(CachedMailNavigation.reader(page(), 0))
        suspend fun read(change: JSONObject.() -> Unit) = target.open("/fixture", JSONArray(), true) { request ->
            if (request.getString("action") == "cache") cache(a)
            else cache(a).put("selected", request.getInt("id")).apply(change)
        }
        assertNull(read { })
        assertNull(read { put("body", JSONObject.NULL) })
        assertNull(read { put("body", "").put("error", "Not cached. Refresh to reconnect.") })
        assertEquals("", read { put("body", "") }?.getString("body"))
        assertEquals("<p>Only HTML</p>", read { put("rich", "<p>Only HTML</p>") }?.getString("rich"))
    }

    @Test fun cachedReaderRefusesWrongOwnerOrWrongSelectedMessage() = runBlocking {
        val target = checkNotNull(CachedMailNavigation.reader(page(), 0))
        assertNull(target.open("/fixture", JSONArray(), true) { cache(b) })
        assertNull(target.open("/fixture", JSONArray(), true) { cache(a).put("selected", 0) })
        val result = target.open("/fixture", JSONArray(), true) { request ->
            if (request.getString("action") == "cache") cache(a)
            else cache(a).put("selected", request.getInt("id")).put("body", "")
        }
        assertEquals(1, result?.optInt("selected"))
    }

    @Test fun batchCannotCrossAccountOrUseUnknownOrSameDestination() {
        val p=page()
        assertNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf(0,1)),JSONArray(listOf(uid,uid)),1))
        assertNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf(0)),JSONArray(listOf("imap:11:999")),1))
        assertNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf("0")),JSONArray(listOf(uid)),1))
        assertNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf(0)),JSONArray(listOf(uid)),0))
        assertNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf(0)),JSONArray(listOf(uid)),99))
        val route=checkNotNull(UnifiedMailboxRoute.batch(p,JSONArray(listOf(0)),JSONArray(listOf(uid)),1))
        assertNull(UnifiedMailboxRoute.remap(route,cache(a).put("folders",folders("Other","INBOX"))))
    }

    @Test fun malformedOrAmbiguousPageSourceAndRecordFailClosed() {
        val duplicateIndex=page().also { it.getJSONArray("accountCounts").getJSONObject(0).put("index",0) }
        val duplicateOwner=page().also { it.getJSONArray("accountCounts").getJSONObject(0).put("owner",owner(a)) }
        val wrongFolder=page().also { it.getJSONArray("rows").getJSONObject(0).put("folder",1) }
        val duplicateRow=page().also { it.getJSONArray("rows").put(row(2,0)) }
        val malformedIndex=page().also { it.getJSONArray("rows").getJSONObject(0).put("accountIndex","0") }
        for(p in listOf(duplicateIndex,duplicateOwner,wrongFolder,duplicateRow,malformedIndex)) assertNull(UnifiedMailboxRoute.row(p,0))
        val missingInbox=page().also { it.getJSONArray("accountCounts").getJSONObject(1).remove("folders") }
        assertNotNull(UnifiedMailboxRoute.sourceMetadata(missingInbox,0))
        assertNull(UnifiedMailboxRoute.source(missingInbox,0))
    }
}
