package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.html.cleaner.ReaderImageSources
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import java.util.UUID

/** Selected display copy and image identities from one exact decoded message. Built on a worker. */
internal class ReaderImagePlan private constructor(
    private val info: MessageViewInfo,
    private val generation: Long,
    val cacheOnlySource: String,
    val allExternalImagesCached: Boolean,
    val document: ReaderImageDocument,
) {
    fun currentFor(value: MessageViewInfo?): Boolean =
        value === info && generation == ReaderHtmlCache.shared.currentGeneration()

    companion object {
        fun eligible(info: MessageViewInfo): Boolean {
            val message = info.message as? LocalMessage ?: return false
            return info.hasExternalImages && info.text != null && info.cryptoResultAnnotation == null &&
                message.databaseId > 0 && message.messagePartId > 0
        }

        fun cacheKey(info: MessageViewInfo): String? {
            if (!eligible(info)) return null
            val message = info.message as LocalMessage
            return ReaderImageDocument.messageKey(
                message.makeMessageReference(), message.databaseId, message.messagePartId, info.text,
            )
        }

        fun prepare(context: Context, info: MessageViewInfo, generation: Long, allowNetwork: Boolean): ReaderImagePlan? {
            if (!eligible(info) || generation != ReaderHtmlCache.shared.currentGeneration()) return null
            return try {
                readPlan(context, info, generation, allowNetwork)
            } catch (_: java.io.IOException) {
                null
            }
        }

        private fun readPlan(context: Context, info: MessageViewInfo, generation: Long, allowNetwork: Boolean): ReaderImagePlan? {
            val source = info.text
            val store = ReaderImageStore.from(context)
            if (!allowNetwork && !store.mayHaveEntries()) return null
            val key = cacheKey(info) ?: return null
            val urls = mutableSetOf<String>()
            val aliases = mutableMapOf<String, String>()
            val cached = mutableMapOf<String, String>()
            val nonce = UUID.randomUUID().toString()
            val prefixAvailable = !source.contains(nonce, ignoreCase = true)
            val rewritten = ReaderImageSources.project(source) { original ->
                val url = ReaderImageDocument.url(original) ?: return@project null
                if (urls.add(url) && prefixAvailable && store.contains(key, url)) {
                    val alias = "reader-$nonce-${aliases.size}"
                    if (info.attachmentResolver?.getAttachmentUriForContentId(alias) == null) {
                        aliases[alias] = url
                        cached[url] = "cid:$alias"
                    }
                }
                cached[url]
            }
            if (urls.isEmpty() || generation != ReaderHtmlCache.shared.currentGeneration()) return null
            return ReaderImagePlan(info, generation, rewritten.html, rewritten.allExternalImagesCached,
                ReaderImageDocument(key, urls, aliases, generation))
        }
    }
}
