package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.activity.mountAdaptiveMailWindow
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

@Config(sdk = [28], qualifiers = "w360dp-h800dp-port-mdpi")
class ReaderResetWindowTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun cleanSinglePaneTraversalKeepsWindowChildren() = exercise(false)
    @Test fun cleanSplitTraversalKeepsWindowChildren() = exercise(true)
    @Test fun returnDuringSinglePaneLayoutKeepsWindowChildren() = exercise(false, Step.RETURN)
    @Test fun acquireDuringSinglePaneLayoutKeepsWindowChildren() = exercise(false, Step.ACQUIRE)
    @Test fun trimDuringSplitLayoutKeepsWindowChildren() = exercise(true, Step.TRIM)
    @Test fun returnDuringSplitLayoutKeepsWindowChildren() = exercise(true, Step.RETURN)

    private enum class Step { RETURN, ACQUIRE, TRIM }

    private fun exercise(split: Boolean, step: Step? = null) {
        Robolectric.buildActivity(FragmentActivity::class.java).use { controller ->
            val home = controller.get()
            home.setTheme(R.style.Theme_Legacy_Test)
            controller.create().start().postCreate(null)
            val panes = home.mountAdaptiveMailWindow()
            val initialWidth = if (split) 1200 else 360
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
                assertEquals(split, panes.isSplit)
                assertTrue(home.findViewById<View>(R.id.message_list_container).isShown)
                assertEquals(split, home.findViewById<View>(R.id.message_view_container).isShown)
            }
            traverse(initialWidth)
            assertEquals(initialWidth, decor.width)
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
                traverse(initialWidth - 8)
                assertTrue("The real content frame must be laid out from decor", called)
                assertSame(focusTarget, decor.findFocus())
                assertEquals(initialWidth - 8, decor.width)
            }
            if (step == null) {
                resizeDuring { }
                return@use
            }

            ReaderBodyPool(home).use { pool ->
                val lease = pool.acquire(home)
                if (step != Step.RETURN) pool.release(lease)
                resizeDuring {
                    when (step) {
                        Step.RETURN -> pool.release(lease)
                        Step.ACQUIRE -> assertSame(lease, pool.acquireReady(home))
                        Step.TRIM -> pool.trim()
                    }
                }
                assertNull(lease.parent)
                if (step == Step.RETURN) assertSame(lease, pool.acquireReady(home))
                assertFalse(pool.hasReady)
            }
        }
    }

    private fun ViewGroup.directChildren() = (0 until childCount).map(::getChildAt)
}
