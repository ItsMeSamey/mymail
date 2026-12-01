package app.smallthings.email.compat.feature.migration.qrcode.domain.usecase

import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class QrCodeAnalyzerTest {
    @Test
    fun `decodes successive padded frames and a resized frame without reusing old pixels`() {
        val decoded = mutableListOf<String>()
        var closed = 0
        val analyzer = QrCodeAnalyzer { decoded += it }

        analyzer.analyze(paddedFrame("first", 96, 16) { closed++ })
        analyzer.analyze(paddedFrame("second", 96, 16) { closed++ })
        analyzer.analyze(paddedFrame("resized", 120, 8) { closed++ })

        assertEquals(listOf("first", "second", "resized"), decoded)
        assertEquals(3, closed)
    }

    @Test
    fun `a failed frame still releases its CameraX proxy exactly once`() {
        val failure = IllegalStateException("Synthetic unreadable frame")
        var closeCount = 0
        val image = Proxy.newProxyInstance(
            ImageProxy::class.java.classLoader,
            arrayOf(ImageProxy::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlanes" -> throw failure
                "close" -> {
                    closeCount++
                    null
                }

                else -> error("Unexpected image access: " + method.name)
            }
        } as ImageProxy
        val analyzer = QrCodeAnalyzer { error("Unreadable frame must not produce a QR code") }

        val actual = assertFailsWith<IllegalStateException> { analyzer.analyze(image) }

        assertSame(failure, actual)
        assertEquals(1, closeCount)
    }

    private fun paddedFrame(text: String, width: Int, rowPadding: Int, onClose: () -> Unit): ImageProxy {
        val image = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, width)
        val paddedRowStride = width + rowPadding
        val prefix = 7
        val bytes = ByteBuffer.allocateDirect(prefix + paddedRowStride * width)
        bytes.position(prefix)
        repeat(width) { row ->
            repeat(width) { column ->
                bytes.put(if (image[column, row]) 0.toByte() else 0xff.toByte())
            }
            repeat(rowPadding) { bytes.put(0.toByte()) }
        }
        bytes.position(prefix)
        val plane = object : ImageProxy.PlaneProxy {
            override val buffer: ByteBuffer = bytes
            override val rowStride: Int = paddedRowStride
            override val pixelStride: Int = 1
        }
        return Proxy.newProxyInstance(ImageProxy::class.java.classLoader, arrayOf(ImageProxy::class.java)) { _, method, _ ->
            when (method.name) {
                "getWidth", "getHeight" -> width
                "getPlanes" -> arrayOf(plane)
                "close" -> onClose()
                else -> error("Unexpected image access: " + method.name)
            }
        } as ImageProxy
    }
}
