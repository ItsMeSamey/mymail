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

class ReaderWebViewPoolTest : RobolectricTest() {
    class Home : Activity(), ReaderWebViewPool.Owner {
        override val readerWebViewPool by lazy { ReaderWebViewPool(this) }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(R.layout.reader_reset_host)
        }
    }

    @Test
    fun missingResetHostDiscardsTheReturnedRendererInAnAttachedWindow() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            assertTrue(activity.window.decorView.isAttachedToWindow)
            assertNull(activity.findViewById<View>(R.id.reader_reset_host))
            assertDiscardedReturn(activity)
        }
    }

    @Test
    fun detachedResetHostDiscardsTheReturnedRendererBeforeWindowAttachment() {
        Robolectric.buildActivity(Home::class.java).create().use { controller ->
            val activity = controller.get()
            val slot = checkNotNull(activity.findViewById<View>(R.id.reader_reset_host))
            assertFalse(slot.isAttachedToWindow)
            assertDiscardedReturn(activity)
        }
    }

    private fun assertDiscardedReturn(activity: Activity) {
        ReaderWebViewPool(activity).use { pool ->
            val lease = pool.acquire(activity)
            pool.release(lease)
            assertTrue(shadowOf(lease).wasDestroyCalled())
            assertNull(lease.parent)
            assertFalse(pool.hasPendingReset)
            assertFalse(pool.hasReady)
        }
    }

    @Test
    fun selectionCanAdoptItsOwnPendingLeaseOnceBeforeNeutralResetOrPassiveCommit() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            home.readerWebViewPool.use { pool ->
                assertFalse(pool.hasReady)
                pool.warm()
                assertTrue(pool.hasReady)
                val lease = checkNotNull(pool.acquireReady(home))
                assertFalse(pool.hasReady)
                assertNull(lease.committedReaderDocumentUrl)
                assertNull(pool.adoptReady(home.applicationContext, lease))
                val parent = android.widget.FrameLayout(home)
                parent.addView(lease)
                assertNull(pool.adoptReady(home, lease))
                parent.removeView(lease)
                assertSame(lease, pool.adoptReady(home, lease))
                assertEquals(View.INVISIBLE, lease.visibility)
                assertTrue(lease.settings.blockNetworkLoads)
                assertTrue(lease.settings.blockNetworkImage)
                assertNull(pool.adoptReady(home, lease))
                pool.release(lease)
            }
        }
    }

    @Test
    fun predictionLeasesOnlyAnExistingSpareAndCannotRearmReturnsAfterTrim() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            ReaderWebViewPool(activity).use { pool ->
                assertNull(pool.acquireReady(activity))
                pool.warm()
                val leased = checkNotNull(pool.acquireReady(activity))
                assertNull(leased.parent)
                assertEquals(View.INVISIBLE, leased.visibility)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, leased.importantForAccessibility)
                assertTrue(leased.settings.blockNetworkLoads)
                assertTrue(leased.settings.blockNetworkImage)
                assertNull(pool.acquireReady(activity))

                pool.trim()
                assertNull(pool.acquireReady(activity))
                pool.release(leased)
                assertTrue(shadowOf(leased).wasDestroyCalled())
            }
        }
    }

    @Test
    fun readerIdleAddsAtMostOneSpareBesideOneSelectedPage() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            ReaderWebViewPool(home).use { pool ->
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                val selected = pool.acquire(home)
                val retained = pool.acquire(home)
                pool.warmForSwipe()
                assertFalse(pool.hasReady)
                pool.release(retained)
                val scrub = retained.webViewClient
                scrub.onPageCommitVisible(retained, checkNotNull(shadowOf(retained).lastLoadedUrl))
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
    fun reversingAHeldSwipeCanTakeTheRetiredLeaseOnlyAfterItsNeutralCommit() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            home.readerWebViewPool.use { pool ->
                pool.warm()
                val firstTarget = checkNotNull(pool.acquireReady(home))
                pool.release(firstTarget)
                val scrub = firstTarget.webViewClient
                val resetUrl = checkNotNull(shadowOf(firstTarget).lastLoadedUrl)
                var acquired: android.webkit.WebView? = null
                var retiredCalls = 0
                val cancelRetired = checkNotNull(pool.afterPendingReset { retiredCalls++ })
                assertNull(pool.afterPendingReset { acquired = pool.acquireReady(home) })
                cancelRetired()
                checkNotNull(pool.afterPendingReset { acquired = pool.acquireReady(home) })
                // A cancellation retained by the retired swipe must not remove its successor.
                cancelRetired()
                scrub.onPageCommitVisible(firstTarget, "about:blank")
                assertNull(acquired)
                scrub.onPageCommitVisible(firstTarget, resetUrl)
                assertSame(firstTarget, acquired)
                assertEquals(0, retiredCalls)
                assertFalse(pool.hasReady)
                pool.release(firstTarget)
            }
        }
    }

    @Test
    fun finishingActivityRefusesReadyOnlyLease() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            ReaderWebViewPool(activity).use { pool ->
                pool.warm()
                activity.finish()
                assertNull(pool.acquireReady(activity))
            }
        }
    }

    @Test
    fun onlyTheCommittedNeutralPageCanBeLeasedAgain() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val pool = ReaderWebViewPool(activity)
            pool.warm()
            val first = pool.acquire(activity)
            first.setReaderNetworkAllowed(true)
            pool.release(first)
            assertSame(checkNotNull(activity.findViewById<View>(R.id.reader_reset_host)), first.parent)

            val scrub = first.webViewClient
            val blank = checkNotNull(shadowOf(first).lastLoadedUrl)
            assertTrue(first.settings.blockNetworkLoads)
            assertTrue(first.settings.blockNetworkImage)
            assertEquals(View.INVISIBLE, first.visibility)
            scrub.onPageCommitVisible(first, "about:blank")
            scrub.onPageFinished(first, blank)
            assertNull(pool.acquireReady(activity))
            val simultaneous = pool.acquire(activity)
            assertNotSame(first, simultaneous)

            scrub.onPageCommitVisible(first, blank)
            assertSame(first, pool.acquireReady(activity))
            // A late previous client cannot return this renderer to the pool after it was checked out.
            scrub.onPageCommitVisible(first, blank)
            assertNull(pool.acquireReady(activity))
            val another = pool.acquire(activity)
            assertNotSame(first, another)
            pool.close()
            pool.release(first)
            pool.release(simultaneous)
            pool.release(another)
        }
    }
}
