package app.smallthings.email.readerdiagnostic

import org.smallthingz.blitz.EmailHtmlView

import java.io.DataOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(className = "org.smallthingz.blitz.EmailHtmlView\$Library", isInAndroidSdk = false)
class DigestCssLibrary {
    companion object {
        @Implementation @JvmStatic fun __staticInitializer__() = Unit
    }
}

@Implements(value = EmailHtmlView::class, isInAndroidSdk = false)
class DigestCssHost : org.robolectric.shadows.ShadowViewGroup() {
    companion object {
        val parts = CopyOnWriteArrayList<Pair<Boolean, Int>>()
        @Implementation @JvmStatic fun nativeRender(dom: ByteArray, width: Float, height: Float, density: Float, dark: Boolean): ByteArray {
            val encoded = java.io.ByteArrayOutputStream()
            DataOutputStream(encoded).use {
                it.writeInt(dom.size)
                it.writeFloat(width)
                it.writeFloat(height)
                it.writeFloat(density)
                it.writeBoolean(dark)
                it.write(dom)
            }
            val packet = encoded.toByteArray()
            val key = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(packet))
            val path = "/reader/native-wire/$key.wire.gz"
            val resource = checkNotNull(DigestCssHost::class.java.getResourceAsStream(path)) { "Missing exact native render fixture $path" }
            val bytes = java.util.zip.GZIPInputStream(resource).use { it.readBytes() }
            val tree = Class.forName("org.smallthingz.blitz.ViewTree")
            val decoded = tree.getDeclaredMethod("read", ByteArray::class.java).apply { isAccessible = true }.invoke(null, bytes)
            val tableParts = tree.getDeclaredField("interactiveTableParts").apply { isAccessible = true }.getInt(decoded)
            parts += dark to tableParts
            return bytes
        }
    }
}
