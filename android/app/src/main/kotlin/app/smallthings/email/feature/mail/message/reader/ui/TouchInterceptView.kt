package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.android.R

/** Keep the first MOVE visible to ViewPager2 until a selected child claims a scroll axis. */
class TouchInterceptView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var initialX: Float = 0f
    private var initialY: Float = 0f
    private val hitRect = Rect()
    private val rootLocation = IntArray(2)
    private var gesturePage: View? = null
    private var gestureScroll: ScrollView? = null
    private var gestureBody: View? = null
    private var bodyParent: View? = null
    internal var onHorizontalIntent: ((Int) -> Unit)? = null
    internal var onHorizontalEnd: ((Boolean) -> Unit)? = null
    internal var isSinglePointerGesture = false
        private set
    private var intentDirection = 0
    private var startedOnBody = false
    private lateinit var pager: ViewPager2

    override fun onFinishInflate() {
        super.onFinishInflate()
        pager = findViewById(R.id.message_viewpager)
    }

    private fun beginGesture(event: MotionEvent) {
        clearGesture()
        val pages = pager.getChildAt(0) as? RecyclerView ?: return
        val page = pages.findViewHolderForAdapterPosition(pager.currentItem)?.itemView ?: return
        val scroll = page.findViewById<ScrollView>(R.id.message_scrollview) ?: return
        val body = scroll.findViewById<View>(R.id.message_content)
        gesturePage = page
        gestureScroll = scroll
        gestureBody = body
        bodyParent = body?.parent as? View
        startedOnBody = body != null && hitsVisibleBody(body, event.rawX, event.rawY)
        initialX = event.x
        initialY = event.y
    }

    internal fun hitsVisibleBody(body: View, screenX: Float, screenY: Float): Boolean {
        if (!body.isShown || !body.getGlobalVisibleRect(hitRect)) return false
        // getGlobalVisibleRect clips through the pager/scroll ancestors in the root view's coordinates.
        rootView.getLocationOnScreen(rootLocation)
        val x = screenX - rootLocation[0]
        val y = screenY - rootLocation[1]
        return x >= hitRect.left && x < hitRect.right && y >= hitRect.top && y < hitRect.bottom
    }

    private fun clearGesture() {
        intentDirection = 0
        gesturePage = null
        gestureScroll = null
        gestureBody = null
        bodyParent = null
        startedOnBody = false
    }

    override fun onDetachedFromWindow() {
        isSinglePointerGesture = false
        clearGesture()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            beginGesture(event)
            isSinglePointerGesture = true
        } else if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            isSinglePointerGesture = false
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (intentDirection != 0) onHorizontalEnd?.invoke(event.actionMasked == MotionEvent.ACTION_CANCEL)
            clearGesture()
            isSinglePointerGesture = false
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        handleOnInterceptTouchEvent(event)
        return super.onInterceptTouchEvent(event)
    }

    private fun handleOnInterceptTouchEvent(event: MotionEvent) {
        val page = gesturePage ?: return
        val pages = page.parent as? RecyclerView
        if (pages == null || pages.getChildAdapterPosition(page) != pager.currentItem) {
            clearGesture()
            return
        }
        val scrollView = gestureScroll ?: return
        val webView = gestureBody?.takeIf { it.parent === bodyParent && it.isAttachedToWindow }
        val scrollViewParent = scrollView.parent ?: return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> scrollViewParent.requestDisallowInterceptTouchEvent(false)
            MotionEvent.ACTION_POINTER_DOWN -> scrollViewParent.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> {
                val dx = initialX - event.x
                val dy = initialY - event.y
                val plan = ReaderPagerWire.motion(dx, dy, touchSlop, startedOnBody && webView != null,
                    event.pointerCount == 1, pager.layoutDirection == View.LAYOUT_DIRECTION_RTL, intentDirection)
                val claimed = when {
                    plan and ReaderPagerWire.PROBE_Y != 0 ->
                        scrollView.canScrollVertically(dy.toInt()) || webView?.canScrollVertically(dy.toInt()) == true
                    plan and ReaderPagerWire.PROBE_X != 0 -> webView?.canScrollHorizontally(dx.toInt()) == true
                    else -> false
                }
                val intent = plan and (ReaderPagerWire.BACK or ReaderPagerWire.FORWARD)
                if (claimed) scrollViewParent.requestDisallowInterceptTouchEvent(true)
                else if (intent != 0) {
                    intentDirection = intent
                    onHorizontalIntent?.invoke(if (intent == ReaderPagerWire.FORWARD) 1 else -1)
                }
            }
        }
    }
}
