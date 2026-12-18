package org.smallthingz.blitz

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import app.smallthings.email.legacy.view.ReaderImageCache
import app.smallthings.email.legacy.view.ReaderImageResolver
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.Future
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawableMailImageReadsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun stoppedReaderOpensOnlySourcesWithDrawableOccurrencesAndKeepsTheMountedReader() {
        val shared = "cid:also-visible"
        val document = documentAt(320)
        val png = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val opened = mutableListOf<String>()
        val provider = MessageBodyView.ImageProvider { source ->
            opened += source
            if (source == shared) png.inputStream() else ByteArray(512 * 1024).inputStream()
        }
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner ->
            val view = EmailHtmlView(owner.get())
            owner.get().setContentView(view)
            view.displayDocument(document, null)
            val body = view.getChildAt(0)
            // Use the real reader request and image batch after the Android-only JNI layout stage.
            val requestOwner = MessageBodyView(owner.get())
            requestOwner.displayHtmlContent("<p>fixture</p>", true, provider, provider, null)
            val request = ReflectionHelpers.getField<Any>(requestOwner, "message")
            val imagesClass = MessageBodyView::class.java.declaredClasses.single { it.simpleName == "Images" }
            val images = imagesClass.declaredConstructors.single().apply { isAccessible = true }
                .newInstance(request, document, 1f, true)
            val load = imagesClass.getDeclaredMethod("load", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val worker = Executors.newSingleThreadExecutor()
            try {
                owner.pause().stop()
                worker.submit {
                    for (id in 1 until document.images.size) load.invoke(images, id, false)
                }.get(10, TimeUnit.SECONDS)
                // Consent admission stays exactly the same, and a later grant can consume the pending ID.
                assertThat(ReflectionHelpers.getField<Int>(images, "deferredCount")).isEqualTo(1)
                val deferred = ReflectionHelpers.getField<CharArray>(images, "deferred")[0].code
                worker.submit { load.invoke(images, deferred, true) }.get(10, TimeUnit.SECONDS)
                owner.restart().start().resume()
                val decoded = ReflectionHelpers.getField<MailImageBatch>(images, "decoded")
                view.updatePictures(document, decoded.pictures)
                val visible = view.descendants.filterIsInstance<TextView>().mapNotNull { it.text as? Spanned }.toList()
                assertThat(view.getChildAt(0)).isSameInstanceAs(body)
                val text = visible.joinToString { it.toString() }
                assertThat(text).contains("inline alternative")
                assertThat(text).contains("visible alternative")
                assertThat(visible.sumOf { it.getSpans(0, it.length, ImageSpan::class.java).size }).isEqualTo(1)
                val readBytes = 16 * 1024 * 1024 - ReflectionHelpers.getField<Int>(images, "remaining")
                println("image fixture provider calls=${opened.size} chargedBytes=$readBytes visibleBytes=${png.size}")
                assertThat(opened).containsExactly(shared)
                assertThat(readBytes).isEqualTo(png.size)
            } finally {
                worker.shutdownNow()
                requestOwner.clearMessage()
                view.clearDocument()
            }
        }
    }

    @Test fun viewportChangeMakesTheSameApprovedUrlDrawableAndRebindingRevokesTheOldOwner() {
        val url = "https://example.invalid/responsive"
        val png = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQb3r8HwAErAJ8/twQVwAAAABJRU5ErkJggg==",
        )
        val html = fixture("source.html").decodeToString()
        val domHash = MessageDigest.getInstance("SHA-256").digest(MailDom.parse(html)).toHexString()
        assertThat(domHash).isEqualTo("c435e23c049fd805cbb4c17ccbe901f0f79d9fe6f73c3e2f24c053dc46a20e49")
        ReaderImageCache(temp.newFolder(), 16_384).use { cache ->
            val writer = checkNotNull(cache.writer("selected", url, "image/png", png.size.toLong()))
            check(writer.append(png, 0, png.size) && writer.finish { true })
            val calls = mutableListOf<String>()
            val selected = ReaderImageResolver({ cache }, { "selected" }) { error("Warm source must use the cache") }
            val rebound = ReaderImageResolver({ cache }, { "different" }) { error("Denied source reached the network") }
            selected.activate()
            rebound.activate()
            try {
                Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner ->
                    val view = MessageBodyView(owner.get())
                    owner.get().setContentView(view)
                    val inline = MessageBodyView.ImageProvider { null }
                    fun bind(key: String, resolver: ReaderImageResolver) {
                        view.clearMessage()
                        // Capture a normal request without asking the Linux VM to load Android JNI.
                        val holder = MessageBodyView(owner.get())
                        holder.displayHtmlContent(html, true, inline, { source ->
                            calls += key
                            resolver.openNativePicture(source)
                        }, null)
                        ReflectionHelpers.setField(view, "message", ReflectionHelpers.getField<Any>(holder, "message"))
                    }
                    bind("selected", selected)
                    supplyResolvedDocument(view, documentAt(320))
                    assertThat(calls.isEmpty()).isTrue()
                    view.showPictures()
                    drain(view)
                    assertThat(calls.isEmpty()).isTrue()
                    supplyResolvedDocument(view, documentAt(480))
                    assertThat(calls).containsExactly("selected")
                    assertThat(painted(view)).isEqualTo(1)

                    bind("different", rebound)
                    selected.retire()
                    supplyResolvedDocument(view, documentAt(480))
                    assertThat(calls).containsExactly("selected")
                    assertThat(painted(view)).isEqualTo(0)
                    assertThat(cache.contains("different", url)).isEqualTo(false)
                    view.clearMessage()
                }
            } finally {
                selected.retire()
                rebound.retire()
            }
        }
    }

    // Resume the stock Android pipeline immediately after render_dom returned its real viewport-specific bytes.
    private fun supplyResolvedDocument(view: MessageBodyView, doc: EmailHtmlView.Document) {
        val type = MessageBodyView::class.java
        val request = ReflectionHelpers.getField<Any>(view, "message")
        // The Linux host supplies the same result Android would compute for the actual new width.
        ReflectionHelpers.setField(view, "message", null)
        view.layoutParams = android.widget.FrameLayout.LayoutParams(doc.widthPx, 640)
        val exact = android.view.View.MeasureSpec.EXACTLY
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(doc.widthPx, exact),
            android.view.View.MeasureSpec.makeMeasureSpec(640, exact))
        view.layout(0, 0, doc.widthPx, 640)
        check(view.width == doc.widthPx)
        ReflectionHelpers.setField(view, "widthUsed", doc.widthPx)
        ReflectionHelpers.setField(view, "message", request)
        val generation = ReflectionHelpers.getField<Long>(view, "generation")
        val allowRemote = ReflectionHelpers.getField<Boolean>(view, "picturesAllowed")
        val frameType = type.declaredClasses.single { it.simpleName == "FirstFrame" }
        val frame = frameType.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(view, request, doc, generation, null, null) as Runnable
        val loadPictures = type.declaredMethods.single { it.name == "loadPictures" }.apply { isAccessible = true }
        view.work.submit { loadPictures.invoke(view, request, doc, generation, frame, allowRemote, true) }
        frame.run()
        drain(view)
    }

    private fun drain(view: MessageBodyView) {
        ReflectionHelpers.getField<Future<*>>(view.work, "pending").get(10, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun painted(view: MessageBodyView): Int = view.descendants.filterIsInstance<TextView>().sumOf {
        val text = it.text as? Spanned
        text?.getSpans(0, text.length, ImageSpan::class.java)?.size ?: 0
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/reader/drawable-image/$name")).use { it.readBytes() }

    private fun documentAt(width: Int) = EmailHtmlView.Document(ViewTree.read(fixture("$width.bin")), width, "")
}
