package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import java.time.Duration

/** Real mounted attachment sheet on a synthetic reader receipt; never resolve or write a document. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AttachmentSheetAdmissionTest {
    @Test fun rowsAndAllActionFollowExactOwnerAndBusyState() {
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val getScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").apply { isAccessible = true }
        val oldScale = getScale.invoke(null) as Float
        setScale.invoke(null, 0f)
        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
            try {
                assertFalse(MailEngine.available)
                settle()
                val owner = controller.get()
                val model = owner.model
                assertTrue(model.accounts.value.isEmpty())
                val page = JSONObject().put("files", JSONArray().put(part("a.txt", 1)).put(part("b.txt", 2)))
                model.page.value = page
                model.busy.value = true
                owner.attachments(page)
                settle()
                val sheet = ShadowDialog.getLatestDialog() as NativeActionSheet
                assertTrue(sheet.isShowing)
                val decor = requireNotNull(sheet.window).decorView as ViewGroup
                val rows = descendants(decor).filterIsInstance<NativeSettingsRow>().toList()
                val buttons = descendants(decor).filterIsInstance<NativeMaterialButtonView>().toList()
                val single = buttons.single { it.contentDescription == "Save a.txt" }
                val all = buttons.single { it.label.getText() == "Save all" }
                assertEquals(2, rows.size)
                assertTrue(rows.all { it.isAttachedToWindow })
                assertTrue(single.isAttachedToWindow && all.isAttachedToWindow)
                assertTrue("Busy file rows must portray non-admission", rows.none { it.isEnabled })
                assertFalse(single.isEnabled)
                assertFalse(all.isEnabled)
                assertFalse(single.performClick())
                assertFalse(all.performClick())
                assertTrue(model.downloads.isEmpty())
                assertNull(shadowOf(owner).nextStartedActivityForResult)
                model.busy.value = false
                settle()
                assertTrue(rows.all { it.isEnabled })
                assertTrue(single.isEnabled && all.isEnabled)
                model.busy.value = true
                settle()
                assertTrue(rows.none { it.isEnabled })
                assertFalse(single.isEnabled || all.isEnabled)
                model.busy.value = false
                settle()
                assertTrue(single.performClick())
                settle()
                assertFalse(sheet.isShowing)
                assertEquals("a.txt", model.downloads.single().getString("name"))
                val picked = requireNotNull(shadowOf(owner).nextStartedActivityForResult)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, picked.intent.action)
                model.downloads = emptyList()

                owner.attachments(page)
                settle()
                val stale = ShadowDialog.getLatestDialog() as NativeActionSheet
                val staleAll = descendants(requireNotNull(stale.window).decorView as ViewGroup)
                    .filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == "Save all" }
                // JSON identity, not value equality; a logically similar replacement must retire.
                model.page.value = JSONObject(page.toString())
                settle()
                assertFalse(stale.isShowing)
                staleAll.performClick()
                assertTrue(model.downloads.isEmpty())
                assertNull(shadowOf(owner).nextStartedActivityForResult)

                val newPage = model.page.value
                owner.attachments(newPage)
                settle()
                val next = ShadowDialog.getLatestDialog() as NativeActionSheet
                val nextAll = descendants(requireNotNull(next.window).decorView as ViewGroup)
                    .filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == "Save all" }
                val bounds = android.graphics.Rect()
                fun ready() = next.acceptsContentActions && nextAll.isEnabled &&
                    nextAll.getGlobalVisibleRect(bounds) && bounds.height() == nextAll.height
                repeat(24) { if (!ready()) settle() }
                assertTrue("Save all should be visible and accept input", ready())
                assertTrue(nextAll.performClick())
                repeat(24) { if (next.isShowing || model.downloads.isEmpty()) settle() }
                assertFalse(next.isShowing)
                assertEquals(listOf("a.txt","b.txt"), model.downloads.map { it.getString("name") })
                assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, requireNotNull(shadowOf(owner).nextStartedActivityForResult).intent.action)
            } finally { controller.pause().stop().destroy(); settle() }
        } finally { setScale.invoke(null, oldScale) }
    }
    private fun part(name: String, id: Int) = JSONObject().put("name",name).put("id",id).put("size",1)
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    private fun descendants(root: ViewGroup): Sequence<View> = sequence {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            yield(child)
            if (child is ViewGroup) yieldAll(descendants(child))
        }
    }
}
