package app.smallthings.email.visual

import android.graphics.Bitmap
import android.util.Base64
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext

internal object ReaderTileFixture {
    const val subject = "Local synthetic tile diagnostic"
    const val marker = "Owned tile marker for the moving reader"
    fun seed(session: HomeOverviewVisualFixtures.Session) {
        session.assertOwnedAccountsOnly()
        val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
        val uid = "qa-scroll-pixels"
        check(uid !in folder.getMessageServerIds())
        val image = ReaderTilePixels.marker()
        val data = try {
            ByteArrayOutputStream().use { stream ->
                check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
                Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            }
        } finally { image.recycle() }
        val wire = listOf(
            "From: fixture@example.invalid", "To: reader@example.invalid", "Subject: $subject",
            "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <$uid@example.invalid>", "MIME-Version: 1.0",
            "Content-Type: multipart/related; boundary=tile", "", "--tile", "Content-Type: text/html; charset=utf-8", "",
            """<html><body><p>$marker</p><img width="100%" style="width:100%;height:auto" src="cid:tile@example.invalid"></body></html>""",
            "--tile", "Content-Type: image/png", "Content-ID: <tile@example.invalid>", "Content-Disposition: inline",
            "Content-Transfer-Encoding: base64", "", data.chunked(76).joinToString("\r\n"), "--tile--", "",
        ).joinToString("\r\n")
        val message = wire.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
        runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
        check(uid in folder.getMessageServerIds())
    }
}
