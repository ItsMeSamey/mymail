package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.database.DataSetObserver
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import android.view.InputDevice
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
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
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.email.NativeMessageItemView
import java.time.Duration

/** Real mounted app/native views with synthetic engine-unavailable data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class MailPresentationLifecycleTest {
    @Test fun defaultAndSameEffectivePreferencesAreNotWritten() = mounted { owner ->
        val prefs = owner.mailSettings
        val stored = owner.getSharedPreferences("appearance", 0)
        assertFalse(stored.contains("preview")); assertFalse(stored.contains("font"))
        prefs.set("font", 100)
        prefs.set("left", prefs.left); prefs.set("right", prefs.right)
        assertFalse("same effective default", stored.contains("preview"))
        assertFalse(stored.contains("font")); assertFalse(stored.contains("left")); assertFalse(stored.contains("right"))
        prefs.set("lines", 2)
        assertFalse(stored.contains("lines"))
        stored.edit().putBoolean("preview", false).putInt("lines", 0).apply()
        assertEquals(0, prefs.previewLines)
    }

    @Test fun accountRowsOpenManualServerFormsWithoutPrefillingPasswords() = mounted { owner ->
        val host = "imap.example.invalid"
        val user = "fixture@example.invalid"
        val account = JSONObject().put("host", host).put("user", user)
            .put("smtp", JSONObject().put("host", "smtp.example.invalid").put("user", user))
        owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }.set(owner.model, listOf(account))
        owner.model.settingsIndex = 0
        MailAccountPreferences(owner, host, user).apply { refreshMinutes = 15; setProfile(initials = "AB") }
        for ((title, server) in listOf("Incoming server" to host, "Outgoing server" to "smtp.example.invalid")) {
            owner.serverSettings(); layout(owner)
            val rows = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
                .filter { it.isShown }.associateBy { it.titleView.text.toString() }
            assertEquals("15 minutes", rows.getValue("Auto-refresh").valueView.text.toString())
            assertTrue(views(rows.getValue("Profile picture")).filterIsInstance<TextView>().any { it.text.toString() == "AB" })
            assertTrue(rows.getValue(title).performClick()); layout(owner)
            val fields = views(owner.window.decorView).filterIsInstance<android.widget.EditText>().filter { it.isShown }.toList()
            assertEquals(server, fields[fields.size - 3].text.toString())
            assertEquals(user, fields[fields.size - 2].text.toString())
            assertTrue(fields.last().text.isEmpty())
        }
        account.put("refresh", JSONObject.NULL)
        owner.model.busy.value = true
        owner.serverSettings(); layout(owner)
        val rows = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .filter { it.isShown }.associateBy { it.titleView.text.toString() }
        for (title in listOf("Incoming server", "Outgoing server")) {
            assertTrue(rows.getValue(title).performClick()); settle()
            val prompt = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(prompt.isShowing)
            prompt.dismiss(); settle()
        }
    }

    @Test fun recoveryOpensFromAccountSettingsWithoutADuplicateToolbarAction() = mounted { owner ->
        val account = JSONObject().put("host", "fixture.invalid").put("user", "one@fixture.invalid")
        owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }.set(owner.model, listOf(account))
        owner.model.settingsIndex = 0
        owner.model.page.value = page().put("draftOwner", account)
        layout(owner)
        val menu = owner.toolbar.menu
        val titles = (0 until menu.size()).map { menu.getItem(it).title.toString() }
        assertTrue("Settings" in titles)
        assertFalse("Local drafts" in titles || "Recover drafts" in titles)
        // Keep the synthetic worker busy so this test never opens native files.
        owner.model.busy.value = true
        owner.serverSettings()
        layout(owner)
        val recovery = views(owner.window.decorView).filterIsInstance<NativeSettingsRow>()
            .single { it.isShown && it.titleView.text.toString() == "Recover drafts" }
        assertTrue(recovery.performClick())
        layout(owner)
        assertEquals("local-drafts", owner.model.route)
        assertTrue(views(owner.window.decorView).filterIsInstance<ScrollView>()
            .any { it.isShown && it.accessibilityPaneTitle == "Recover drafts" })
    }

    @Test fun actualSettingsNetNoOpRetainsAdapterReaderAndRowAnchor() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        list.setSelectionFromTop(10,-8); layout(owner)
        val anchor=list.firstVisiblePosition; val top=list.getChildAt(0).top
        assertTrue(anchor>0)
        var notifications=0
        val observer=object:DataSetObserver(){override fun onChanged(){notifications++}}
        adapter.registerDataSetObserver(observer)
        try {
            owner.settings(); layout(owner)
            val settings = views(owner.window.decorView).filterIsInstance<ScrollView>()
                .single { it.isShown && it.accessibilityPaneTitle == "Settings" }
            val rows = views(settings).filterIsInstance<NativeSettingsRow>().filter { it.isShown }.toList()
            val titles = rows.map { it.titleView.text.toString() }
            assertFalse("Show message preview" in titles)
            assertEquals(listOf("Message text size", "Message list", "Show senders as", "Swipe left", "Swipe right", "Connections", "Storage", "Backup"), titles)
            assertTrue(rows.all { it.parent === rows.first().parent })
            assertEquals(listOf("100%", "2 lines", "Names", "Move to Trash", "Select"), rows.take(5).map { it.valueView.text.toString() })
            owner.mailbox(); layout(owner)
            assertSame(adapter,list.adapter)
            assertSame("unrelated settings do not destroy renderer owner",reader,field<MessageReader?>(owner,"web"))
            assertEquals(anchor,list.firstVisiblePosition); assertEquals(top,list.getChildAt(0).top)
            assertEquals(0,notifications)
        } finally { adapter.unregisterDataSetObserver(observer) }
    }

    @Test fun previewIsASeparateThirdLineOnlyWhenEnabled() = mounted { owner ->
        val (list, _) = mailboxWithRetainedReader(owner)
        val before = list.getChildAt(0)
        val ids = smallthingz.ui.R.id.message_list_preview
        assertNull(before.findViewById<View>(ids))
        owner.settings(); layout(owner)
        owner.mailSettings.set("lines", 3)
        owner.mailbox(); layout(owner)
        val after = list.getChildAt(0)
        val subject = after.findViewById<TextView>(smallthingz.ui.R.id.message_list_second_line)
        assertEquals("Subject 0", subject.text.toString())
        assertEquals("Synthetic preview 0", after.findViewById<TextView>(ids).text.toString())
        assertTrue(after.height > before.height)
    }

    @Test fun actualSwipeChangeRebindsRecipeWithoutLosingSelectionOrScroll() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        list.setSelectionFromTop(10,-8); layout(owner)
        val selected=list.getChildAt(0) as NativeMessageItemView
        assertTrue(selected.performLongClick()); layout(owner)
        val selection=field<MutableSet<Int>>(field<Any>(owner,"rows"),"selection")
        assertEquals(1,selection.size); val selectedId=selection.single()
        val anchor=list.firstVisiblePosition; val top=list.getChildAt(0).top
        assertTrue(anchor>0)
        val before=list.getChildAt(0) as NativeMessageItemView
        assertFalse(field<Boolean>(before,"previewLinesEnabled"))
        owner.settings(); layout(owner)
        owner.mailSettings.set("right", 3)
        owner.mailbox(); layout(owner)
        assertSame(adapter,list.adapter)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        assertEquals(setOf(selectedId),selection)
        assertEquals(anchor,list.firstVisiblePosition); assertEquals(top,list.getChildAt(0).top)
        val after=list.getChildAt(0) as NativeMessageItemView
        assertFalse(field<Boolean>(after,"previewLinesEnabled")); assertNotSame(before,after)
        // A gesture-only change must invalidate the old row callback recipe,
        // while retaining the visible reader and the same list owner.
        val previous=snapshot(owner)
        owner.mailSettings.set("left",2)
        applyActualPresentation(owner,previous,snapshot(owner)); layout(owner)
        val gestureRow=list.getChildAt(0) as NativeMessageItemView
        assertNotSame(after,gestureRow)
        assertSame(reader,field<MessageReader?>(owner,"web")); assertSame(adapter,list.adapter)
        assertEquals(anchor,list.firstVisiblePosition);assertEquals(top,list.getChildAt(0).top)
        assertEquals(setOf(selectedId),selection)
        // Resizing the same mounted viewport keeps the owner/anchor and the
        // newly bound native swipe callback acts on the actual selected row.
        layout(owner,320,520)
        assertSame(adapter,list.adapter);assertSame(reader,field<MessageReader?>(owner,"web"))
        assertEquals(anchor,list.firstVisiblePosition)
        // The native ListView independently normalizes -8 to 0 on this
        // actual viewport resize (also verified without settings changes).
        assertEquals(0,list.getChildAt(0).top)
        val active=list.getChildAt(0) as NativeMessageItemView
        assertTrue(active.width>160)
        val x=active.width/2f;val y=active.height/2f;val start=SystemClock.uptimeMillis()
        fun touch(action:Int,position:Float,delay:Long){
            val event=MotionEvent.obtain(start,start+delay,action,position,y,0)
            try{event.source=InputDevice.SOURCE_TOUCHSCREEN;active.dispatchTouchEvent(event)}finally{event.recycle()}
        }
        touch(MotionEvent.ACTION_DOWN,x,0);touch(MotionEvent.ACTION_MOVE,x-75f,30)
        assertTrue("real native swipe started",active.translationX<0f)
        touch(MotionEvent.ACTION_UP,x-75f,60);layout(owner,320,520)
        assertTrue("new left-swipe selection callback",selection.isEmpty())
    }

    @Test fun actualFontOwnerUpdateKeepsNativeTextAndHtmlDocument() = mounted { owner ->
        val (list,reader)=mailboxWithRetainedReader(owner)
        val adapter=list.adapter
        val plainPage=page(reading=true)
        owner.model.reading=true; owner.model.page.value=plainPage; layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        val text=field<TextView>(reader,"text"); val plain=field<ScrollView>(reader,"plain")
        assertTrue(text.text.toString().contains("Synthetic body 1")); plain.scrollTo(0,90)
        val beforeText=text.text; val initialSize=text.textSize
        val previous=snapshot(owner)
        owner.mailSettings.set("font",125)
        applyActualPresentation(owner,previous,snapshot(owner)); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web")); assertSame(adapter,list.adapter)
        assertSame(text,field<TextView>(reader,"text")); assertSame(beforeText,text.text)
        assertEquals(initialSize*1.25f,text.textSize,.1f); assertTrue(plain.scrollY>0)
        val rich=page(reading=true,rich=true)
        owner.model.page.value=rich; layout(owner)
        val deadline=System.nanoTime()+3_000_000_000L
        var web:WebView?=null
        while(System.nanoTime()<deadline){
            settle(); layout(owner)
            web=views(reader).filterIsInstance<WebView>().firstOrNull()
            if(web!=null && field<Any?>(reader,"document")!=null)break
            Thread.sleep(15)
        }
        val browser=requireNotNull(web)
        assertEquals(125,browser.settings.textZoom)
        val payload=requireNotNull(field<Any?>(reader,"payload")); val document=requireNotNull(field<Any?>(reader,"document"))
        val epoch=field<Long>(reader,"viewEpoch"); val oldUrl=shadowOf(browser).lastLoadedUrl
        val committed=field<Any?>(reader,"committedDocument");val client=browser.webViewClient
        assertNotNull(oldUrl);assertTrue(browser.settings.blockNetworkLoads)
        assertFalse(browser.settings.javaScriptEnabled);assertFalse(browser.settings.allowFileAccess);assertFalse(browser.settings.allowContentAccess)
        val beforeRich=snapshot(owner)
        owner.mailSettings.set("font",140)
        applyActualPresentation(owner,beforeRich,snapshot(owner)); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        assertSame(browser,views(reader).filterIsInstance<WebView>().single())
        assertEquals(140,browser.settings.textZoom)
        assertSame(payload,field<Any?>(reader,"payload")); assertSame(document,field<Any?>(reader,"document"))
        assertEquals(epoch,field<Long>(reader,"viewEpoch")); assertEquals(oldUrl,shadowOf(browser).lastLoadedUrl)
        assertSame(committed,field<Any?>(reader,"committedDocument"));assertSame(client,browser.webViewClient)
        assertTrue(browser.settings.blockNetworkLoads);assertFalse(browser.settings.javaScriptEnabled)
        assertFalse(browser.settings.allowFileAccess);assertFalse(browser.settings.allowContentAccess)
        val unchanged=snapshot(owner);applyActualPresentation(owner,unchanged,unchanged);layout(owner)
        assertSame(document,field<Any?>(reader,"document"));assertEquals(oldUrl,shadowOf(browser).lastLoadedUrl)
    }

    // For the direct font/gesture branch exercise the actual old/new owner
    // methods called by Settings cleanup, not a fake renderer or callback.
    private fun snapshot(owner:MainActivity):Any? = owner.mailSettings.javaClass.methods
        .singleOrNull{it.name=="presentation" && it.parameterCount==0}?.invoke(owner.mailSettings)
    private fun applyActualPresentation(owner:MainActivity,previous:Any?,next:Any?) {
        val method=owner.javaClass.declaredMethods.singleOrNull{it.name.startsWith("applyPresentationSettings") && it.parameterCount==2}
        if(method!=null)method.apply{isAccessible=true}.invoke(owner,previous,next)
        else owner.javaClass.declaredMethods.single{it.name.startsWith("resetAppearance") && it.parameterCount==0}.apply{isAccessible=true}.invoke(owner)
    }
    private fun mailboxWithRetainedReader(owner:MainActivity):Pair<ListView,MessageReader> {
        owner.model.reading=true; owner.model.page.value=page(reading=true); layout(owner)
        val reader=requireNotNull(field<MessageReader?>(owner,"web"))
        assertTrue(field<TextView>(reader,"text").text.toString().contains("Synthetic body 1"))
        owner.model.reading=false; owner.model.page.value=page(); layout(owner)
        assertSame(reader,field<MessageReader?>(owner,"web"))
        val list=views(owner.window.decorView).filterIsInstance<ListView>().single{it.isShown}
        assertTrue(list.isAttachedToWindow && list.childCount>0 && list.adapter.count==40)
        return list to reader
    }
    private fun page(reading:Boolean=false,rich:Boolean=false):JSONObject {
        val rows=JSONArray()
        repeat(40){i-> rows.put(JSONObject().put("id",i).put("key","fixture:$i").put("subject","Subject $i")
            .put("sender","Synthetic sender").put("address","fixture@example.invalid").put("preview","Synthetic preview $i").put("read",true)) }
        return JSONObject().put("folder",0).put("folders",JSONArray().put(JSONObject().put("id",0).put("key","INBOX").put("name","Inbox")))
            .put("rows",rows).apply{if(reading){put("selected",0);put("body","Header\n\n"+(1..120).joinToString("\n"){"Synthetic body $it"})
                if(rich)put("rich","<p>Header</p><p>Safe reconstructed <a href=\"https://example.invalid\">link</a></p>")}}
    }
    private fun mounted(test:(MainActivity)->Unit) {
        RuntimeEnvironment.getApplication().getSharedPreferences("appearance",0).edit().clear().commit()
        val set=ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType).apply{isAccessible=true}
        val get=ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply{isAccessible=true}
        val old=get.invoke(null) as Float;set.invoke(null,0f)
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try { val owner=controller.get();assertFalse(MailEngine.available);assertTrue(owner.model.accounts.value.isEmpty());layout(owner);test(owner) }
        finally { controller.pause().stop().destroy();set.invoke(null,old) }
    }
    private fun layout(owner:MainActivity,width:Int=360,height:Int=640) {
        val root=owner.window.decorView;settle()
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
        root.layout(0,0,width,height);settle()
    }
    private fun settle()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
    private fun views(view:View):Sequence<View> = sequence{yield(view);if(view is ViewGroup)for(i in 0 until view.childCount)yieldAll(views(view.getChildAt(i)))}
    @Suppress("UNCHECKED_CAST") private fun <T> field(owner:Any,name:String):T=owner.javaClass.getDeclaredField(name).apply{isAccessible=true}.get(owner) as T
}
