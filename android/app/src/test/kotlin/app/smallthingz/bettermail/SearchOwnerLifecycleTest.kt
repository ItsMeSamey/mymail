package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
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
import smallthingz.ui.email.NativeSearchView
import smallthingz.ui.email.NativeMessageItemView
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h640dp-mdpi")
class SearchOwnerLifecycleTest {
    @Test fun expandedSearchSurvivesSamePageAndAdmittedRefreshButRetiresOwnerChanges() {
        RuntimeEnvironment.getApplication().getSharedPreferences("appearance",0).edit().clear().commit()
        val set=ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType).apply{isAccessible=true}
        val get=ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply{isAccessible=true}
        val old=get.invoke(null) as Float;set.invoke(null,0f)
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner=controller.get();assertFalse(MailEngine.available);assertTrue(owner.model.accounts.value.isEmpty())
            val live=page("synthetic","INBOX",listOf("Other","Needle only","Third"))
            owner.model.page.value=live;layout(owner)
            val list=views(owner.window.decorView).filterIsInstance<ListView>().single{it.isShown}
            assertEquals(3,list.adapter.count)
            val item=requireNotNull(owner.toolbar.menu.findItem(99))
            assertTrue(item.expandActionView());layout(owner)
            val search=item.actionView as NativeSearchView
            assertTrue(owner.model.searching);assertFalse(search.isIconified)
            search.setQuery("Needle",false);layout(owner)
            assertEquals("Needle",owner.model.filter);assertEquals(1,list.adapter.count)
            val initialFocus=search.hasFocus()
            val oldSort=menuItem(owner,"Sort this page")
            owner.model.busy.value=true;layout(owner)
            assertSame(item,owner.toolbar.menu.findItem(99));assertEquals("Needle",search.query.toString())
            owner.model.busy.value=false;layout(owner)
            val replacement=owner.toolbar.menu.findItem(99)
            println("SEARCH_REBUILD sameItem=${replacement===item} expanded=${replacement?.isActionViewExpanded} searchFlag=${owner.model.searching} iconified=${search.isIconified} filter=${owner.model.filter} query=${search.query} count=${list.adapter.count} focus=$initialFocus/${search.hasFocus()}")
            assertSame(live,owner.model.page.value)
            assertSame("same-page operation completion retains real expanded search",item,replacement)
            assertTrue(owner.model.searching);assertTrue(item.isActionViewExpanded)
            assertFalse(search.isIconified);assertEquals("Needle",owner.model.filter);assertEquals("Needle",search.query.toString());assertEquals(1,list.adapter.count)
            assertNotSame("page-bound actions are rebuilt",oldSort,menuItem(owner,"Sort this page"))
            owner.model.busy.value=true;layout(owner);owner.model.busy.value=false;layout(owner)
            val render=owner.javaClass.getDeclaredMethod("render").apply{isAccessible=true}
            render.invoke(owner);layout(owner)
            assertSame(item,owner.toolbar.menu.findItem(99));assertEquals("Needle",search.query.toString());assertEquals(1,list.adapter.count)

            // Use the actual host receipt producer and actual scope extraction
            // for a synthetic successful same-owner refresh, not an injected
            // true admission predicate or a user mailbox/network operation.
            val refreshed=page("synthetic","INBOX",listOf("Needle changed","Needle second","Third"))
            val scope=owner.model.javaClass.getDeclaredMethod("scope",JSONObject::class.java).apply{isAccessible=true}
            val before=scope.invoke(owner.model,live) as MailNavigationScope
            val after=scope.invoke(owner.model,refreshed) as MailNavigationScope
            assertTrue(before.samePage(after))
            @Suppress("UNCHECKED_CAST") val receipt=owner.model.javaClass.getDeclaredField("refreshSelection").apply{isAccessible=true}.get(owner.model) as MailRefreshSelectionReceipt<JSONObject>
            receipt.record(true,true,true,live,refreshed,owner.model.page.value,before,after)
            val preRefreshSort=menuItem(owner,"Sort this page")
            owner.model.page.value=refreshed;layout(owner)
            assertSame(live,owner.model.refreshSelectionOrigin(refreshed))
            assertSame(item,owner.toolbar.menu.findItem(99));assertSame(search,item.actionView)
            assertTrue(item.isActionViewExpanded);assertTrue(owner.model.searching);assertFalse(search.isIconified)
            assertEquals("Needle",owner.model.filter);assertEquals("Needle",search.query.toString());assertEquals(2,list.adapter.count)
            assertNotSame(preRefreshSort,menuItem(owner,"Sort this page"))
            // The old sort receipt is no longer in the real authoritative menu.
            assertNotSame(preRefreshSort,owner.toolbar.menu.findItem(preRefreshSort.itemId))

