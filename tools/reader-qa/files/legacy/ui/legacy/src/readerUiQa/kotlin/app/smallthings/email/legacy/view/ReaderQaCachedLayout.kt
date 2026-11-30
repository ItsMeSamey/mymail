package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import java.io.DataInputStream
import java.io.InputStream
import java.security.MessageDigest
import org.koin.core.context.GlobalContext

/** Compiled only into the opt-in validation reader UI library variant. */
object ReaderQaCachedLayout {
    private const val URL = "https://image.example.invalid/swatch.png"
    private const val UID = "cached-remote-layout"
    private const val PNG_BYTES = 100
    private const val PNG_SHA256 = "fb97a91dd8ec8793a5df017bb7d2cff6e8581055ce2760cf169efcc1138f29ed"

    fun seed(context: Context, message: LocalMessage, ownsRow: () -> Boolean, current: () -> Boolean): String {
        check(context.packageName == "app.smallthings.email.readerqa.validation832e" && ownsRow())
        check(message.uid == UID && message.messageId == "<cached-remote-layout@example.invalid>" &&
            message.subject == "Cached remote layout" && message.isMimeType("text/html"))
        val fixture = context.assets.open("reader-fixtures/$UID.eml").use { MimeMessage.parseMimeMessage(it, false) }
        fun bodyText(msg: MimeMessage) = MimeUtility.decodeBody(msg.body).use {
            // The complete known fixture fits in this buffer. Reject trailing data.
            val data = ByteArray(1024)
            var size = 0
            while (size < data.size) {
                val n = it.read(data, size, data.size - size)
                if (n < 0) break
                size += n
            }
            check(size < data.size)
            String(data, 0, size, Charsets.UTF_8).replace("\r\n", "\n").trimEnd('\n')
        }
        check(bodyText(message) == bodyText(fixture))
        val swatch = context.assets.open("reader-fixtures/card-no-scheme.eml").use { MimeMessage.parseMimeMessage(it, false) }
        val part = (swatch.body as Multipart).bodyParts.single { it.contentId == "swatch@example.invalid" }
        check(part.isMimeType("image/png"))
        val png = MimeUtility.decodeBody(part.body).use(::readPng)
        val koin = GlobalContext.get()
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val extractor = koin.get<MessageViewInfoExtractorFactory>()
            .create(koin.get<MessageReaderHtmlSettingsProvider>().create()).forReader().forHtmlDisplayOnly()
        val owner = checkNotNull(extractor.beginReaderDocument(message, generation))
        val info = extractor.extractMessageForView(message, null, false, owner)
        val before = checkNotNull(ReaderImagePlan.prepare(context, info, generation, allowNetwork = true))
        val document = before.document
        check(document.imageUrls == setOf(URL) && before.currentFor(info))
        val cache = ReaderImageStore.from(context).cache
        fun verifyEntry() {
            val entry = checkNotNull(cache.read(document.messageKey, URL))
            entry.stream.use { check(entry.mimeType == "image/png" && readPng(it).contentEquals(png)) }
            val after = checkNotNull(ReaderImagePlan.prepare(context, info, generation, allowNetwork = false))
            check(after.allExternalImagesCached && after.document.imageUrls == setOf(URL) &&
                after.document.cachedAliases.values.single() == URL)
            val alias = "cid:${after.document.cachedAliases.keys.single()}"
            val first = after.cacheOnlySource.indexOf(alias)
            check(first >= 0 && after.cacheOnlySource.lastIndexOf(alias) > first && URL !in after.cacheOnlySource)
        }
        if (cache.contains(document.messageKey, URL)) {
            verifyEntry()
            check(ownsRow() && before.currentFor(info))
            return "already-seeded"
        }
        check(ownsRow() && before.currentFor(info))
        checkNotNull(cache.writer(document.messageKey, URL, "image/png", PNG_BYTES.toLong())).use { writer ->
            check(writer.append(png, 0, png.size) && ownsRow())
            check(writer.finish { current() && before.currentFor(info) })
        }
        verifyEntry()
        return "seeded"
    }

    private fun readPng(input: InputStream): ByteArray {
        val bytes = ByteArray(PNG_BYTES)
        DataInputStream(input).readFully(bytes)
        check(input.read() == -1)
        check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == PNG_SHA256)
        return bytes
    }
}
