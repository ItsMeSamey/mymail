package app.smallthings.email.feature.mcp.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class McpReviewAuthorityTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    @Test fun reviewForwardsOnlyTheExplicitDecisionAndOriginalSnapshot(): Unit = runBlocking {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activityController ->
            val activity = activityController.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val anchor = View(activity)
            activity.setContentView(anchor)
            for (approve in listOf(false, true)) {
                val request = McpUiOperationRequest("synthetic", 7, "Fixture", "Account", McpUiOperationKind.SEND,
                    "موضوع", System.currentTimeMillis() + 600_000)
                val review = McpUiOperationReview(request, "immutable-fixture", from = listOf("author@example.invalid"))
                val snapshots = MutableStateFlow(McpUiSnapshot(operationRequests = listOf(request), enabled = true))
                val backend = mock<McpUiController>()
                whenever(backend.snapshots).thenReturn(snapshots)
                whenever(backend.operationReview(request.id, request.revision)).thenReturn(review)
                whenever(backend.approveOperation(request.id, request.revision, review.fingerprint)).thenReturn(McpUiOutcome.APPLIED)
                whenever(backend.denyOperation(request.id, request.revision)).thenReturn(McpUiOutcome.APPLIED)
                val vm = McpUiViewModel(backend, Dispatchers.Unconfined)
                vm.review(request)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
                assertEquals(review, vm.state.value.review)
                var retained: View? = null
                McpOperationReviewSheet(anchor, review, vm).use {
                    val dialog = requireNotNull(ShadowDialog.getLatestDialog())
                    val decor = requireNotNull(dialog.window).decorView
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                    val impl = View::class.java.getMethod("getViewRootImpl").invoke(decor)
                    Shadow.extract<ShadowViewRootImpl>(impl).callWindowFocusChanged(true)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                    val caption = activity.getString(if (approve) R.string.mcp_approve_send else R.string.mcp_deny)
                    val button = descendants(decor)
                        .filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                        .single { candidate -> descendants(candidate).any { child ->
                            child.createAccessibilityNodeInfo().let { node ->
                                node?.text?.toString() == caption || node?.contentDescription?.toString() == caption
                            }
                        } }
                    retained = button
                    button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height), true)
                    assertTrue(button.isEnabled)
                    val location = IntArray(2)
                    button.getLocationInWindow(location)
                    val point = android.view.MotionEvent.PointerCoords().apply {
                        x = location[0] + button.width / 2f
                        y = location[1] + button.height / 2f
                    }
                    val finger = android.view.MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
                    }
                    val clock = android.os.SystemClock.uptimeMillis()
                    fun touch(action: Int, flags: Int) {
                        val event = android.view.MotionEvent.obtain(clock, clock + 8, action, 1,
                            arrayOf(finger), arrayOf(point), 0, 0, 1f, 1f, 0, 0,
                            android.view.InputDevice.SOURCE_TOUCHSCREEN, flags)
                        try { requireNotNull(dialog.window?.callback).dispatchTouchEvent(event) }
                        finally { event.recycle() }
                    }
                    touch(android.view.MotionEvent.ACTION_DOWN, 0)
                    touch(android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
                    verify(backend, never()).approveOperation(request.id, request.revision, review.fingerprint)
                    verify(backend, never()).denyOperation(request.id, request.revision)
                    assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    verify(backend, if (approve) org.mockito.kotlin.times(1) else never()).approveOperation(request.id, request.revision, review.fingerprint)
                    verify(backend, if (approve) never() else org.mockito.kotlin.times(1)).denyOperation(request.id, request.revision)
                }
                retained?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                verify(backend, if (approve) org.mockito.kotlin.times(1) else never()).approveOperation(request.id, request.revision, review.fingerprint)
                verify(backend, if (approve) never() else org.mockito.kotlin.times(1)).denyOperation(request.id, request.revision)
            }
        }
    }
}
