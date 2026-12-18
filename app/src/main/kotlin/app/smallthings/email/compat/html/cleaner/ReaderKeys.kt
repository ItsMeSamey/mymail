package app.smallthings.email.compat.html.cleaner

import app.smallthings.email.backend.MailNativeLibrary
import java.security.MessageDigest

/** Fresh platform SHA provider per call. Nothing is retained across account or cache generations. */
internal object ReaderKeys {
    init { MailNativeLibrary.load() }
    private fun sha() = MessageDigest.getInstance("SHA-256")

    fun path(account: String, folder: Long? = null, id: Long = 0, uid: String? = null) =
        pathV1(sha(), account, folder != null, folder ?: 0L, id, uid)

    fun content(source: String) = contentV1(sha(), source)

    fun projected(name: String, format: Int, revision: Long, owner: ReaderHtmlCache.ProjectionOwner,
                  style: ReaderHtmlCache.ProjectionStyle, source: String) =
        projectedV1(sha(), name, format, revision, owner.rootPart, owner.zoom, owner.fit, style.dark,
            style.original, style.background, style.ink, style.muted, style.link, style.quote, style.canvas, source)

    fun canonical(name: String, revision: Long, root: Long, policy: HtmlDisplayPolicy, sourceDigest: String) =
        canonicalV1(sha(), name, revision, root, policy.head, policy.generatedPrefix, policy.classes.toTypedArray(), sourceDigest)

    private external fun pathV1(sha: MessageDigest, account: String, hasFolder: Boolean, folder: Long,
                                id: Long, uid: String?): String
    private external fun contentV1(sha: MessageDigest, source: String): String
    private external fun projectedV1(sha: MessageDigest, name: String, format: Int, revision: Long, root: Long,
        zoom: Int, fit: Boolean, dark: Boolean, original: Boolean, background: Int, ink: Int, muted: Int, link: Int,
        quote: String, canvas: String, source: String): ByteArray
    private external fun canonicalV1(sha: MessageDigest, name: String, revision: Long, root: Long, head: String,
        prefix: String?, classes: Array<String>, sourceDigest: String): ByteArray
}