            // A different owner/folder without the exact host refresh receipt
            // retires the real item, its query and the local filter normally.
            val hiddenField=androidx.appcompat.widget.Toolbar::class.java.getDeclaredField("mHiddenViews").apply{isAccessible=true}
            @Suppress("UNCHECKED_CAST") val hidden=hiddenField.get(owner.toolbar) as List<View>
            println("HIDDEN_BEFORE_COLLAPSE size=${hidden.size} entries="+hidden.map{v->"${v.javaClass.simpleName}@${System.identityHashCode(v)} parent=${v.parent?.javaClass?.simpleName}@${v.parent?.let(System::identityHashCode)}"})
            println("TOOLBAR_CHILDREN="+(0 until owner.toolbar.childCount).map(owner.toolbar::getChildAt).map{v->"${v.javaClass.simpleName}@${System.identityHashCode(v)}"})
            assertEquals(hidden.size,hidden.distinctBy(System::identityHashCode).size)
            assertTrue(hidden.all{it.parent==null})
            val navigation=page("another-fixture","Other folder",listOf("Other","Needle unrelated","Third"))
            owner.model.page.value=navigation;layout(owner)
            assertNull(owner.model.refreshSelectionOrigin(navigation))
            val next=requireNotNull(owner.toolbar.menu.findItem(99))
            assertNotSame(item,next);assertFalse(item.isActionViewExpanded);assertFalse(next.isActionViewExpanded)
            assertFalse(owner.model.searching);assertEquals("",owner.model.filter);assertEquals("",search.query.toString());assertEquals(3,list.adapter.count)
            // Actual selection is another real transition out of search.
            assertTrue(next.expandActionView());layout(owner);search.setQuery("Needle",false);layout(owner)
            assertEquals(1,list.adapter.count)
            val selected=list.getChildAt(0) as NativeMessageItemView
            assertTrue(selected.performLongClick());layout(owner)
            assertNull(owner.toolbar.menu.findItem(99));assertFalse(next.isActionViewExpanded)
            assertFalse(owner.model.searching);assertEquals("",owner.model.filter)
            assertTrue(owner.toolbar.menu.size()>0)
        } finally {controller.pause().stop().destroy();set.invoke(null,old)}
    }
    private fun menuItem(owner:MainActivity,title:String)= (0 until owner.toolbar.menu.size()).map(owner.toolbar.menu::getItem).single{it.title?.toString()==title}
    private fun page(user:String,folder:String,subjects:List<String>):JSONObject = JSONObject().put("folder",0).put("number",1).put("live",true)
        .put("folders",JSONArray().put(JSONObject().put("id",0).put("key",folder).put("name",folder)))
        .put("draftOwner",JSONObject().put("host","fixture.invalid").put("user",user))
        .put("owner",JSONArray().put("fixture.invalid").put(user))
        .put("rows",JSONArray(subjects.mapIndexed{index,subject->row(index,subject)}))
    private fun row(id:Int,subject:String)=JSONObject().put("id",id).put("key","fixture:$id").put("subject",subject).put("sender","Synthetic").put("read",true)
    private fun layout(owner:MainActivity){val root=owner.window.decorView;settle();root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY));root.layout(0,0,360,640);settle()}
    private fun settle()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(35))
    private fun views(v:View):Sequence<View> = sequence{yield(v);if(v is ViewGroup)for(i in 0 until v.childCount)yieldAll(views(v.getChildAt(i)))}
}
