package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.os.Bundle
import android.view.View
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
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
                assertThat(view.parent).isNull()
                assertThat(view.hasPreview).isFalse()
                assertThat(view.childCount).isEqualTo(0)
                assertThat(pool.acquireReady(home)).isSameInstanceAs(view)
            }
        }
    }

    @Test
    fun selectionCanAdoptItsOwnDetachedLeaseExactlyOnce() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            home.readerBodyPool.use { pool ->
                assertThat(pool.hasReady).isFalse()
                pool.warm()
                assertThat(pool.hasReady).isTrue()
                val lease = checkNotNull(pool.acquireReady(home))
                assertThat(pool.hasReady).isFalse()
                assertThat(lease.committedPreview).isNull()
                assertThat(pool.adoptReady(home.applicationContext, lease)).isNull()
                val parent = android.widget.FrameLayout(home)
                parent.addView(lease)
                assertThat(pool.adoptReady(home, lease)).isNull()
                parent.removeView(lease)
                assertThat(pool.adoptReady(home, lease)).isSameInstanceAs(lease)
                assertThat(lease.visibility).isEqualTo(View.INVISIBLE)
                assertThat(pool.adoptReady(home, lease)).isNull()
                pool.release(lease)
            }
        }
    }

    @Test
    fun predictionLeasesOnlyAnExistingSpareAndCannotRearmReturnsAfterTrim() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            ReaderBodyPool(activity).use { pool ->
                assertThat(pool.acquireReady(activity)).isNull()
                pool.warm()
                val leased = checkNotNull(pool.acquireReady(activity))
                assertThat(leased.parent).isNull()
                assertThat(leased.visibility).isEqualTo(View.INVISIBLE)
                assertThat(leased.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                assertThat(pool.acquireReady(activity)).isNull()

                pool.trim()
                assertThat(pool.acquireReady(activity)).isNull()
                pool.release(leased)
                assertThat(pool.hasReady).isFalse()
            }
        }
    }

    @Test
    fun readerIdleAddsAtMostOneSpareBesideOneSelectedPage() {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            ReaderBodyPool(home).use { pool ->
                pool.warmForSwipe()
                assertThat(pool.hasReady).isFalse()
                val selected = pool.acquire(home)
                val retained = pool.acquire(home)
                pool.warmForSwipe()
                assertThat(pool.hasReady).isFalse()
                pool.release(retained)
                assertThat(pool.hasReady).isTrue()
                val prediction = checkNotNull(pool.acquireReady(home))
                assertThat(prediction).isSameInstanceAs(retained)
                pool.warmForSwipe()
                assertThat(pool.hasReady).isFalse()
                pool.trim()
                pool.release(prediction)
                pool.warmForSwipe()
                assertThat(pool.hasReady).isFalse()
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
                assertThat(pool.acquireReady(activity)).isNull()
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
                assertThat(second).isNotSameInstanceAs(first)
                pool.release(first)
                pool.release(second)
                assertThat(pool.acquireReady(home)).isSameInstanceAs(first)
                assertThat(pool.acquireReady(home)).isNull()
            }
        }
    }
}
