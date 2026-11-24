package app.smallthings.email.visual

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.app.common.feature.account.AccountRemover
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ReaderCacheIsolationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @OptIn(ExperimentalUuidApi::class)
    @Test fun reuseAcrossOwnedAccountsAndRefreshContent() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-reuse")
        check(args.getString("visualFixture") == "reader-cache-isolation")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val primary = HomeOverviewVisualFixtures.seed(context)
        val second = AccountId(Uuid.random())
        val ids = setOf(primary.accountId, second)
        fun guard(requireBoth: Boolean = true) {
            VisualFixtureAdapter.assertIsolatedPackage(context)
            val all = manager.findAll()
            check(ids.size == 2 && all.all { it.id in ids })
            if (requireBoth) check(all.map { it.id }.toSet() == ids)
            check(all.all { it.incomingServerSettings.type == "demo" && it.outgoingServerSettings.type == "demo" &&
                it.folderPushMode == FolderMode.NONE && it.folderSyncMode == FolderMode.NONE &&
                it.automaticCheckIntervalMinutes == -1 && it.oAuthState == null })
        }
        try {
            primary.assertOwnedAccountsOnly()
            val account = checkNotNull(manager.findById(primary.accountId))
            manager.createSync(account.copy(id = second, accountNumber = account.accountNumber + 1, name = "Second test mailbox", email = "second@example.invalid",
                profile = account.profile.copy(id = second, name = "Second test mailbox",
                    avatar = AvatarDto(second, AvatarTypeDto.MONOGRAM, "SB", null, null)),
                inboxFolderId = null, autoExpandFolderId = null, isFinishedSetup = false))
            guard()
            runBlocking { koin.get<SpecialLocalFoldersCreator>().createSpecialLocalFolders(second) }
            val backend = koin.get<BackendManager>().getBackend(second)
            check(backend is DemoBackend && !backend.isPushCapable)
            backend.refreshFolderList()
            val inbox = koin.get<LocalStoreProvider>().getInstance(second).getFolder("inbox").also { it.open() }.databaseId
            check(inbox > 0)
            checkNotNull(manager.updateSync(second) { it.copy(inboxFolderId = inbox, autoExpandFolderId = inbox, isFinishedSetup = true) })
            val subjectA = "First owned cache example"
            val subjectB = "Second owned cache example"
            val firstText = "Orchid original body marker"
            val secondText = "Larch other account marker"
            val changedText = "Azure updated body marker"
            val sharedUid = "08-owned-shared-server-uid"
            val attachmentSubject = "Owned attachment fence example"
            val attachmentMarker = "Cedar embedded image marker"
            val attachedName = "qa-document.txt"
            fun store(id: AccountId, subject: String, marker: String, html: Boolean) {
                guard()
                val type = if (html) "text/html" else "text/plain"
                val value = if (html) "<p><strong>" + marker + "</strong></p>" else marker
                val raw = listOf("From: author@example.invalid", "To: reader@example.invalid", "Subject: " + subject,
                    "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <" + id + "@example.invalid>",
                    "MIME-Version: 1.0", "Content-Type: " + type + "; charset=utf-8", "", value).joinToString("\r\n")
                val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = sharedUid }
                val folder = koin.get<BackendStorageFactory>().createBackendStorage(id).getFolder("inbox")
                runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
                check(sharedUid in folder.getMessageServerIds())
            }
            store(primary.accountId, subjectA, firstText, true)
            store(second, subjectB, secondText, false)
            val attachmentUid = "09-owned-attachment"
            val pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAEgAAAAYCAIAAADWASznAAAAQklEQVR4nO3PwRAAIBAAwGMIIIdAU8ghgoMJIYEkrt/OrMDGGbNEy1Xi7l4ixMTExMTExMTExMTExMTExMTExH7FHkQj2RfWq0bFAAAAAElFTkSuQmCC"
            val expectedPng = Base64.decode(pngBase64, Base64.DEFAULT)
            val attachmentMime = listOf("From: author@example.invalid", "To: reader@example.invalid", "Subject: " + attachmentSubject,
                "Date: Tue, 1 Jan 2030 12:01:00 +0000", "Message-ID: <attachment@example.invalid>", "MIME-Version: 1.0",
                "Content-Type: multipart/mixed; boundary=outer-qa", "", "--outer-qa", "Content-Type: multipart/related; boundary=inner-qa", "",
                "--inner-qa", "Content-Type: text/html; charset=utf-8", "", "<p>" + attachmentMarker + "</p><img src='cid:qa-image'>",
                "--inner-qa", "Content-Type: image/png", "Content-ID: <qa-image>", "Content-Disposition: inline", "Content-Transfer-Encoding: base64", "",
                pngBase64, "--inner-qa--",
                "--outer-qa", "Content-Type: text/plain; name=qa-document.txt", "Content-Disposition: attachment; filename=qa-document.txt", "",
                "An inert local attachment.", "--outer-qa--", "").joinToString("\r\n")
            val attachFolder = koin.get<BackendStorageFactory>().createBackendStorage(primary.accountId).getFolder("inbox")
            val attachMessage = attachmentMime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = attachmentUid }
            guard()
            runBlocking { attachFolder.saveMessage(attachMessage, MessageDownloadState.FULL) }
            check(attachmentUid in attachFolder.getMessageServerIds())
            // Establish that the renderer receives a resolvable, stored inline part, not merely a valid seed string.
            guard()
            val storedAttachment = MessagingController.getInstance()
                .loadMessage(primary.accountId, primary.inboxFolderId, attachmentUid)
            val viewInfo = koin.get<MessageViewInfoExtractorFactory>()
                .create(HtmlSettings(useDarkMode = false, useFixedWidthFont = false))
                .extractMessageForView(storedAttachment, null, false)
            check(viewInfo.text.contains("src=\"cid:qa-image\"") && !viewInfo.isMessageIncomplete)
            val attachmentUri = checkNotNull(viewInfo.attachmentResolver.getAttachmentUriForContentId("qa-image"))
            check(context.contentResolver.getType(attachmentUri) == "image/png")
            val actualPng = ByteArray(expectedPng.size)
            DataInputStream(checkNotNull(context.contentResolver.openInputStream(attachmentUri))).use { stream ->
                stream.readFully(actualPng)
                check(stream.read() == -1)
            }
            check(actualPng.contentEquals(expectedPng))
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { ids.map { it.toString() } }, { guard() })
                val search = LocalMessageSearch().apply {
                    addAccountId(primary.accountId); addAccountId(second)
                    addAllowedFolder(primary.inboxFolderId)
                    if (inbox != primary.inboxFolderId) addAllowedFolder(inbox)
                }
                val intent = MessageHomeActivity.intentDisplaySearch(context = context, search = search, noThreading = true,
                    newTask = true, clearTop = false)
                val home = IsolatedVisualDisplay.startActivity(intent) as MessageHomeActivity
                val decor = home.window.decorView
                val rendererIds = mutableListOf<Int>()
                val lastDocument = mutableMapOf<Int, String>()
                fun visible(v: View) = v.isShown && v.isAttachedToWindow && v.getGlobalVisibleRect(Rect()) &&
                    generateSequence(v) { it.parent as? View }.all { it.alpha > .001f }
                fun row(subject: String): View? {
                    val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
                    if (list.isAnimating || list.isComputingLayout || !visible(list)) return null
                    return (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>()
                        .firstOrNull { it.descendants.filterIsInstance<TextView>().any { t -> t.text.toString().contains(subject) } }
                        ?.getChildAt(0)?.takeIf { it.isClickable && visible(it) }
                }
                fun body(subject: String): WebView? {
                    val c = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return null
                    return c.descendants.filterIsInstance<ViewGroup>().firstOrNull { page -> page.id == R.id.message_view &&
                        page.findViewById<TextView>(R.id.subject)?.let { visible(it) && it.text.toString() == subject } == true }
                        ?.findViewById<WebView>(R.id.message_content)?.takeIf { visible(it) && it.contentHeight > 0 }
                }
                fun open(subject: String, positive: String, absent: List<String>) {
                    val found = await("owned visible list row", capture) { row(subject)?.takeIf { decor.hasWindowFocus() } }
                    capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(found.performClick()) }
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    while (SystemClock.uptimeMillis() < deadline) {
                        val web = await("owned subject and body", capture) { body(subject) }
                        for (stale in absent) check(!find(web, stale, capture)) { "Previous message text remained visible under new subject" }
                        if (find(web, positive, capture) && capture.onMain { body(subject) === web }) {
                            for (stale in absent) check(!find(web, stale, capture))
                            val document = capture.onMain { checkNotNull(web.url) }
                            check(Regex("about:blank[?]email-reader=[1-9][0-9]*").matches(document))
                            val renderer = System.identityHashCode(web)
                            check(lastDocument.put(renderer, document) != document) { "Old document token retained on reused renderer" }
                            rendererIds.add(renderer)
                            return
                        }
                    }
                    error("Could not verify current body")
                }
                fun back(subject: String) {
                    capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); home.onBackPressedDispatcher.onBackPressed() }
                    await("restored owned account list", capture) { row(subject)?.takeIf { decor.hasWindowFocus() } }
                    // Allow the renderer's own neutral-document scrub/fence and the actual return transition.
                    SystemClock.sleep(350)
                }
                open(subjectA, firstText, listOf(secondText, changedText)); back(subjectA)
                open(subjectB, secondText, listOf(firstText, changedText)); back(subjectB)
                open(subjectA, firstText, listOf(secondText, changedText)); back(subjectA)
                store(primary.accountId, subjectA, changedText, true)
                open(subjectA, changedText, listOf(firstText, secondText))
                capture.captureActivity(home, "reader-cache-updated")
                back(subjectA)
                capture.onMain {
                    @Suppress("DEPRECATION")
                    (context.applicationContext as Application).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
                }
                open(subjectB, secondText, listOf(firstText, changedText)); back(subjectB)
                open(attachmentSubject, attachmentMarker, listOf(firstText, changedText, secondText))
                await("postcommit visible non-inline attachment row", capture) {
                    val container = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return@await null
                    val group = container.descendants.filterIsInstance<ViewGroup>().firstOrNull { it.id == R.id.attachments_container &&
                        it.isShown && it.childCount > 0 } ?: return@await null
                    group.descendants.firstOrNull { v ->
                        val label = when (v) {
                            is TextView -> v.text
                            is smallthingz.ui.text.view.ParagraphView -> v.getText()
                            else -> v.contentDescription
                        }
                        label?.toString()?.contains(attachedName) == true && v.isAttachedToWindow
                    }
                }
                val web = await("current owned CID body", capture) { body(attachmentSubject) }
                val before = capture.onMain {
                    check(web.settings.blockNetworkLoads && !web.settings.blockNetworkImage && !web.settings.javaScriptEnabled)
                    visibleBodyInWindow(web)
                }
                val screenshot = capture.captureActivity(home, "reader-cache-cid-attachment")
                check(capture.onMain { body(attachmentSubject) === web && visibleBodyInWindow(web) == before })
                assertInlineImageRendered(screenshot, before)
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("emailReaderCidLocal", "stored PNG bytes and rendered pixels verified with network blocked")
                })
                back(attachmentSubject)
                guard()
                verifyBlockedImageCache(home, capture, expectedPng)
                guard()
                instrumentation.sendStatus(0, Bundle().apply { putString("emailReaderReuse", JSONObject()
                    .put("rendererIdentities", JSONArray(rendererIds)).put("bindings", rendererIds.size)
                    .put("uniqueRenderers", rendererIds.toSet().size).put("accountCount", ids.size)
                    .put("sameUidDifferentAccounts", true).put("sameUidChangedContent", true)
                    .put("freshDocumentTokenPerRebind", true).put("postCommitAttachmentBound", true).put("inlineCidPixelsVerified", true)
                    .put("localCidBytesVerified", true).put("cachedRemoteImageBlocked", true)
                    .put("wrongMarkersAbsentInVisibleWebViews", true).put("survivedAppLocalTrimCallback", true).toString()) })
                check(rendererIds.take(4).toSet().size < 4) { "No renderer was reused on four settled opens before trim" }
            }
        } finally {
            guard(false)
            if (manager.findById(second) != null) koin.get<AccountRemover>().removeAccount(second)
            primary.assertOwnedAccountsOnly()
            primary.close()
        }
    }

    private fun visibleBodyInWindow(web: WebView): Rect {
        val bounds = Rect()
        check(web.isShown && web.isAttachedToWindow && web.getLocalVisibleRect(bounds))
        val xy = IntArray(2).also(web::getLocationInWindow)
        bounds.offset(xy[0], xy[1])
        return bounds
    }

    private fun verifyBlockedImageCache(home: MessageHomeActivity, capture: WindowCapture, png: ByteArray) {
        // This raw probe admits only one synthetic loopback URL. The actual reader keeps blockNetworkLoads enabled.
        CachedPngServer(png).use { server ->
            val imageUrl = "${server.origin}/pixel.png"
            val intercepts = AtomicInteger()
            val probe = capture.onMain {
                WebView(home).apply {
                    settings.blockNetworkLoads = false
                    settings.allowContentAccess = false
                    settings.allowFileAccess = false
                    settings.loadsImagesAutomatically = true
                    settings.javaScriptEnabled = false
                    setBackgroundColor(Color.WHITE)
                    home.findViewById<FrameLayout>(android.R.id.content).addView(
                        this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                }
            }

            fun loadAndMeasure(stage: String, allowRemoteImages: Boolean): Boolean {
                val expected = "${server.origin}/$stage"
                val html = "<html><head></head><body><img src=\"$imageUrl\"></body></html>"
                val projected = checkNotNull(MessageHtmlThemeSlot.projectReader(html, "", allowRemoteImages) { "" })
                val visual = CountDownLatch(1)
                capture.onMain {
                    probe.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (!request.isForMainFrame && request.method == "GET" && request.url.toString() == imageUrl) {
                                intercepts.incrementAndGet()
                                return null
                            }
                            return WebResourceResponse(null, null, null)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (url == expected) probe.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) = visual.countDown()
                            })
                        }
                    }
                    probe.loadDataWithBaseURL(expected, projected, "text/html", "utf-8", expected)
                }
                check(visual.await(15, TimeUnit.SECONDS)) { "Synthetic cache probe did not commit $stage" }
                val bounds = capture.onMain { visibleBodyInWindow(probe) }
                val rendered = hasSyntheticInlineImage(capture.captureActivity(home, "reader-cache-policy-$stage"), bounds)
                server.failure.get()?.let { throw AssertionError("Synthetic cache server failed", it) }
                instrumentation.sendStatus(0, Bundle().apply {
                    putString(
                        "emailReaderCacheProbe",
                        "$stage pixels=$rendered intercepts=${intercepts.get()} imageGETs=${server.imageGets.get()}",
                    )
                })
                return rendered
            }

            try {
                check(loadAndMeasure("warm", true) && intercepts.get() > 0 && server.imageGets.get() == 1) {
                    "Synthetic image cache could not be primed"
                }
                val warmIntercepts = intercepts.get()
                check(!loadAndMeasure("blocked", false) && intercepts.get() == warmIntercepts && server.imageGets.get() == 1) {
                    "Blocked document loaded or requested a warmed remote image"
                }
                check(loadAndMeasure("allowed-control", true) && server.imageGets.get() == 1) {
                    "WebView did not reuse the warmed synthetic remote image"
                }
            } finally {
                capture.onMain {
                    probe.stopLoading()
                    (probe.parent as? ViewGroup)?.removeView(probe)
                    probe.destroy()
                }
            }
        }
    }

    private class CachedPngServer(private val png: ByteArray) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val origin = "http://127.0.0.1:${server.localPort}"
        val imageGets = AtomicInteger()
        val failure = AtomicReference<IOException?>()
        private val currentSocket = AtomicReference<Socket?>()
        private val worker = thread(isDaemon = true, name = "reader-cache-fixture") {
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        currentSocket.set(socket)
                        try {
                            if (!server.isClosed) handleRequest(socket)
                        } catch (_: SocketTimeoutException) {
                            // Chromium can preconnect without issuing a request on this socket.
                        } finally {
                            currentSocket.set(null)
                        }
                    }
                }
            } catch (e: IOException) {
                if (!server.isClosed) failure.set(e)
            }
        }

        private fun handleRequest(socket: Socket) {
            socket.soTimeout = 2_000
            val input = socket.getInputStream().buffered()
            // Bound the request headers and keep even malformed clients off the PNG response path.
            val headers = ByteArray(8_192)
            var size = 0
            val deadline = SystemClock.elapsedRealtime() + socket.soTimeout
            while (size < headers.size && SystemClock.elapsedRealtime() < deadline) {
                val byte = input.read()
                if (byte < 0) return
                headers[size++] = byte.toByte()
                if (size >= 4 && headers[size - 4] == 13.toByte() && headers[size - 3] == 10.toByte() &&
                    headers[size - 2] == 13.toByte() && headers[size - 1] == 10.toByte()
                ) break
            }
            val request = headers.decodeToString(endIndex = size)
            val firstImageRequest = request.endsWith("\r\n\r\n") &&
                request.substringBefore("\r\n") == "GET /pixel.png HTTP/1.1" &&
                imageGets.incrementAndGet() == 1
            val response = if (firstImageRequest) {
                "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${png.size}\r\n" +
                    "Cache-Control: public, max-age=3600, immutable\r\nConnection: close\r\n\r\n"
            } else {
                "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            }
            socket.getOutputStream().buffered().apply {
                write(response.encodeToByteArray())
                if (firstImageRequest) write(png)
                flush()
            }
        }

        override fun close() {
            server.close()
            try {
                currentSocket.get()?.close()
            } finally {
                worker.join(3_000)
            }
            check(!worker.isAlive) { "Synthetic reader cache server did not exit" }
        }
    }

    private fun assertInlineImageRendered(png: java.io.File, webBounds: Rect) {
        check(hasSyntheticInlineImage(png, webBounds)) {
            "The three-color synthetic CID bitmap was not rendered inside the current reader body"
        }
    }

    private fun hasSyntheticInlineImage(png: java.io.File, webBounds: Rect): Boolean {
        val bitmap = checkNotNull(BitmapFactory.decodeFile(png.path))
        try {
            val bounds = Rect(webBounds)
            check(bounds.intersect(0, 0, bitmap.width, bitmap.height))
            // The attached PNG has three solid stripes. Require the same ordered colors on multiple rows in
            // the WebView's visible pixels. Text, a broken-image glyph or an attachment row cannot satisfy it.
            val colors = intArrayOf(Color.rgb(227, 49, 141), Color.rgb(18, 191, 158), Color.rgb(243, 177, 30))
            fun matches(pixel: Int, expected: Int): Boolean =
                kotlin.math.abs(Color.red(pixel) - Color.red(expected)) <= 12 &&
                    kotlin.math.abs(Color.green(pixel) - Color.green(expected)) <= 12 &&
                    kotlin.math.abs(Color.blue(pixel) - Color.blue(expected)) <= 12
            for (y in bounds.top until bounds.bottom - 2 step 2) {
                for (x in bounds.left until bounds.right - 12 step 2) {
                    if (!matches(bitmap.getPixel(x, y), colors[0])) continue
                    for (spacing in 5..minOf(100, (bounds.right - 1 - x) / 2)) {
                        if (colors.indices.all { index ->
                                matches(bitmap.getPixel(x + index * spacing, y), colors[index]) &&
                                    matches(bitmap.getPixel(x + index * spacing, y + 2), colors[index])
                            }) return true
                    }
                }
            }
            return false
        } finally {
            bitmap.recycle()
        }
    }

    private fun find(web: WebView, text: String, capture: WindowCapture): Boolean {
        val latch = CountDownLatch(1)
        var found = false
        capture.onMain { web.setFindListener { _, count, finished -> if (finished) {
            web.setFindListener(null); web.clearMatches(); found = count > 0; latch.countDown()
        } }; web.findAllAsync(text) }
        check(latch.await(3, TimeUnit.SECONDS))
        return found
    }

    private fun <T : Any> await(label: String, capture: WindowCapture, f: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            capture.onMain(f)?.let { return it }
            SystemClock.sleep(16)
        }
        error("Timed out waiting for " + label)
    }
}
