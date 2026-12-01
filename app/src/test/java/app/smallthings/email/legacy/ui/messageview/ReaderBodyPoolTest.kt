package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.os.Bundle
import android.view.View
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.android.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

class ReaderBodyPoolTest : RobolectricTest() {
    class Home : Activity(), ReaderBodyPool.Owner {
        override val readerBodyPool by lazy { ReaderBodyPool(this) }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(android.widget.FrameLayout(this))
        }
    }

    @Test
    fun returnClearsAndDetachesWithoutAnAttachedWindow() {
        Robolectric.buildActivity(Home::class.java).create().use { controller ->
            val home = controller.get()
            home.readerBodyPool.use { pool ->
                val view = pool.acquire(home)
                val parent = android.widget.FrameLayout(home)
                parent.addView(view)
                view.displayPreview("<b>private</b>") {}
                pool.release(view)
                assertNull(view.parent)
                assertFalse(view.hasPreview)
                assertEquals(0, view.childCount)
                assertSame(view, pool.acquireReady(home))
            }
        }
    }

    @Test
    fun selectionCanAdoptItsOwnDetachedLeaseExactlyOnce() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            home.readerBodyPool.use { pool ->
                assertFalse(pool.hasReady)
                pool.warm()
                assertTrue(pool.hasReady)
                val lease = checkNotNull(pool.acquireReady(home))
                assertFalse(pool.hasReady)
                assertNull(lease.committedPreview)
                assertNull(pool.adoptReady(home.applicationContext, lease))
                val parent = android.widget.FrameLayout(home)
                parent.addView(lease)
                assertNull(pool.adoptReady(home, lease))
                parent.removeView(lease)
                assertSame(lease, pool.adoptReady(home, lease))
                assertEquals(View.INVISIBLE, lease.visibility)
                assertNull(pool.adoptReady(home, lease))
                pool.release(lease)
            }
        }
    }

    @Test
    fun predictionLeasesOnlyAnExistingSpareAndCannotRearmReturnsAfterTrim() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            ReaderBodyPool(activity).use { pool ->
                assertNull(pool.acquireReady(activity))
                pool.warm()
                val leased = checkNotNull(pool.acquireReady(activity))
                assertNull(leased.parent)
                assertEquals(View.INVISIBLE, leased.visibility)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, leased.importantForAccessibility)
                assertNull(pool.acquireReady(activity))

                pool.trim()
                assertNull(pool.acquireReady(activity))
                pool.release(leased)
                assertFalse(pool.hasReady)
            }
        }
    }

    @Test
    fun readerIdleAddsAtMostOneSpareBesideOneSelectedPage() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            ReaderBodyPool(home).use { pool ->
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                val selected = pool.acquire(home)
                val retained = pool.acquire(home)
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                pool.release(retained)
                assertTrue(pool.hasReady)
                val prediction = checkNotNull(pool.acquireReady(home))
                assertSame(retained, prediction)
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                pool.trim()
                pool.release(prediction)
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                pool.release(selected)
            }
        }
    }

    @Test
    fun finishingActivityRefusesReadyOnlyLease() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            ReaderBodyPool(activity).use { pool ->
                pool.warm()
                activity.finish()
                assertNull(pool.acquireReady(activity))
            }
        }
    }

    @Test
    fun concurrentVisiblePagesNeverShareAView() {
        Robolectric.buildActivity(Home::class.java).setup().use { controller ->
            val home = controller.get()
            home.readerBodyPool.use { pool ->
                val first = pool.acquire(home)
                val second = pool.acquire(home)
                assertNotSame(first, second)
                pool.release(first)
                pool.release(second)
                assertSame(first, pool.acquireReady(home))
                assertNull(pool.acquireReady(home))
            }
        }
    }
}
