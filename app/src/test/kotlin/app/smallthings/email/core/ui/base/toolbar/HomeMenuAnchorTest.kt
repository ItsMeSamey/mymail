package app.smallthings.email.legacy.ui.base.toolbar

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.smallthings.email.android.R
import app.smallthings.email.feature.navigation.drawer.dropdown.HomeMenuAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HomeMenuAnchorTest {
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
