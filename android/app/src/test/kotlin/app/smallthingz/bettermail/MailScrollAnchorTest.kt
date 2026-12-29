package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import smallthingz.ui.R as MailUi
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTopBarAction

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
        assertTrue(inlineAction(MailUi.id.select_all).accessibilityAction.performClick())
        draw()
        val selection = list.adapter.javaClass.getDeclaredField("selection").apply { isAccessible = true }
            .get(list.adapter) as Set<*>
        assertEquals(setOf(0, 1, 2), selection)
        val menu = owner.toolbar.menu
        val commands = (0 until menu.size()).map(menu::getItem).filter { it.isVisible }
        assertEquals(setOf("Mark unread", "Trash", "Move to", "Copy to", "Archive", "Move to spam",
            "Star", "Select all", "Select account messages"), commands.map { it.title.toString() }.toSet())
        commands.forEach {
            assertNotNull(it.title.toString(), it.icon)
            inlineAction(it.itemId)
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
    private fun mounted(focused: Boolean = false, test:(MainActivity)->Unit) {
        RuntimeEnvironment.getApplication().getSharedPreferences("appearance",0).edit().clear().commit()
        val set=ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType).apply{isAccessible=true}
        val get=ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply{isAccessible=true}
        val old=get.invoke(null) as Float; set.invoke(null,0f)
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
    private fun layout(owner: MainActivity, width: Int = 360) {
        val root = owner.window.decorView
        settle()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 640)
        settle()
    }
    private fun settle()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
    private fun views(v:View):Sequence<View> = sequence{yield(v);if(v is ViewGroup)for(i in 0 until v.childCount)yieldAll(views(v.getChildAt(i)))}
}
