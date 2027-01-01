package app.smallthingz.bettermail

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.core.view.descendants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeAnchoredMenuPanel
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.text.view.ParagraphView
import java.time.Duration

/** Actual app Settings, current shared framework popup, synthetic preferences and
 * ActivityResult launch metadata only. No file contents or provider access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsAnchoredConsumerTest {
    private fun frame()=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    private fun until(label:String, ready:()->Boolean) {
        repeat(90) { if(ready()) return; frame() }
        assertTrue(label,ready())
    }
    private fun layout(owner:MainActivity,width:Int) {
        val root=owner.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY))
        root.layout(0,0,width,640)
    }
    private fun menu()=WindowInspector.getGlobalWindowViews().filterIsInstance<NativePopupMenu<*>>()
        .singleOrNull { it.isAttachedToWindow }
    private fun panel(m:NativePopupMenu<*>)=m.getChildAt(0) as NativeAnchoredMenuPanel
    private fun labels(m:NativePopupMenu<*>)=panel(m).descendants.filterIsInstance<ParagraphView>()
        .filter { it.parent?.javaClass?.simpleName=="NativeMenuRowView" }.toList()
    private fun visible(v:View):Rect=Rect().also {
        assertTrue(v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(it) && !it.isEmpty)
    }
    private fun row(owner:MainActivity,title:String):NativeSettingsRow {
        val r=(owner.window.decorView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>()
            .single { it.isShown && it.titleView.text.toString()==title }
        r.requestRectangleOnScreen(Rect(0,0,r.width,r.height),true)
        repeat(4){ frame() }
        val bounds=visible(r)
        assertEquals("The actual Settings trigger must not be clipped",r.height,bounds.height())
        return r
    }
    private fun open(owner:MainActivity,trigger:NativeSettingsRow,names:List<String>,selected:Int):NativePopupMenu<*> {
        assertTrue(trigger.hasWindowFocus() && trigger.performClick())
        until("Actual mounted popup rows") {
            menu()?.let { m -> labels(m).size==names.size && labels(m).all { it.width>0 && it.height>0 } &&
                panel(m).alpha==1f && panel(m).scaleX==1f }==true
        }
        val m=requireNotNull(menu());val actual=labels(m)
        assertSame(owner.window.decorView,trigger.rootView)
        assertEquals(names,actual.map { it.getText().toString() })
        assertEquals(names.indices.map { it==selected },actual.map { (it.parent as View).createAccessibilityNodeInfo().isSelected })
        val a=visible(trigger);val b=visible(panel(m));val screen=visible(owner.window.decorView)
        assertTrue(screen.contains(b))
        assertTrue("The native compact panel opens beside its exact on-screen row", b.top>=a.bottom-1 || b.bottom<=a.top+1)
        assertTrue("Anchored panel must not replace the Activity screen", b.height()<screen.height())
        for(leaf in actual) {
            val box=visible(leaf);val text=requireNotNull(leaf.currentParagraph)
            assertFalse(text.didExceedMaxLines)
            assertEquals(leaf.getText().length,text.getLineEnd(text.lineCount-1))
            assertTrue(box.width()<=b.width())
        }
        return m
    }
    private fun tapWithoutHostFocus(c:ActivityController<MainActivity>,trigger:View,m:NativePopupMenu<*>,index:Int) {
        c.windowFocusChanged(false);assertFalse(trigger.hasWindowFocus())
        m.dispatchWindowFocusChanged(true)
        val leaf=labels(m)[index];val origin=IntArray(2).also(m::getLocationOnScreen)
        val point=IntArray(2).also(leaf::getLocationOnScreen)
        val x=point[0]-origin[0]+leaf.width/2f;val y=point[1]-origin[1]+leaf.height/2f
        val start=SystemClock.uptimeMillis()
        for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x,y,0).apply { source=InputDevice.SOURCE_TOUCHSCREEN }
            try { assertTrue(m.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        frame();assertFalse(trigger.hasWindowFocus())
    }
    private fun mounted(width:Int,rtl:Boolean,font:Float,block:(ActivityController<MainActivity>,MainActivity)->Unit) {
        val previousFont=RuntimeEnvironment.getFontScale();val previousDelay=ShadowChoreographer.getFrameDelay()
        val previousPaused=ShadowChoreographer.isPaused()
        RuntimeEnvironment.setFontScale(font)
        RuntimeEnvironment.getApplication().getSharedPreferences("appearance",0).edit().clear().commit()
        val c=Robolectric.buildActivity(MainActivity::class.java)
        val factory=androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory(RuntimeEnvironment.getApplication())
        androidx.lifecycle.ViewModelProvider(c.get().viewModelStore,factory)[MailModel::class.java]
        c.setup().visible()
        try {
            val owner=c.get()
            assertFalse(MailEngine.available);assertTrue(owner.model.accounts.value.isEmpty())
            if(rtl) {
                owner.applicationInfo.flags=owner.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                owner.window.decorView.layoutDirection=View.LAYOUT_DIRECTION_RTL
            }
            c.windowFocusChanged(true)
            val info=org.robolectric.util.ReflectionHelpers.getField<Any>(owner.window.decorView,"mAttachInfo")
            org.robolectric.util.ReflectionHelpers.setField(info,"mWindowVisibility",View.VISIBLE)
            assertSame(owner.applicationContext,owner.model.getApplication<android.app.Application>())
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));ShadowChoreographer.setPaused(true)
            owner.settings();layout(owner,width);repeat(20){frame()};layout(owner,width)
            assertTrue(owner.inPage);assertEquals("settings",owner.model.route)
            assertEquals(font,owner.resources.configuration.fontScale,.01f)
            assertEquals(if(rtl)View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,owner.window.decorView.layoutDirection)
            block(c,owner)
        } finally {
            c.pause().stop().destroy()
            ShadowChoreographer.setFrameDelay(previousDelay);ShadowChoreographer.setPaused(previousPaused)
            RuntimeEnvironment.setFontScale(previousFont)
        }
    }
    @Test fun previewChoiceCommitsOnceAfterRealFocusReturnAndRetiredRouteCannotCommit()=mounted(360,false,1f) { c,owner ->
        val names=listOf("2 lines","3 lines")
        val trigger=row(owner,"Message preview")
        assertEquals(2,owner.mailSettings.lines)
        val m=open(owner,trigger,names,0)
        tapWithoutHostFocus(c,trigger,m,1)
        assertEquals(2,owner.mailSettings.lines)
        c.windowFocusChanged(true)
        until("Current preference and retained row committed") { owner.mailSettings.lines==3 && trigger.valueView.text.toString()=="3 lines" && menu()==null }
        assertTrue(trigger.isAttachedToWindow)
        val stale=open(owner,trigger,names,1)
        tapWithoutHostFocus(c,trigger,stale,0)
        owner.mailbox();layout(owner,360);c.windowFocusChanged(true)
        until("Retired Settings popup disposed") { menu()==null }
        assertFalse(trigger.isAttachedToWindow);assertEquals(3,owner.mailSettings.lines)
    }
    @Test fun encryptedBackupFirstAndPlaintextOnlyAfterExplicitSecondChoice()=mounted(360,false,1f) { c,owner ->
        val names=listOf("Back up encrypted JSON","Back up JSON (includes passwords)","Restore","Review MySync connection")
        val shadow=shadowOf(owner);assertNull(shadow.nextStartedActivityForResult)
        var trigger=row(owner,"Backup");var m=open(owner,trigger,names,-1)
        tapWithoutHostFocus(c,trigger,m,0);assertNull(shadow.nextStartedActivityForResult)
        c.windowFocusChanged(true)
        until("Encrypted choice opens actual passphrase form") {
            menu()==null && owner.toolbar.menu.run { (0 until size()).any { getItem(it).title.toString()=="Continue" } }
        }
        assertNull("No plaintext/document launch on selecting encrypted backup",shadow.nextStartedActivityForResult)
        owner.onBackPressedDispatcher.onBackPressed();layout(owner,360);repeat(20){frame()}
        assertEquals("settings",owner.model.route)
        trigger=row(owner,"Backup");m=open(owner,trigger,names,-1)
        tapWithoutHostFocus(c,trigger,m,1);assertNull(shadow.nextStartedActivityForResult)
        c.windowFocusChanged(true)
        var launched:org.robolectric.shadows.ShadowActivity.IntentForResult?=null
        until("Explicit plaintext action launches exact create-document contract") {
            launched=launched?:shadow.nextStartedActivityForResult; launched!=null
        }
        val intent=requireNotNull(launched).intent
        assertEquals(Intent.ACTION_CREATE_DOCUMENT,intent.action);assertEquals("application/json",intent.type)
        assertEquals("mymail-credentials.json",intent.getStringExtra(Intent.EXTRA_TITLE))
        assertNull(shadow.nextStartedActivityForResult)
    }
    @Test @Config(qualifiers="ar-ldrtl-w320dp-h640dp-mdpi")
    fun compactRtlLargeFontBackupRemainsAnchoredAndReadableWithoutCommit()=mounted(320,true,1.6f) { c,owner ->
        val trigger=row(owner,"Backup")
        val names=listOf("Back up encrypted JSON","Back up JSON (includes passwords)","Restore","Review MySync connection")
        val menu=open(owner,trigger,names,-1)
        c.windowFocusChanged(false);menu.dispatchWindowFocusChanged(true)
        menu.expanded(false)
        c.windowFocusChanged(true)
        until("Cancelled compact Backup menu disposed") { this.menu()==null }
        assertEquals("settings",owner.model.route);assertNull(shadowOf(owner).nextStartedActivityForResult)
    }
}
