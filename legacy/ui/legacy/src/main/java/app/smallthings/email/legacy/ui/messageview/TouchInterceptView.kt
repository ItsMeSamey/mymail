package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.legacy.ui.R
import kotlin.math.absoluteValue

/**
 * A view that listens to touch events to make sure [R.id.message_viewpager] doesn't get to see events that should be
 * handled by [R.id.message_scrollview] or [R.id.message_content].
 *
 * We allow the view pager to listen to touch events until we know it's a gesture that will be handled by the scroll
 * view or the web view.
 * If we instead hid events from the view pager until we knew the scroll view or the web view don't want to handle the
 * gesture, we'd risk minimal fling gestures ([MotionEvent.ACTION_DOWN], [MotionEvent.ACTION_MOVE],
 * [MotionEvent.ACTION_UP]) not working because the single [MotionEvent.ACTION_MOVE] event would be invisible to the
 * view pager.
 */
class TouchInterceptView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var initialX: Float = 0f
    private var initialY: Float = 0f
    private val hitRect = Rect()
    private val rootLocation = IntArray(2)
    private var gesturePage: View? = null
    private var gestureScroll: ScrollView? = null
    private var gestureWeb: WebView? = null
    private var webParent: View? = null
    internal var onHorizontalIntent: ((Int) -> Unit)? = null
    internal var onHorizontalEnd: ((Boolean) -> Unit)? = null
    internal var onPagerQaTouch: ((MotionEvent, Boolean?, Boolean) -> Unit)? = null
    private var intentDirection = 0
    private var startedOnWeb = false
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
        val web = scroll.findViewById<WebView>(R.id.message_content)
        gesturePage = page
        gestureScroll = scroll
        gestureWeb = web
        webParent = web?.parent as? View
        startedOnWeb = web != null && hitsVisibleBody(web, event.rawX, event.rawY)
        initialX = event.x
        initialY = event.y
    }

    internal fun hitsVisibleBody(web: WebView, screenX: Float, screenY: Float): Boolean {
        if (!web.isShown || !web.getGlobalVisibleRect(hitRect)) return false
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
        gestureWeb = null
        webParent = null
        startedOnWeb = false
    }

    override fun onDetachedFromWindow() {
        clearGesture()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) beginGesture(event)
        val probe = onPagerQaTouch
        if (probe != null) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                probe(event, null, startedOnWeb)
            else -> Unit
        }
        val handled = super.dispatchTouchEvent(event)
        if (probe != null && probe === onPagerQaTouch) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> probe(event, handled, false)
            else -> Unit
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (intentDirection != 0) onHorizontalEnd?.invoke(event.actionMasked == MotionEvent.ACTION_CANCEL)
            clearGesture()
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
        val webView = gestureWeb?.takeIf { it.parent === webParent && it.isAttachedToWindow }
        val scrollViewParent = scrollView.parent ?: return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scrollViewParent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // If a second finger/pointer is involved, never allow parents of the ScrollView to intercept
                scrollViewParent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = initialX - event.x
                val deltaY = initialY - event.y

                val absoluteDeltaX = deltaX.absoluteValue
                val absoluteDeltaY = deltaY.absoluteValue

                if (absoluteDeltaY > touchSlop &&
                    absoluteDeltaY > absoluteDeltaX &&
                    (scrollView.canScrollVertically(deltaY.toInt()) || webView?.canScrollVertically(deltaY.toInt()) == true)
                ) {
                    scrollViewParent.requestDisallowInterceptTouchEvent(true)
                } else if (absoluteDeltaX > touchSlop &&
                    absoluteDeltaX > absoluteDeltaY &&
                    startedOnWeb && webView?.canScrollHorizontally(deltaX.toInt()) == true
                ) {
                    scrollViewParent.requestDisallowInterceptTouchEvent(true)
                } else if (event.pointerCount == 1 && absoluteDeltaX > touchSlop && absoluteDeltaX > absoluteDeltaY) {
                    val forward = (deltaX > 0) != (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                    val direction = if (forward) 1 else -1
                    if (intentDirection != direction) {
                        intentDirection = direction
                        onHorizontalIntent?.invoke(direction)
                    }
                }
            }
        }
    }
}
