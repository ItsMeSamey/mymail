package app.smallthings.email.compat.feature.migration.qrcode.domain.usecase

import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class QrCodeAnalyzerTest {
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
}
