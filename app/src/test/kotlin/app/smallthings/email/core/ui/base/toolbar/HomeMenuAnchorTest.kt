package app.smallthings.email.legacy.ui.base.toolbar

import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.descendants
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.navigation.drawer.dropdown.HomeMenuAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.smallthingz.ui.ToolbarIconAction

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HomeMenuAnchorTest {
    @Test
    fun appCompatBindingAndAvatarReplacementKeepOneActionAndRetireTheOldPress() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        try {
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val toolbar = NativeMailToolbar(activity)
            activity.setContentView(toolbar)
            controller.start().postCreate(null).resume().postResume().visible().windowFocusChanged(true)
            val action = toolbar.navigationAnchor as ToolbarIconAction
            assertSame(action, toolbar.accountAccessibilityAnchor)
            assertNull(action.drawable)
            assertFalse(action.performClick())

            toolbar.navigationContentDescription = "Choose account"
            toolbar.navigationIcon = activity.getDrawable(android.R.drawable.ic_menu_revert)
            assertNotNull(action.drawable)
            assertFalse(action.isEnabled)
            assertFalse(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))

            var earlyClicks = 0
            var replacementClicks = 0
            toolbar.setNavigationOnClickListener { earlyClicks++ }
            val avatar = NativeAvatarView.forChoice(activity).apply {
                val profile = Avatar.Monogram(AccountIdFactory.create(), "QA")
                bindChoice(profile, Color.BLUE, activity.choiceAvatarPalette(), AvatarSize.MEDIUM)
            }
            toolbar.setNavigationAvatar(avatar)
            toolbar.navigationIcon = null
            toolbar.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST))
            toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
            assertSame(action, toolbar.navigationAnchor)
            assertNull(action.drawable)
            assertTrue(avatar.isShown)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, avatar.importantForAccessibility)
            assertEquals("Choose account", info(action).contentDescription)
            assertEquals(1, toolbar.descendants.count { it.isShown && it.contentDescription == "Choose account" })
            assertTrue(info(action).actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })

            var start = 0L
            fun touch(phase: Int) {
                if (phase == MotionEvent.ACTION_DOWN) start = SystemClock.uptimeMillis()
                val target = Rect(0, 0, action.width, action.height)
                toolbar.offsetDescendantRectToMyCoords(action, target)
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), phase, target.exactCenterX(), target.exactCenterY(), 0)
                try {
                    toolbar.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
            touch(MotionEvent.ACTION_DOWN)
            toolbar.setNavigationOnClickListener { replacementClicks++ }
            touch(MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, earlyClicks)
            assertEquals(0, replacementClicks)
            assertTrue(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(1, replacementClicks)
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, replacementClicks)
            toolbar.close()
        } finally {
            controller.close()
        }
    }

    @Test
    fun decoratingBothToolbarTargetsPreservesTheirNodesAndNativeClickActions() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        try {
            val activity = controller.get().apply { setTheme(R.style.Theme_Email_Light) }
            controller.create()
            val toolbar = NativeMailToolbar(activity)
            activity.setContentView(toolbar)
            controller.start().postCreate(null).resume().postResume().visible().windowFocusChanged(true)

            var accountClicks = 0
            var folderClicks = 0
            toolbar.navigationIcon = activity.getDrawable(android.R.drawable.ic_menu_revert)
            toolbar.navigationContentDescription = "Choose account"
            toolbar.setNavigationOnClickListener { accountClicks++ }
            toolbar.setHeading("Synthetic Inbox")
            toolbar.setFolderClickListener { folderClicks++ }
            toolbar.measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST),
            )
            toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)

            val account = toolbar.accountAccessibilityAnchor
            val folder = toolbar.folderAnchor
            val before = info(account)
            var accountOpen = false
            val accountMenu = HomeMenuAnchor(account) { accountOpen }
            val folderMenu = HomeMenuAnchor(folder) { false }
            accountMenu.bind()
            folderMenu.bind()
            accountMenu.setSelection("Work account")
            val collapsed = info(account)
            assertEquals(before.className, collapsed.className)
            assertEquals(before.contentDescription, collapsed.contentDescription)
            assertEquals(before.text, collapsed.text)
            assertEquals("Work account", collapsed.stateDescription.toString())
            assertEquals(AccessibilityNodeInfoCompat.EXPANDED_STATE_COLLAPSED, collapsed.expandedState)
            assertTrue(collapsed.canOpenPopup())
            assertTrue(collapsed.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            assertTrue(info(folder).canOpenPopup())

            accountOpen = account.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
            assertEquals(1, accountClicks)
            assertTrue(accountOpen)
            assertEquals(AccessibilityNodeInfoCompat.EXPANDED_STATE_FULL, info(account).expandedState)
            assertTrue(folder.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(1, folderClicks)

            accountMenu.unbind()
            folderMenu.unbind()
            val restored = info(account)
            assertEquals(before.className, restored.className)
            assertFalse(restored.canOpenPopup())
            assertFalse(info(folder).canOpenPopup())
            assertTrue(account.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(2, accountClicks)
            toolbar.close()
        } finally {
            controller.close()
        }
    }

    private fun info(view: View): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.wrap(checkNotNull(view.createAccessibilityNodeInfo()))
}
