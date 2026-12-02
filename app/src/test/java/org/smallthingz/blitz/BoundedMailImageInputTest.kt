package org.smallthingz.blitz

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoundedMailImageInputTest {
    private val maxImage = 8 * 1024 * 1024
    private val messageBudget = 16 * 1024 * 1024
    private val imageType = MessageBodyView::class.java.declaredClasses.single { it.simpleName == "Images" }
    private val makeImages = imageType.declaredConstructors.single().apply { isAccessible = true }
    private val loadImage = imageType.getDeclaredMethod("load", Integer.TYPE, java.lang.Boolean.TYPE).apply { isAccessible = true }

    @Test fun boundedNonSeekableReadsKeepPlatformPixelsAcrossRasterFormats() = withReader { context ->
        for (name in listOf("rgb.png", "alpha.png", "oriented.jpg", "animated.gif")) {
            val bytes = fixture(name)
            val expected = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            val stream = Chunks(bytes, bytes.size, 13)
            val image = context.images(stream)
            try {
                val actual = checkNotNull(context.read(image))
                try {
                    assertThat(actual.width).isEqualTo(expected.width)
                    assertThat(actual.height).isEqualTo(expected.height)
                    for (y in 0 until actual.height) for (x in 0 until actual.width) {
                        assertThat(actual.getPixel(x, y)).isEqualTo(expected.getPixel(x, y))
                    }
                    assertThat(stream.position).isEqualTo(bytes.size)
                    assertThat(stream.closes).isEqualTo(1)
                    assertThat(context.charged(image)).isEqualTo(bytes.size)
                    assertThat(context.scratchBytes(image)).isEqualTo(8192)
                } finally { actual.recycle() }
            } finally { expected.recycle() }
        }
    }

    @Test fun decoderUsesOnlyTheValidPrefixEvenWhenUnusedCapacityContainsACompleteImage() = withReader { context ->
        val encoded = fixture("rgb.png")
        val backing = encoded.copyOf(maxImage + 7)
        val overload = MailImageBatch::class.java.declaredMethods.singleOrNull {
            it.name == "decode" && it.parameterCount == 3
        }?.apply { isAccessible = true }
        // 05 receives this prefix as an exact array from ByteArrayOutputStream.toByteArray().
        fun decode(length: Int): Boolean {
            val batch = MailImageBatch(context.document, 1f, true)
            val result = context.onWorker {
                if (overload != null) overload.invoke(batch, 1, backing, length) as Boolean
                else length in 1..maxImage && length <= backing.size && batch.decode(1, backing.copyOf(length))
            }
            batch.pictures[1]?.bitmap?.recycle()
            return result
        }
        assertThat(decode(encoded.size)).isTrue()
        for (length in listOf(-1, 0, 2, maxImage + 1, backing.size + 1)) {
            assertThat(decode(length)).isEqualTo(false)
        }
    }

    @Test fun limitsErrorsAndInterruptedReadsCloseWithoutPublishingAPicture() = withReader { context ->
        val png = fixture("alpha.png")
        val exact = Chunks(png, maxImage, 4093)
        val accepted = context.images(exact)
        checkNotNull(context.read(accepted)).recycle()
        assertThat(exact.closes).isEqualTo(1)
        assertThat(context.charged(accepted)).isEqualTo(maxImage)
        for (stream in listOf(
            Chunks(png, maxImage + 1, 8192),
            Chunks(png, png.size, 7, failAt = 14),
            Chunks(png, png.size, 7, interruptAt = 14),
            Chunks(byteArrayOf(), 0, 13),
        )) {
            val image = context.images(stream)
            assertThat(context.read(image)).isEqualTo(null)
            assertThat(stream.closes).isEqualTo(1)
            assertThat(context.charged(image)).isEqualTo(0)
        }
        val malformed = Chunks(byteArrayOf(1, 2, 3, 4), 75_131, 17)
        val image = context.images(malformed)
        assertThat(context.read(image)).isEqualTo(null)
        assertThat(malformed.closes).isEqualTo(1)
        assertThat(context.charged(image)).isEqualTo(75_131)
    }

    @Test fun streamedImageAllocationGrowsOnlyWithItsBoundedWorkingBuffer() = withReader { context ->
        val png = fixture("rgb.png")
        val small = 128 * 1024
        val large = 1024 * 1024
        val manager = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val bean = Class.forName("com.sun.management.ThreadMXBean")
        check(bean.getMethod("isThreadAllocatedMemorySupported").invoke(manager) == true)
        if (bean.getMethod("isThreadAllocatedMemoryEnabled").invoke(manager) != true) {
            bean.getMethod("setThreadAllocatedMemoryEnabled", java.lang.Boolean.TYPE).invoke(manager, true)
        }
        val allocated = bean.getMethod("getCurrentThreadAllocatedBytes")
        fun measure(size: Int): Long {
            // Both inputs share one complete PNG. Its decoder ignores these legal trailing bytes equally.
            val stream = Chunks(png, size, 8192)
            val image = context.images(stream)
            return context.onWorker {
                val start = allocated.invoke(manager) as Long
                loadImage.invoke(image, 1, false)
                val delta = (allocated.invoke(manager) as Long) - start
                checkNotNull(context.picture(image)).recycle()
                check(context.charged(image) == size && stream.closes == 1)
                delta
            }
        }
        repeat(2) { measure(small); measure(large) }
        val smallSamples = mutableListOf<Long>()
        val largeSamples = mutableListOf<Long>()
        repeat(5) { i ->
            if (i % 2 == 0) { smallSamples += measure(small); largeSamples += measure(large) }
            else { largeSamples += measure(large); smallSamples += measure(small) }
        }
        val increase = largeSamples.sorted()[2] - smallSamples.sorted()[2]
        println("image allocation sizes=$small,$large small=$smallSamples large=$largeSamples increase=$increase")
        // Doubling the accumulator allocates about two bytes per additional encoded byte.
        // A final exact copy raises the slope to three for the same six decoded pixels.
        assertThat(increase < (large - small) * 5L / 2L).isTrue()
    }

    private fun withReader(check: (Context) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val tree = ViewTree.read(MailRendererInteractionTest().projectedFixture(Color.BLACK, Color.WHITE))
            val document = EmailHtmlView.Document(tree, 320, "")
            val reader = MessageBodyView(owner.get())
            val context = Context(reader, document)
            try { check(context) } finally { reader.clearMessage(); context.worker.shutdownNow() }
        }
    }

    private inner class Context(val reader: MessageBodyView, val document: EmailHtmlView.Document) {
        val worker = Executors.newSingleThreadExecutor()
        fun images(stream: InputStream): Any {
            reader.displayHtmlContent("<p>prefix fixture</p>", true, { stream }, null, null)
            val request = ReflectionHelpers.getField<Any>(reader, "message")
            return makeImages.newInstance(request, document, 1f, true)
        }
        fun <T> onWorker(block: () -> T): T = worker.submit<T> {
            try { block() } finally { Thread.interrupted() }
        }.get(15, TimeUnit.SECONDS)
        fun read(image: Any): Bitmap? = onWorker { loadImage.invoke(image, 1, false); picture(image) }
        fun picture(image: Any): Bitmap? = ReflectionHelpers.getField<MailImageBatch>(image, "decoded").pictures[1]?.bitmap
        fun charged(image: Any) = messageBudget - ReflectionHelpers.getField<Int>(image, "remaining")
        fun scratchBytes(image: Any) = ReflectionHelpers.getField<ByteArray>(image, "buffer").size
    }

    private class Chunks(
        private val prefix: ByteArray,
        private val total: Int,
        private val chunk: Int,
        private val failAt: Int = -1,
        private val interruptAt: Int = -1,
    ) : InputStream() {
        var position = 0
        var closes = 0
        override fun markSupported() = false
        override fun read(): Int = error("Expected bounded bulk input")
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            check(closes == 0)
            if (position == total) return -1
            if (position == failAt) throw IOException("Synthetic attachment interrupted")
            if (position == interruptAt) Thread.currentThread().interrupt()
            val count = minOf(total - position, length, chunk)
            val fromPrefix = minOf(count, (prefix.size - position).coerceAtLeast(0))
            if (fromPrefix != 0) prefix.copyInto(buffer, offset, position, position + fromPrefix)
            if (fromPrefix < count) java.util.Arrays.fill(buffer, offset + fromPrefix, offset + count, 0.toByte())
            position += count
            return count
        }
        override fun close() { closes++ }
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/reader/encoded-range/$name")).use { it.readBytes() }
}
