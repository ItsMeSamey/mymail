package app.smallthings.email.legacy.ui.messageview

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(sdk = [28])
class ReaderResetWindowTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun cleanSinglePaneTraversalKeepsWindowChildren() = exercise(R.layout.message_list)
    @Test fun cleanSplitTraversalKeepsWindowChildren() = exercise(R.layout.split_message_list)
    @Test fun returnDuringSinglePaneLayoutKeepsWindowChildren() = exercise(R.layout.message_list, Step.RETURN)
    @Test fun commitDuringSinglePaneLayoutKeepsWindowChildren() = exercise(R.layout.message_list, Step.COMMIT)
    @Test fun trimDuringSplitLayoutKeepsWindowChildren() = exercise(R.layout.split_message_list, Step.TRIM)
    @Test fun returnDuringSplitLayoutKeepsWindowChildren() = exercise(R.layout.split_message_list, Step.RETURN)

    private enum class Step { RETURN, COMMIT, TRIM }

    private fun exercise(layout: Int, step: Step? = null) {
        Robolectric.buildActivity(FragmentActivity::class.java).use { controller ->
            val home = controller.get()
            home.setTheme(R.style.Theme_Legacy_Test)
            controller.create().start().postCreate(null)
            home.setContentView(layout)
            controller.resume().visible().windowFocusChanged(true)
            val decor = home.window.decorView as ViewGroup
            val content = home.findViewById<FrameLayout>(android.R.id.content)
            val ordinaryContent = home.findViewById<FrameLayout>(R.id.content_container)
            val focusTarget = View(home).apply { isFocusableInTouchMode = true }
            ordinaryContent.addView(focusTarget, FrameLayout.LayoutParams(8, 8))
            fun traverse(width: Int) {
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, width, 800)
            }
            traverse(600)
            assertEquals(600, decor.width)
            assertTrue(focusTarget.isAttachedToWindow && focusTarget.hasWindowFocus())
            assertTrue(focusTarget.requestFocus())
            assertSame(focusTarget, decor.findFocus())

            fun resizeDuring(operation: () -> Unit) {
                var called = false
                // View.layout dispatches the child's listener before its parent finishes layout.
                // Assert here, before the framework consumes the next cached child index.
                content.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                        oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                        content.removeOnLayoutChangeListener(this)
                        val roots = generateSequence<View>(ordinaryContent) { it.parent as? View }
                            .filterIsInstance<ViewGroup>().toList()
                        val before = roots.map { it.directChildren() }
                        operation()
                        assertEquals("A reset must preserve every traversing ancestor child in order",
                            before, roots.map { it.directChildren() })
                        called = true
                    }
                })
                traverse(592)
                assertTrue("The real content frame must be laid out from decor", called)
                assertSame(focusTarget, decor.findFocus())
                assertEquals(592, decor.width)
            }
            if (step == null) {
                resizeDuring { }
                return@use
            }

            ReaderWebViewPool(home).use { pool ->
                val lease = pool.acquire(home)
                if (step != Step.RETURN) pool.release(lease)
                val scrub = if (step == Step.RETURN) null else lease.webViewClient
                val url = if (step == Step.RETURN) null else shadowOf(lease).lastLoadedUrl
                resizeDuring {
                    when (step) {
                        Step.RETURN -> pool.release(lease)
                        Step.COMMIT -> checkNotNull(scrub).onPageCommitVisible(lease, checkNotNull(url))
                        Step.TRIM -> pool.trim()
                    }
                }
                if (step == Step.RETURN) {
                    val resetHost = lease.parent as FrameLayout
                    assertTrue(resetHost.isAttachedToWindow)
                    assertFalse(lease.isShown)
                    assertEquals(View.INVISIBLE, resetHost.visibility)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, resetHost.importantForAccessibility)
                    assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, resetHost.descendantFocusability)
                    assertEquals(1, resetHost.width)
                    assertEquals(1, resetHost.height)
                    assertEquals(1, lease.layoutParams.width)
                    assertEquals(1, lease.layoutParams.height)
                    assertTrue(pool.hasPendingReset)
                    assertFalse(pool.hasReady)
                    val client = lease.webViewClient
                    client.onPageCommitVisible(lease, "about:blank")
                    assertSame(resetHost, lease.parent)
                    client.onPageCommitVisible(lease, checkNotNull(shadowOf(lease).lastLoadedUrl))
                }
                assertNull(lease.parent)
                if (step == Step.TRIM) {
                    checkNotNull(scrub).onPageCommitVisible(lease, checkNotNull(url))
                    assertNull(pool.acquireReady(home))
                    assertTrue(shadowOf(lease).wasDestroyCalled())
                } else {
                    assertSame(lease, pool.acquireReady(home))
                    assertFalse(shadowOf(lease).wasDestroyCalled())
                    pool.close()
                    pool.release(lease)
                }
            }
        }
    }

    private fun ViewGroup.directChildren() = (0 until childCount).map(::getChildAt)
}
