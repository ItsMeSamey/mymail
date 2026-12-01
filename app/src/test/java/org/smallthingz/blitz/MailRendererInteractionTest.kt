package org.smallthingz.blitz

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.ImageSpan
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Runs the AAR's actual Android projection decoder, text/image widgets, accessibility and Canvas.
 * The small hand-authored v2 projection stands in for the Android-only JNI CSS stage on Linux.
 * NativeMailBodyAccessibilityTest separately starts from HTML through the actual JNI entry on Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MailRendererInteractionTest {
    @Test fun lightNativeRunCanSelectCopyAndStillActivateTheInlineLink() = exercise(false, 1f)
    @Test fun darkNativeRunKeepsLoadedImageAltAndWrapsAtDoubleTextSize() = exercise(true, 2f)

    private fun exercise(dark: Boolean, fontScale: Float) {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val activity = owner.get()
            val config = Configuration(activity.resources.configuration).apply { this.fontScale = fontScale }
            val context = activity.createConfigurationContext(config)
            val background = if (dark) Color.rgb(21, 22, 28) else Color.WHITE
            val foreground = if (dark) Color.WHITE else Color.rgb(26, 26, 29)
            val view = EmailHtmlView(context)
            activity.setContentView(view)
            val tree = ViewTree.read(projectedFixture(foreground, background))
            val ctor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val doc = ctor.apply { isAccessible = true }.newInstance(tree, 320)
            val target = "https://example.invalid/itinerary"
            val opened = mutableListOf<String>()
            view.setLinkListener { opened += it }
            view.setDocument(doc, emptyMap())
            fun label() = view.descendants.filterIsInstance<TextView>().single()
            assertThat(label().text.toString().contains("Boarding pass")).isTrue()
            val png = ByteArrayOutputStream().use { stream ->
                val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.rgb(37, 130, 86))
                try { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) } finally { bitmap.recycle() }
                stream.toByteArray()
            }
            view.setDocument(doc, mapOf("cid:boarding" to png))
            val beforeImages = label()
            beforeImages.requestFocus()
            val position = beforeImages.text.toString().indexOf("Tuesday")
            val selected = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position + 7)
            }
            assertThat(beforeImages.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selected)).isTrue()
            // Real image decode has been scheduled by setDocument(). Drain its posted update after selecting.
            finishImageWorker(view)
            assertThat(label()).isSameInstanceAs(beforeImages)
            assertThat(label().selectionStart).isEqualTo(position)
            assertThat(label().selectionEnd).isEqualTo(position + 7)
            view.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, 320, view.measuredHeight)
            val text = label()
            val contents = text.text as Spanned
            val image = contents.getSpans(0, contents.length, ImageSpan::class.java).single()
            val link = contents.getSpans(0, contents.length, ClickableSpan::class.java).single()
            // Copy the selection that survived image completion. Android returns false for a repeated
            // set-selection action that would only reapply the same range.
            assertThat(text.onTextContextMenuItem(android.R.id.copy)).isTrue()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("Tuesday")
            val frameDir = System.getProperty("mail.renderer.frames") ?: System.getenv("MAIL_RENDERER_FRAMES")
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(background)
                view.draw(Canvas(bitmap))
                if (frameDir != null) {
                    File(frameDir).mkdirs()
                    val name = if (dark) "native-body-dark-2x.png" else "native-body-light.png"
                    File(frameDir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertThat(pixels.count { it == foreground } > 20).isTrue()
            } finally { bitmap.recycle() }
            assertThat(text.isTextSelectable).isTrue()
            assertThat(contents.subSequence(contents.getSpanStart(image), contents.getSpanEnd(image)).toString())
                .isEqualTo("Boarding pass")
            val node = text.createAccessibilityNodeInfo()
            assertThat(node.text.toString().contains("Boarding pass")).isTrue()
            assertThat(node.text.toString().contains("東京")).isTrue()
            assertThat(text.textSize >= 15f * fontScale).isTrue()
            assertThat(text.lineCount > 1).isTrue()
            link.onClick(text)
            assertThat(opened).isEqualTo(listOf(target))
            view.clearDocument()
            assertThat((view as ViewGroup).childCount).isEqualTo(0)
        }
    }

    @Test fun selectedDocumentRejectsAnAlreadyDecodedRetiredPicture() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val view = EmailHtmlView(owner.get())
            owner.get().setContentView(view)
            val tree = ViewTree.read(projectedFixture(Color.BLACK, Color.WHITE))
            val constructor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val first = constructor.apply { isAccessible = true }.newInstance(tree, 320)
            val next = constructor.newInstance(tree, 320)
            val png = ByteArrayOutputStream().use { bytes ->
                val bitmap = Bitmap.createBitmap(2048, 32, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                } finally { bitmap.recycle() }
                bytes.toByteArray()
            }
            val batch = MailImageBatch(first, 1f, true)
            val mainError = runCatching { batch.decode(1, png) }.exceptionOrNull()
            assertThat(mainError is IllegalStateException).isTrue()
            var actualWorker: Thread? = null
            var decoded = false
            view.work.submit {
                actualWorker = Thread.currentThread()
                decoded = batch.decode(1, png)
            }
            worker(view).get(10, TimeUnit.SECONDS)
            assertThat(actualWorker !== Looper.getMainLooper().thread).isTrue()
            assertThat(decoded).isTrue()
            val picture = checkNotNull(batch.pictures[1])
            assertThat(picture.naturalWidth).isEqualTo(2048)
            assertThat(picture.bitmap.width in 320 until 640).isTrue()
            assertThat(picture.bitmap.getPixel(0, 0)).isEqualTo(Color.BLUE)
            view.setDocument(first, mapOf("cid:boarding" to png))
            // Make the old UI callback genuinely ready before publishing the replacement.
            worker(view).get(10, TimeUnit.SECONDS)
            view.setDocument(next, emptyMap())
            shadowOf(Looper.getMainLooper()).idle()
            val text = view.descendants.filterIsInstance<TextView>().single().text as Spanned
            assertThat(text.getSpans(0, text.length, ImageSpan::class.java).isEmpty()).isTrue()
            assertThat(text.toString().contains("Boarding pass")).isTrue()
        }
    }

    @Test fun busySharedQueueEventuallyPaintsAllNewsletterIconsAndDropsRetiredWork() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val active = CountDownLatch(2)
            val release = CountDownLatch(1)
            val fillers = List(18) { MailRenderWork() }
            val icons = 24
            val tree = ViewTree.read(projectedFixture(Color.BLACK, Color.WHITE, icons + 1))
            val constructor = EmailHtmlView.Document::class.java.getDeclaredConstructor(ViewTree::class.java, Integer.TYPE)
            val doc = constructor.apply { isAccessible = true }.newInstance(tree, 320)
            val bytes = ByteArrayOutputStream().use { out ->
                val icon = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                try {
                    icon.eraseColor(Color.GREEN)
                    check(icon.compress(Bitmap.CompressFormat.PNG, 100, out))
                } finally { icon.recycle() }
                out.toByteArray()
            }
            val pictures = (1..icons).associate { id ->
                (if (id == 1) "cid:boarding" else "cid:stop-" + id.toString().padStart(2, '0')) to bytes
            }
            val current = EmailHtmlView(owner.get())
            val retired = EmailHtmlView(owner.get())
            owner.get().setContentView(current)
            fun loaded(view: EmailHtmlView): Int = view.descendants.filterIsInstance<TextView>().sumOf {
                val text = it.text as Spanned
                text.getSpans(0, text.length, ImageSpan::class.java).size
            }
            try {
                fillers.take(2).forEach { it.submit { active.countDown(); release.await(20, TimeUnit.SECONDS) } }
                check(active.await(5, TimeUnit.SECONDS))
                fillers.drop(2).forEach { it.submit { } }
                current.setDocument(doc, pictures)
                retired.setDocument(doc, pictures)
                assertThat(ReflectionHelpers.getField<Runnable?>(current.work, "retry") != null).isTrue()
                retired.clearDocument()
                release.countDown()
                val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
                while (loaded(current) < icons && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110))
                    Thread.sleep(5)
                }
                assertThat(loaded(current)).isEqualTo(icons)
                // The last requested CID is missing. Its authored alternative survives finalization.
                assertThat(current.descendants.filterIsInstance<TextView>().any {
                    it.text.toString().contains("Stop ${icons + 1}")
                }).isTrue()
                assertThat(loaded(retired)).isEqualTo(0)
                assertThat(ReflectionHelpers.getField<Any?>(current, "activeLayout") == null).isTrue()
                assertThat(ReflectionHelpers.getField<Runnable?>(retired.work, "retry") == null).isTrue()
            } finally {
                release.countDown()
                fillers.forEach { it.cancel() }
                current.clearDocument()
                retired.clearDocument()
            }
        }
    }

    private fun worker(view: EmailHtmlView): Future<*> = ReflectionHelpers.getField(view.work, "pending")

    private fun finishImageWorker(view: EmailHtmlView) {
        worker(view).get(10, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun projectedFixture(color: Int, background: Int, icons: Int = 1): ByteArray {
        fun DataOutputStream.utf8(value: String) {
            val bytes = value.toByteArray()
            writeInt(bytes.size)
            write(bytes)
        }
        fun DataOutputStream.text(value: String) { writeByte(1); utf8(value) }
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use {
            with(it) {
                writeByte(0x80 or ViewTree.BLOCK)
                writeByte(0)
                // Root has a complete computed style. Children inherit it via the zero-mask form.
                write(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x1f))
                writeShort(0); writeShort(0)
                writeInt(color); writeInt(background); writeInt(0)
                listOf(16f, 400f, Float.NaN, 0f, 0f, 0f, 0f, 12f, 12f, 12f, 12f, Float.NaN,
                    Float.NaN, 0f).forEach(::writeFloat)
                writeShort(4 + icons)
                text("Tuesday · 東京 · שלום. Your current itinerary includes ")
                writeByte(0x90 or ViewTree.INLINE); writeByte(8)
                utf8("https://example.invalid/itinerary"); writeByte(0); writeShort(1); text("platform details")
                text(". Arrive with your ")
                writeByte(0xa0 or ViewTree.INLINE); writeByte(6); writeShort(1); utf8("Boarding pass")
                writeByte(0); writeShort(0)
                text(" and a valid ticket.")
                for (id in 2..icons) {
                    writeByte(0xa0 or ViewTree.INLINE); writeByte(6); writeShort(id); utf8("Stop $id")
                    writeByte(0); writeShort(0)
                }
            }
        }
        return ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use {
                it.writeByte(2); it.writeInt(5 + body.size()); body.writeTo(it)
                it.writeShort(0); it.writeShort(icons); it.utf8("cid:boarding")
                for (id in 2..icons) it.utf8("cid:stop-" + id.toString().padStart(2, '0'))
            }
        }.toByteArray()
    }
}
