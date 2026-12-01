package org.smallthingz.blitz

import android.app.Activity
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.isTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowNotificationLayout::class])
class NotificationLayoutAdmissionTest {
    @Test fun optionalPictureReadsCannotHoldAnotherSelectedBody() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val column = LinearLayout(owner.get()).apply { orientation = LinearLayout.VERTICAL }
            owner.get().setContentView(column)
            val pages = List(3) { MessageBodyView(owner.get()).also { column.addView(it, 320, 120) } }
            column.measure(0x40000140, 0x40000168)
            column.layout(0, 0, 320, 360)
            val reads = CountDownLatch(2)
            val release = CountDownLatch(1)
            val done = BooleanArray(3)
            val gated = MessageBodyView.ImageProvider {
                reads.countDown()
                check(release.await(15, TimeUnit.SECONDS))
                null
            }
            try {
                for (i in 0..1) pages[i].displayHtmlContent(
                    "<p>Prior notice $i</p><img src='https://example.invalid/icon-$i' alt='icon'>",
                    false, null, gated,
                ) { error -> check(error == null) { error.toString() }; done[i] = true }
                check(pump { reads.count == 0L && done[0] && done[1] })
                val start = System.nanoTime()
                pages[2].displayHtmlContent("<table><tr><td>Deployment is ready</td></tr></table>", true, null, null) {
                    error -> check(error == null) { error.toString() }; done[2] = true
                }
                val early = pump(1_200) { done[2] }
                release.countDown()
                check(pump { done[2] })
                println("notificationSelectedBodyMillis=" + (System.nanoTime() - start) / 1_000_000.0 + " beforeOptionalRelease=" + early)
                val text = pages[2].descendants.filterIsInstance<TextView>().joinToString { it.text }
                assertThat(text.contains("Deployment is ready")).isTrue()
                assertThat(early).isTrue()
            } finally {
                release.countDown()
                pages.forEach { it.clearMessage() }
            }
        }
    }

    @Test fun directDocumentReplacementRetiresAQueuedFirstFrame() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val posted = CountDownLatch(1)
            val view = object : MessageBodyView(owner.get()) {
                override fun post(action: Runnable): Boolean {
                    val accepted = super.post(action)
                    if (accepted && Looper.myLooper() !== Looper.getMainLooper()) posted.countDown()
                    return accepted
                }
            }
            owner.get().setContentView(view)
            view.layout(0, 0, 320, 160)
            val replacement = EmailHtmlView.prepare(owner.get(), "<p>Direct replacement</p>", 320, 160, false)
            var oldCallbacks = 0
            view.displayHtmlContent("<p>Previous message</p>", true, null, null) { oldCallbacks++ }
            try {
                // The prior worker has already handed its first frame to the UI queue.
                check(posted.await(5, TimeUnit.SECONDS))
                view.setDocument(replacement, emptyMap())
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(view.descendants.filterIsInstance<TextView>().any { "Direct replacement" in it.text.toString() }).isTrue()
                assertThat(oldCallbacks == 0).isTrue()
            } finally {
                view.clearMessage()
            }
        }
    }

    @Test fun uncontendedOpeningAndRebindingDoNotNeedPictureWork() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val view = MessageBodyView(owner.get())
            owner.get().setContentView(view)
            view.layout(0, 0, 320, 160)
            val sources = listOf(
                "<p>Plain receipt</p>" to "Plain receipt",
                "<table><tr><td>Deployment is ready</td></tr></table>" to "Deployment is ready",
            )
            repeat(4) { pass ->
                for ((html, expected) in sources) {
                    var complete = false
                    val start = System.nanoTime()
                    view.displayHtmlContent(html, true, null, { error("Unexpected remote image read") }) {
                        error -> check(error == null); complete = true
                    }
                    check(pump { complete })
                    assertThat(view.descendants.filterIsInstance<TextView>().any { expected in it.text.toString() }).isTrue()
                    println("notificationUncontendedBodyMs=" + (System.nanoTime() - start) / 1_000_000.0 + " pass=$pass source=$expected")
                }
            }
            view.clearMessage()
        }
    }

    private fun pump(millis: Long = 5_000, ready: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return true
            Thread.sleep(2)
        } while (System.nanoTime() < end)
        return false
    }
}
