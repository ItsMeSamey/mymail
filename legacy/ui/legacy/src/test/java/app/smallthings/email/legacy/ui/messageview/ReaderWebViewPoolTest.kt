package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.view.View
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

class ReaderWebViewPoolTest : RobolectricTest() {
    @Test
    fun onlyTheCommittedNeutralPageCanBeLeasedAgain() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val pool = ReaderWebViewPool(activity)
            pool.warm()
            val first = pool.acquire(activity)
            first.setReaderNetworkAllowed(true)
            pool.release(first)

            val scrub = first.webViewClient
            val blank = checkNotNull(shadowOf(first).lastLoadedUrl)
            assertTrue(first.settings.blockNetworkLoads)
            assertTrue(first.settings.blockNetworkImage)
            assertEquals(View.INVISIBLE, first.visibility)
            scrub.onPageCommitVisible(first, "about:blank")
            scrub.onPageFinished(first, blank)
            val simultaneous = pool.acquire(activity)
            assertNotSame(first, simultaneous)

            scrub.onPageCommitVisible(first, blank)
            assertSame(first, pool.acquire(activity))
            // A late previous client cannot return this renderer to the pool after it was checked out.
            scrub.onPageCommitVisible(first, blank)
            val another = pool.acquire(activity)
            assertNotSame(first, another)
            pool.close()
            pool.release(first)
            pool.release(simultaneous)
            pool.release(another)
        }
    }
}
