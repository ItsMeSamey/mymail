package app.smallthingz.bettermail

import kotlinx.coroutines.runBlocking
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
    private fun capture(page:JSONObject=page(),dest:Int?=null) =
        checkNotNull(UnifiedMailboxRoute.capture(page,listOf(page.getJSONArray("rows").getJSONObject(0)),dest))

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
                    "unified" -> page()
                    else -> error("Network action on local thread")
                }
            }
            MailModel::class.java.getDeclaredField("records").apply { isAccessible = true }
                .set(model, listOf(record(a), record(b)))
            model.busy.value = true
            model.page.value = cache(a)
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
            undo()
            assertTrue(model.hidden.value.isEmpty())
            assertTrue(model.events.tryReceive().isFailure)
        } finally { gate.countDown() }
    }

    @Test fun cachedReaderRefusesWrongOwnerOrWrongSelectedMessage() = runBlocking {
        val target = checkNotNull(CachedMailNavigation.reader(page(), 0))
        assertNull(target.open("/fixture", JSONArray(), true) { cache(b) })
        assertNull(target.open("/fixture", JSONArray(), true) { cache(a).put("selected", 0) })
        val result = target.open("/fixture", JSONArray(), true) { request ->
            if (request.getString("action") == "cache") cache(a)
            else cache(a).put("selected", request.getInt("id"))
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
