package app.smallthings.email.legacy.view

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messageview.PressedReaderDocument
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import org.mockito.kotlin.whenever
import android.content.res.Configuration
import android.net.Uri
import android.util.Base64
import android.view.LayoutInflater
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewFeature
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messageview.MessageContainerView
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPool
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPoolTest.Home
import app.smallthings.email.legacy.ui.messageview.SwipeDocumentPresentation
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@Config(shadows = [PressedPlainNavigationTest.FramedWebViewShadow::class])
class PressedPlainNavigationTest : RobolectricTest() {
    @Implements(WebView::class)
    open class FramedWebViewShadow : ShadowWebView() {
        @RealObject
        private lateinit var webView: WebView
        val visualFences = mutableMapOf<Long, WebView.VisualStateCallback>()

        @Implementation
        protected fun postVisualStateCallback(requestId: Long, callback: WebView.VisualStateCallback) {
            visualFences[requestId] = callback
        }

        @Implementation
        protected fun setFrame(left: Int, top: Int, right: Int, bottom: Int): Boolean {
            // WebView's provider delegate normally calls the base View frame implementation.
            // Robolectric's fake provider returns false without applying the parent's bounds.
            return Shadow.directlyOn(
                webView as View, View::class.java, "setFrame",
                ClassParameter.from(Int::class.java, left),
                ClassParameter.from(Int::class.java, top),
                ClassParameter.from(Int::class.java, right),
                ClassParameter.from(Int::class.java, bottom),
            )
        }
    }

    private val html = "<html><head>" + MessageHtmlThemeSlot.HEAD_PREFIX_HTML +
        "</head><body><pre>First local message</pre></body></html>"
    private val config = WebViewConfig(false, false, 100)

    private fun fixture(run: (Home, ReaderWebViewPool, FrameLayout, MessageWebView) -> Unit) =
        withPool { home, pool, slot ->
            pool.warm()
            val renderer = requireNotNull(pool.acquireReady(home))
            try {
                renderer.configure(config)
                renderer.setReaderNetworkAllowed(false)
                slot.addView(renderer)
                layout(slot, 320)
                run(home, pool, slot, renderer)
            } finally {
                (renderer.parent as? android.view.ViewGroup)?.removeView(renderer)
                pool.release(renderer)
            }
        }

    private fun withPool(run: (Home, ReaderWebViewPool, FrameLayout) -> Unit) {
        val variables = object : CssVariableNameProvider {
            override val blockquoteDefaultBorderLeftColor = "--quote-border"
        }
        startKoin {
            modules(module {
                single { WebViewClientFactory() }
                single<WebViewConfigProvider> { mock { on { createForMessageView() }.thenReturn(config) } }
                single<CssVariableNameProvider> { variables }
                factory { LegacyMailWebViewClient(mock(), null, null) }
            })
        }
        try {
            mockStatic(WebViewFeature::class.java).use {
                Robolectric.buildActivity(Home::class.java).use { activity ->
                    val home = activity.get()
                    activity.create().start().postCreate(null)
                    val slot = FrameLayout(home)
                    home.setContentView(slot)
                    home.layoutInflater.inflate(R.layout.reader_reset_host, home.findViewById<FrameLayout>(android.R.id.content))
                    activity.resume().visible().topActivityResumed(true)
                    activity.windowFocusChanged(true)
                    home.readerWebViewPool.use { pool ->
                        run(home, pool, slot)
                    }
                }
            }
        } finally {
            stopKoin()
        }
    }

    private fun layout(slot: FrameLayout, width: Int) {
        slot.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, width, 480)
    }

    private fun assertRendererLayout(phase: String, slot: FrameLayout, renderer: MessageWebView, width: Int) {
        val observed = "$phase: slot measured=${slot.measuredWidth}×${slot.measuredHeight}, " +
            "laid out=${slot.width}×${slot.height}, attached=${slot.isAttachedToWindow}, " +
            "renderer measured=${renderer.measuredWidth}×${renderer.measuredHeight}, " +
            "laid out=${renderer.width}×${renderer.height}, attached=${renderer.isAttachedToWindow}, " +
            "layout complete=${renderer.isLaidOut}, layout requested=${renderer.isLayoutRequested}, " +
            "window token=${renderer.windowToken != null}, focus=${renderer.hasWindowFocus()}"
        assertEquals(observed, width, renderer.width)
        assertTrue(observed, renderer.height > 0 && renderer.isAttachedToWindow && renderer.isLaidOut &&
            !renderer.isLayoutRequested && renderer.windowToken != null)
    }

    @Test
    fun passiveReaderServesOnlyItsBoundHtmlForChromiumMetadata() = fixture { _, _, _, renderer ->
        val authored = html.replace("First local message", "Accessible café 中文 þÿþÿþÿ 😀 #&+/%")
        renderer.displayPassiveReaderDocument(authored) {}
        val load = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val client = renderer.webViewClient
        assertNotEquals(authored, load.data)
        assertTrue(load.data.contains("Accessible café 中文 þÿþÿþÿ 😀 #&+/%"))
        assertTrue(load.data.contains("Content-Security-Policy"))

        val expected = request(inlinePrefix)

        fun blocked(request: WebResourceRequest, view: WebView = renderer) {
            assertNull(checkNotNull(client.shouldInterceptRequest(view, request)).data)
        }

        blocked(request(inlineUri(load.data)))
        blocked(request("data:text/plain;charset=utf-8;base64,"))
        blocked(request("data:text/html;charset=iso-8859-1;base64,"))
        blocked(request("$inlinePrefix#fragment"))
        blocked(request(inlinePrefix + "%0A"))
        blocked(request(inlinePrefix, mainFrame = false))
        blocked(request(inlinePrefix, method = "POST"))
        blocked(request(inlinePrefix, redirect = true))
        blocked(expected, mock<WebView>())
        blocked(request(load.baseUrl))
        blocked(request("https://example.invalid/document"))
        blocked(request("file:///fixture.html"))
        blocked(request("cid:fixture"))
        assertTrue(client.shouldOverrideUrlLoading(renderer, expected))

        // A late warm callback does not revoke the current renderer's inline load.
        client.onPageCommitVisible(renderer, "data:text/html,%3C!--reader-warm--%3E")
        assertNull(renderer.committedReaderDocumentUrl)
        val first = checkNotNull(client.shouldInterceptRequest(renderer, expected))
        val repeated = checkNotNull(client.shouldInterceptRequest(renderer, expected))
        val firstStream = requireNotNull(first.data) { "The empty provider metadata request needs the projected HTML" }
        val repeatedStream = requireNotNull(repeated.data)
        assertNotSame(firstStream, repeatedStream)
        assertEquals("text/html", first.mimeType)
        assertEquals("utf-8", first.encoding)
        assertEquals("no-store", first.responseHeaders?.get("Cache-Control"))
        assertEquals(load.data, firstStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertEquals(load.data, repeatedStream.bufferedReader(Charsets.UTF_8).use { it.readText() })

        renderer.displayPassiveReaderDocument(authored.replace("Accessible", "Fresh renderer content")) {}
        val next = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val nextClient = renderer.webViewClient
        blocked(expected)
        val replaced = checkNotNull(nextClient.shouldInterceptRequest(renderer, expected))
        assertEquals(next.data, requireNotNull(replaced.data).bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertTrue(renderer.settings.blockNetworkLoads)
    }

    @Test
    fun passiveInlineAdmissionExpiresAtTheOwnedCommitOrRetirement() = fixture { _, _, _, renderer ->
        renderer.displayPassiveReaderDocument(html) {}
        val committed = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val committingClient = renderer.webViewClient
        val committedRequest = request(inlinePrefix)
        committingClient.onPageCommitVisible(renderer, committed.baseUrl)
        assertEquals(committed.baseUrl, renderer.committedReaderDocumentUrl)
        assertNull(checkNotNull(committingClient.shouldInterceptRequest(renderer, committedRequest)).data)

        renderer.displayPassiveReaderDocument(html) {}
        val retiringClient = renderer.webViewClient
        renderer.retireReaderDocument()
        assertNull(renderer.committedReaderDocumentUrl)
        val retiredRequest = request(inlinePrefix)
        assertNull(checkNotNull(retiringClient.shouldInterceptRequest(renderer, retiredRequest)).data)
    }

    private val inlinePrefix = "data:text/html;charset=utf-8;base64,"

    private fun inlineUri(text: String, flags: Int = Base64.NO_WRAP): String =
        inlinePrefix + Base64.encodeToString(text.toByteArray(Charsets.UTF_8), flags)

    private fun request(
        address: String,
        mainFrame: Boolean = true,
        method: String = "GET",
        redirect: Boolean = false,
    ): WebResourceRequest = mock<WebResourceRequest> {
        on { url }.thenReturn(Uri.parse(address))
        on { this.method }.thenReturn(method)
        on { isForMainFrame }.thenReturn(mainFrame)
        on { isRedirect }.thenReturn(redirect)
    }

    @Test
    fun selectedRichHtmlReusesDisplayCopyButStillNavigatesAndCommitsAgain() = fixture { _, _, _, renderer ->
        val rich = "<html><head><style>.mail { color: navy; }</style></head><body>" +
            "<p class=mail>Sender body and inline image</p><img src=cid:local>" +
            "<p>Long rendered copy</p>".repeat(8192) + "</body></html>"
        var commits = 0
        renderer.displayReaderDocument(rich, null) { commits++ }
        val first = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val firstClient = renderer.webViewClient
        renderer.displayReaderDocument(rich, null) { commits++ }
        val second = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        assertNotEquals(first.baseUrl, second.baseUrl)
        assertNotSame(firstClient, renderer.webViewClient)
        assertTrue(second.data.contains("Content-Security-Policy"))
        assertTrue(second.data.contains("<img src=cid:local>"))
        assertTrue(second.data.contains(".mail { color: navy; }"))
        firstClient.onPageCommitVisible(renderer, first.baseUrl)
        assertEquals(0, commits)
        renderer.webViewClient.onPageCommitVisible(renderer, second.baseUrl)
        assertEquals(1, commits)
        assertEquals(first.data, second.data)
        assertTrue("Repeated selected navigation rebuilt the rich HTML display copy", first.data === second.data)
    }

    @Test
    fun selectedHtmlProjectionChangesWithBodyIdentityImagePolicyPaletteAndRetirement() =
        fixture { home, _, _, renderer ->
            fun navigate(source: String = html): String {
                renderer.displayReaderDocument(source, null) {}
                return checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL).data
            }

            home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Light)
            val first = navigate()
            val equalButDistinctSource = String(html.toCharArray())
            assertNotSame(html, equalButDistinctSource)
            val differentSource = navigate(equalButDistinctSource)
            assertEquals(first, differentSource)
            assertNotSame(first, differentSource)

            renderer.setReaderNetworkAllowed(true)
            val allowed = navigate(equalButDistinctSource)
            assertTrue(differentSource.contains("Content-Security-Policy"))
            assertFalse(allowed.contains("Content-Security-Policy"))
            assertTrue(allowed.contains("color-scheme: light"))

            home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Dark)
            val dark = navigate(equalButDistinctSource)
            assertTrue(dark.contains("color-scheme: dark"))
            assertFalse(dark.contains("Content-Security-Policy"))
            renderer.setReaderNetworkAllowed(false)
            val darkBlocked = navigate(equalButDistinctSource)
            assertTrue(darkBlocked.contains("Content-Security-Policy"))

            renderer.retireReaderDocument()
            val afterRetire = navigate(equalButDistinctSource)
            assertEquals(darkBlocked, afterRetire)
            assertNotSame(darkBlocked, afterRetire)
        }

    @Test
    fun unsupportedSelectedHeadStillLoadsUnchangedAndKeepsImagesBlockedAfterCommit() = fixture { _, _, _, renderer ->
        val unsupported = "<p>Opaque fallback markup</p>"
        renderer.setReaderNetworkAllowed(true)
        var commits = 0
        repeat(2) {
            renderer.displayReaderDocument(unsupported, null) { commits++ }
            val load = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
            assertEquals(unsupported, load.data)
            renderer.webViewClient.onPageCommitVisible(renderer, load.baseUrl)
            assertTrue(renderer.settings.blockNetworkLoads)
            assertTrue(renderer.settings.blockNetworkImage)
        }
        assertEquals(2, commits)
    }

    @Test
    @Config(sdk = [28, 35])
    fun passiveProjectionTransfersOnceOnlyForTheSameSourceWindowAndGeneration() = fixture { home, _, _, renderer ->
        home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Light)
        val source = "<html><head></head><body><img src='https://example.invalid/image'/></body></html>"
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val recipe = PassiveReaderPalette.capture(home).recipe()
        fun prepare() = checkNotNull(PassiveReaderProjection.prepare(source, generation, recipe) { true })
        fun load(input: String, prepared: PassiveReaderProjection? = null): String {
            renderer.displayPassiveReaderDocument(input, projection = prepared) {}
            return checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL).data
        }

        val cold = load(source)
        val matching = prepare()
        val workerCopy = checkNotNull(matching.projected)
        renderer.setReaderNetworkAllowed(true)
        assertSame(workerCopy, load(source, matching))
        assertEquals(cold, workerCopy)
        assertTrue(workerCopy.contains("Content-Security-Policy"))
        assertTrue(renderer.settings.blockNetworkLoads)
        assertNull(matching.projected)
        assertNotSame(workerCopy, load(source, matching))

        val otherCopy = prepare()
        val otherBytes = checkNotNull(otherCopy.projected)
        val fallback = load(String(source.toCharArray()), otherCopy)
        assertEquals(cold, fallback)
        assertNotSame(otherBytes, fallback)
        val oldWindow = prepare()
        home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Dark)
        assertEquals(load(source), load(source, oldWindow))
        assertNotEquals(cold, load(source))
        home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Light)
        val oldGeneration = prepare()
        val oldBytes = checkNotNull(oldGeneration.projected)
        ReaderHtmlCache.shared.clear()
        val afterClear = load(source, oldGeneration)
        assertEquals(cold, afterClear)
        assertNotSame(oldBytes, afterClear)
    }

    @Test
    @Config(sdk = [28, 35])
    fun passiveWorkerDeclinesGeneratedPermissiveAndCancelledRequests() = fixture { home, _, _, _ ->
        val recipe = PassiveReaderPalette.capture(home).recipe()
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = "<html><head></head><body>Authored</body></html>"
        assertNull(PassiveReaderProjection.prepare(html, generation, recipe) { true })
        assertNull(PassiveReaderProjection.prepare(source, generation, recipe.copy(allowRemoteImages = true)) { true })
        var checks = 0
        assertNull(PassiveReaderProjection.prepare(source, generation, recipe) { ++checks == 1 })
        assertEquals(2, checks)
    }

    @Test
    fun preparedRichHtmlTransfersOnlyWithMatchingWindowSourceAndImagePolicy() = fixture { home, _, _, renderer ->
        val light = app.smallthings.email.android.R.style.Theme2_Main_Light
        val dark = app.smallthings.email.android.R.style.Theme2_Main_Dark
        val source = "<html><head><style>.body{color:navy}</style></head>" +
            "<body><p class=body>Receipt</p><img src='cid:local'/>" +
            "<img src='https://example.invalid/blocked.png'/></body></html>"
        val info = decodedSource(source)
        assertTrue(info.hasExternalImages)
        home.setTheme(light)
        val request = ReaderWorkerProjection.capture(home, imagesAuthorized = false)
        val generation = ReaderHtmlCache.shared.currentGeneration()

        fun prepare(owner: ReaderWorkerProjection = request): ReaderWorkerProjection.Prepared {
            val slot = checkNotNull(owner.newSlot(generation))
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                worker.submit { slot.prepare(info) }.get(3, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                worker.shutdownNow()
            }
            return checkNotNull(slot.take(owner, generation, info))
        }

        val projected = prepare()
        val lightColors = home.nativeColorScheme()
        val recipe = ReaderProjectionRecipe(NativeMessageHtmlTheme.readerCanvas(lightColors), null, false, false)
        val expected = checkNotNull(projected.forReader(source, recipe))
        var commits = 0
        fun load(html: String, prepared: ReaderWorkerProjection.Prepared) =
            renderer.run {
                displayPreparedReaderDocument(html, null, prepared, trace = null) { commits++ }
                checkNotNull(shadowOf(this).lastLoadDataWithBaseURL)
            }

        val first = load(source, projected)
        val firstClient = renderer.webViewClient
        assertSame(expected, first.data)
        assertTrue(first.data.contains("Content-Security-Policy"))
        assertTrue(first.data.contains("cid:local"))
        val second = load(String(source.toCharArray()), prepare())
        assertNotEquals(first.baseUrl, second.baseUrl)
        assertEquals(first.data, second.data)
        assertNotSame(first.data, second.data)

        renderer.setReaderNetworkAllowed(true)
        val permitted = load(source, prepare())
        assertFalse(permitted.data.contains("Content-Security-Policy"))
        assertNotSame(expected, permitted.data)

        val preparedWithPermission = prepare(ReaderWorkerProjection.capture(home, imagesAuthorized = true))
        val permissiveHtml = checkNotNull(preparedWithPermission.forReader(source, recipe.copy(allowRemoteImages = true)))
        assertFalse(permissiveHtml.contains("Content-Security-Policy"))
        renderer.setReaderNetworkAllowed(false)
        val blockedAgain = load(source, preparedWithPermission)
        assertTrue(blockedAgain.data.contains("Content-Security-Policy"))
        assertNotSame(permissiveHtml, blockedAgain.data)

        home.setTheme(dark)
        val reprojected = load(source, prepare())
        assertTrue(reprojected.data.contains("data-email-reader-neutral"))
        assertTrue(reprojected.data.contains("Content-Security-Policy"))
        assertNotEquals(first.data, reprojected.data)
        firstClient.onPageCommitVisible(renderer, first.baseUrl)
        assertEquals(0, commits)
        renderer.webViewClient.onPageCommitVisible(renderer, reprojected.baseUrl)
        assertEquals(1, commits)
    }

    @Test
    fun workerProjectionRejectsReplacedDecodedResultSourceGenerationAndRetiredOwner() = fixture { home, _, _, _ ->
        val owner = ReaderWorkerProjection.capture(home, imagesAuthorized = false)
        val replacement = ReaderWorkerProjection.capture(home, imagesAuthorized = false)
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = "<html><head></head><body>Receipt</body></html>"
        val info = decodedSource(source)
        fun prepare() = checkNotNull(owner.newSlot(generation)).also { it.prepare(info) }
        assertNull(prepare().take(owner, generation, decodedSource(source)))
        assertNull(prepare().take(owner, generation + 1, info))
        assertNull(prepare().take(replacement, generation, info))
        val dark = home.nativeThemeIsDark()
        val css = NativeMessageHtmlTheme.readerCanvas(home.nativeColorScheme(), dark)
        val recipe = ReaderProjectionRecipe(css, null, dark, false)
        val consumed = prepare()
        val accepted = checkNotNull(consumed.take(owner, generation, info))
        assertNotNull(accepted.forReader(source, recipe))
        assertNull(consumed.take(owner, generation, info))
        val replaced = prepare()
        val current = prepare()
        assertNull(replaced.take(owner, generation, info))
        owner.retire()
        current.prepare(info)
        assertNull(current.take(owner, generation, info))
        assertNull(owner.newSlot(generation))
        val fallback = "<p>Fallback body</p>"
        val unsupported = decodedSource(fallback)
        val unsupportedSlot = checkNotNull(replacement.newSlot(generation)).also { it.prepare(unsupported) }
        val result = checkNotNull(unsupportedSlot.take(replacement, generation, unsupported))
        assertNull(result.forReader(fallback, recipe))
        assertNull(result.images)
    }

    @Test
    fun realSelectedDecoderProducesOneProjectionForItsOwnResult() = fixture { home, _, _, _ ->
        val context = home
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = "<html><head></head><body>Decoder-owned receipt</body></html>"
        val info = decodedSource(source)
        val local = info.message as app.smallthings.email.legacy.mailstore.LocalMessage
        val extractor = mock<app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor>()
        org.mockito.kotlin.whenever(extractor.forHtmlDisplayOnly()).thenReturn(extractor)
        org.mockito.kotlin.whenever(extractor.extractMessageForView(local, null, false, null)).thenReturn(info)
        val owner = ReaderWorkerProjection.capture(context, imagesAuthorized = true)
        val throwDuringProjection = java.util.concurrent.atomic.AtomicBoolean()
        val injectedFailures = java.util.concurrent.atomic.AtomicInteger()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            ReaderOpenQaTrace.observeForQa { _, phase, _, _, _ ->
                if (phase == "rich-project-worker-start" && throwDuringProjection.get()) {
                    injectedFailures.incrementAndGet()
                    throw IllegalStateException("Synthetic optional projection failure")
                }
            }
            val decoder = app.smallthings.email.legacy.ui.message.LocalMessageExtractorLoader(
                context, mock(), local, null, extractor, false, generation,
                checkNotNull(ReaderOpenQaTrace.contextTrace()), owner,
            )
            val decoded = worker.submit<app.smallthings.email.legacy.mailstore.MessageViewInfo> {
                decoder.loadInBackground()
            }.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertSame(info, decoded)
            val prepared = checkNotNull(decoder.takeProjection(owner, generation, decoded))
            val dark = context.nativeThemeIsDark()
            val css = NativeMessageHtmlTheme.readerCanvas(context.nativeColorScheme(), dark)
            val html = checkNotNull(prepared.forReader(source, ReaderProjectionRecipe(css, null, dark, false)))
            assertTrue(html.contains("Content-Security-Policy"))
            assertTrue(html.contains("Decoder-owned receipt"))
            assertNull(decoder.takeProjection(owner, generation, decoded))
            throwDuringProjection.set(true)
            assertSame(info, worker.submit<app.smallthings.email.legacy.mailstore.MessageViewInfo> {
                decoder.loadInBackground()
            }.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, injectedFailures.get())
            assertNull(decoder.takeProjection(owner, generation, decoded))

            throwDuringProjection.set(false)
            assertSame(info, worker.submit<app.smallthings.email.legacy.mailstore.MessageViewInfo> {
                decoder.loadInBackground()
            }.get(3, java.util.concurrent.TimeUnit.SECONDS))
            decoder.reset()
            assertNull(decoder.takeProjection(owner, generation, decoded))
        } finally {
            ReaderOpenQaTrace.observeForQa(null)
            worker.shutdownNow()
        }
    }

    @Test
    fun cacheInvalidationAfterHandoffDiscardsPreparedCopyBeforeNavigation() = fixture { home, _, _, renderer ->
        val source = "<html><head></head><body>Selected reader receipt</body></html>"
        val info = decodedSource(source)
        val cache = ReaderHtmlCache.shared
        val sourceGeneration = cache.currentGeneration()
        val request = ReaderWorkerProjection.capture(home, imagesAuthorized = false)
        val slot = checkNotNull(request.newSlot(sourceGeneration))
        slot.prepare(info)
        val prepared = checkNotNull(slot.take(request, sourceGeneration, info))
        val dark = home.nativeThemeIsDark()
        val css = NativeMessageHtmlTheme.readerCanvas(home.nativeColorScheme(), dark)
        val recipe = ReaderProjectionRecipe(css, null, dark, false)
        val original = checkNotNull(prepared.forReader(source, recipe))
        cache.clear()
        assertNull(prepared.forReader(source, recipe))

        renderer.displayPreparedReaderDocument(source, null, prepared, trace = null) {}
        val load = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        assertEquals(original, load.data)
        assertNotSame(original, load.data)
        assertTrue(load.data.contains("Content-Security-Policy"))
    }

    @Test
    fun oversizedRichBodyDoesNotRetainAWorkerProjection() = fixture { home, _, _, _ ->
        val owner = ReaderWorkerProjection.capture(home, imagesAuthorized = false)
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = "<html><head></head><body>" + "a".repeat(ReaderHtmlCache.MAX_INPUT_CHARS) + "</body></html>"
        val info = decodedSource(source)
        val slot = checkNotNull(owner.newSlot(generation))
        slot.prepare(info)
        assertNull(slot.take(owner, generation, info))
    }

    private fun decodedSource(source: String) = app.smallthings.email.legacy.mailstore.MessageViewInfo(
        mock<app.smallthings.email.legacy.mailstore.LocalMessage>(), false, null, null, false, source, null, emptyList(),
        null, null, null, emptyList(), null,
    )

    @Test
    fun ordinaryPassiveHandoffSendsASecondNavigationForIdenticalContent() = fixture { home, pool, slot, renderer ->
        renderer.displayPassiveReaderDocument(html) {}
        val passive = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        assertTrue(passive.data.contains("<pre>First local message</pre>"))
        assertTrue(passive.data.contains("Content-Security-Policy"))
        val response = checkNotNull(renderer.webViewClient.shouldInterceptRequest(renderer, request(inlinePrefix)))
        assertEquals(passive.data, requireNotNull(response.data).bufferedReader(Charsets.UTF_8).use { it.readText() })
        renderer.webViewClient.onPageCommitVisible(renderer, passive.baseUrl)
        slot.removeView(renderer)
        assertSame(renderer, pool.adoptReady(home, renderer))
        slot.addView(renderer)
        var commits = 0
        renderer.displayReaderDocument(html, null) { commits++ }
        val selected = shadowOf(renderer).lastLoadDataWithBaseURL
        assertNotSame(passive, selected)
        assertNotEquals(passive.baseUrl, selected.baseUrl)
        assertEquals(passive.data, selected.data)
        renderer.webViewClient.onPageCommitVisible(renderer, selected.baseUrl)
        assertEquals(1, commits)
    }

    @Test
    @Config(sdk = [28])
    fun fencedPlainSwipeKeepsItsNavigationWithAnEqualAuthoritativeCopy() =
        exerciseSwipeHandoff(SwipeHandoffChange.NONE)

    @Test
    @Config(sdk = [28])
    fun fencedPlainSwipeRenavigatesWhenTheSelectedDocumentIsIncompatible() {
        SwipeHandoffChange.entries.filter { it != SwipeHandoffChange.NONE }.forEach(::exerciseSwipeHandoff)
    }

    private enum class SwipeHandoffChange {
        NONE, CONTENT, WIDTH, DARK_MODE, ZOOM, REMOTE_IMAGES, CID_RESOLVER, ACCOUNT_OWNER,
        PALETTE_ONLY, OWNER_RETIRED_AFTER_DISPATCH, MISSING_COMMIT, OVERSIZED, AUTHORED,
    }

    private fun exerciseSwipeHandoff(change: SwipeHandoffChange) = withPool { home, pool, slot ->
        val paletteOnly = change == SwipeHandoffChange.PALETTE_ONLY
        if (paletteOnly) {
            home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Light)
            assertFalse(home.nativeThemeIsDark())
        }
        slot.addView(View(home).apply { id = R.id.reader_pending_body_cover })
        pool.warm()
        val renderer = requireNotNull(pool.acquireReady(home))
        val swipe = SwipeDocumentPresentation(pool, renderer, slot)
        try {
            val passiveSource = when (change) {
                SwipeHandoffChange.OVERSIZED -> html.replace("First local message", "x".repeat(16_385))
                SwipeHandoffChange.AUTHORED -> "<html><head><title>Email</title></head><body>Authored content</body></html>"
                else -> html
            }
            val provider = GlobalContext.get().get<WebViewConfigProvider>()
            swipe.bind(passiveSource, provider, 120) { true }
            val initialConfiguration = if (paletteOnly) Configuration(renderer.resources.configuration) else null
            val initialZoom = renderer.settings.textZoom
            if (paletteOnly) assertSame(config, ReflectionHelpers.getField<WebViewConfig>(renderer, "configuredFor"))
            layout(slot, 320)
            assertRendererLayout("plain swipe preview", slot, renderer, 320)
            val passiveLoad = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
            val passiveClient = renderer.webViewClient
            assertServedInline(renderer, passiveClient, passiveLoad.data)
            if (change == SwipeHandoffChange.MISSING_COMMIT) {
                assertEquals(View.INVISIBLE, renderer.visibility)
            } else {
                passiveClient.onPageCommitVisible(renderer, passiveLoad.baseUrl)
                val shadow = Shadow.extract<FramedWebViewShadow>(renderer)
                checkNotNull(shadow.visualFences.remove(1L)).onComplete(1L)
                assertEquals(View.VISIBLE, renderer.visibility)
            }
            assertTrue(renderer.settings.blockNetworkLoads)

            val stagedWidth = renderer.width
            assertSame(renderer, swipe.takeForSelected(pool))
            var ownsSelectedAccount = true
            assertSame(renderer, pool.adoptReady(home, renderer, stagedWidth) { ownsSelectedAccount })
            slot.addView(renderer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 120))
            renderer.configure(when (change) {
                SwipeHandoffChange.DARK_MODE -> config.copy(useDarkMode = true)
                SwipeHandoffChange.ZOOM -> config.copy(textZoom = 150)
                else -> config
            })
            if (paletteOnly) {
                home.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Dark)
                assertTrue(home.nativeThemeIsDark())
                assertSame(config, ReflectionHelpers.getField<WebViewConfig>(renderer, "configuredFor"))
                assertEquals(initialConfiguration, renderer.resources.configuration)
                assertEquals(initialZoom, renderer.settings.textZoom)
                assertTrue(ownsSelectedAccount)
            }
            renderer.setReaderNetworkAllowed(change == SwipeHandoffChange.REMOTE_IMAGES)
            if (change == SwipeHandoffChange.ACCOUNT_OWNER) ownsSelectedAccount = false
            val selected = if (change == SwipeHandoffChange.CONTENT) {
                passiveSource.replace("First", "Second")
            } else {
                String(passiveSource.toCharArray()).also { assertNotSame(passiveSource, it) }
            }
            val resolver = if (change == SwipeHandoffChange.CID_RESOLVER) {
                ReflectionHelpers.callConstructor(
                    AttachmentResolver::class.java,
                    ClassParameter.from(Map::class.java, mapOf("inline" to Uri.parse("content://fixture/inline"))),
                )
            } else null
            var selectedCommits = 0
            renderer.displayReaderDocument(selected, resolver) { selectedCommits++ }
            assertNotSame(passiveClient, renderer.webViewClient)
            assertNull(checkNotNull(passiveClient.shouldInterceptRequest(renderer, request(inlinePrefix))).data)
            assertEquals(View.INVISIBLE, renderer.visibility)
            assertEquals(0, selectedCommits)

            val beginsPromotion = change in setOf(
                SwipeHandoffChange.NONE, SwipeHandoffChange.WIDTH, SwipeHandoffChange.OWNER_RETIRED_AFTER_DISPATCH,
            )
            if (beginsPromotion) {
                assertSame(passiveLoad, shadowOf(renderer).lastLoadDataWithBaseURL)
                assertTrue(renderer.schedulingPlainPromotion)
                val cached = ReflectionHelpers.getField<Any>(renderer, "selectedProjection")
                assertSame(selected, ReflectionHelpers.getField<Any>(cached, "source"))
                assertSame(passiveLoad.data, ReflectionHelpers.getField<Any>(cached, "html"))
            }
            if (change == SwipeHandoffChange.OWNER_RETIRED_AFTER_DISPATCH) ownsSelectedAccount = false
            layout(slot, if (change == SwipeHandoffChange.WIDTH) 400 else 320)
            renderer.viewTreeObserver.dispatchOnPreDraw()
            if (change == SwipeHandoffChange.NONE) {
                assertEquals(1, selectedCommits)
                assertEquals(passiveLoad.baseUrl, renderer.committedReaderDocumentUrl)
                assertSame(passiveLoad, shadowOf(renderer).lastLoadDataWithBaseURL)
                assertTrue(renderer.confirmingPlainPromotion)
                assertTrue(renderer.settings.blockNetworkLoads)
                ownsSelectedAccount = false
                assertTrue(renderer.promotionInvalidated())
                renderer.displayReaderDocument(selected, resolver) { selectedCommits++ }
                val reload = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
                assertNotEquals(passiveLoad.baseUrl, reload.baseUrl)
                assertSame(passiveLoad.data, reload.data)
                assertEquals(1, selectedCommits)
                renderer.retireReaderDocument()
                assertNull(ReflectionHelpers.getField<Any?>(renderer, "selectedProjection"))
            } else {
                val selectedLoad = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
                assertNotEquals("$change must navigate again", passiveLoad.baseUrl, selectedLoad.baseUrl)
                if (beginsPromotion) {
                    // New navigation with the authoritative source's exact projection.
                    assertSame(passiveLoad.data, selectedLoad.data)
                } else {
                    assertNotSame(passiveLoad.data, selectedLoad.data)
                }
                if (paletteOnly) {
                    val colors = home.nativeColorScheme()
                    val expected = ReaderProjectionRecipe(
                        NativeMessageHtmlTheme.readerCanvas(colors, false),
                        NativeMessageHtmlTheme.css(colors, "--quote-border", true),
                        darkTheme = true,
                        allowRemoteImages = false,
                    ).project(selected)
                    assertNotEquals(passiveLoad.data, selectedLoad.data)
                    assertEquals(checkNotNull(expected), selectedLoad.data)
                    assertTrue(selectedLoad.data.contains("color-scheme: dark"))
                    assertTrue(selectedLoad.data.contains("Content-Security-Policy"))
                }
                assertEquals(0, selectedCommits)
                assertFalse(renderer.confirmingPlainPromotion)
            }
        } finally {
            (renderer.parent as? android.view.ViewGroup)?.removeView(renderer)
            pool.release(renderer)
        }
    }

    @Test
    @Config(sdk = [28])
    fun exactCommittedPlainGetsANewSelectedClientAndKeepsTheNavigationUntilItsSelectedFence() =
        fixture { home, pool, slot, renderer ->
            renderer.displayPressedPlainDocument(html)
            val passive = shadowOf(renderer).lastLoadDataWithBaseURL
            val oldClient = renderer.webViewClient
            assertServedInline(renderer, oldClient, passive.data)
            oldClient.onPageCommitVisible(renderer, passive.baseUrl)
            assertNull(checkNotNull(oldClient.shouldInterceptRequest(renderer, request(inlinePrefix))).data)
            val stagedWidth = renderer.width
            assertRendererLayout("exact passive adoption", slot, renderer, 320)
            slot.removeView(renderer)
            var current = true
            assertSame(renderer, pool.adoptReady(home, renderer, stagedWidth) { current })
            slot.addView(renderer)
            renderer.configure(config)
            var selectedCommits = 0
            renderer.displayReaderDocument(html, null) { selectedCommits++ }
            assertNotSame(oldClient, renderer.webViewClient)
            assertNull(renderer.webViewClient.shouldInterceptRequest(renderer, request(inlinePrefix)))
            assertEquals(View.INVISIBLE, renderer.visibility)
            assertEquals(0, selectedCommits)
            assertSame(passive, shadowOf(renderer).lastLoadDataWithBaseURL)
            val cached = ReflectionHelpers.getField<Any>(renderer, "selectedProjection")
            assertSame(html, ReflectionHelpers.getField<Any>(cached, "source"))
            assertSame(passive.data, ReflectionHelpers.getField<Any>(cached, "html"))
            oldClient.onPageCommitVisible(renderer, passive.baseUrl)
            assertEquals(0, selectedCommits)
            layout(slot, stagedWidth)
            renderer.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(1, selectedCommits)
            assertEquals(passive.baseUrl, renderer.committedReaderDocumentUrl)
            assertSame(passive, shadowOf(renderer).lastLoadDataWithBaseURL)
            assertTrue(renderer.settings.blockNetworkLoads)
            // The selected container rechecks this before it may reveal the renderer.
            current = false
            assertTrue(renderer.promotionInvalidated())
        }

    @Test
    fun changedBytesEqualCopyDifferentWidthAndChangedZoomKeepSelectedReload() {
        for (mismatch in listOf("changed", "copy", "width", "zoom", "policy", "unfinished")) {
            fixture { home, pool, slot, renderer ->
                renderer.displayPressedPlainDocument(html)
                val previous = shadowOf(renderer).lastLoadDataWithBaseURL
                val passive = renderer.webViewClient
                if (mismatch != "unfinished") passive.onPageCommitVisible(renderer, previous.baseUrl)
                val width = renderer.width
                slot.removeView(renderer)
                var owner = true
                assertSame(renderer, pool.adoptReady(home, renderer, width) { owner })
                slot.addView(renderer)
                val selected = when (mismatch) {
                    "changed" -> html.replace("First", "Second")
                    "copy" -> String(html.toCharArray()).also { assertNotSame(it, html) }
                    else -> html
                }
                renderer.configure(if (mismatch == "zoom") config.copy(textZoom = 150) else config)
                var commits = 0
                renderer.displayReaderDocument(selected, null) { commits++ }
                if (mismatch == "policy") owner = false
                layout(slot, if (mismatch == "width") width + 12 else width)
                renderer.viewTreeObserver.dispatchOnPreDraw()
                val active = shadowOf(renderer).lastLoadDataWithBaseURL
                assertNotEquals(mismatch, previous.baseUrl, active.baseUrl)
                assertEquals(mismatch, 0, commits)
                passive.onPageCommitVisible(renderer, previous.baseUrl)
                assertEquals(mismatch, 0, commits)
                renderer.webViewClient.onPageCommitVisible(renderer, active.baseUrl)
                assertEquals(mismatch, 1, commits)
            }
        }
    }

    @Test
    fun passiveDispatchConfigurationAndZoomMustStillMatchAtCommit() {
        for (change in listOf("resources", "web configuration", "text zoom")) fixture { home, pool, slot, renderer ->
            renderer.displayPressedPlainDocument(html)
            val navigation = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
            val passive = renderer.webViewClient
            assertServedInline(renderer, passive, navigation.data)
            val resources = renderer.resources
            val originalConfiguration = Configuration(resources.configuration)
            val width = renderer.width
            try {
                when (change) {
                    "resources" -> {
                        val changed = Configuration(originalConfiguration).apply { screenWidthDp += 8 }
                        @Suppress("DEPRECATION")
                        resources.updateConfiguration(changed, resources.displayMetrics)
                        assertEquals(changed.screenWidthDp, resources.configuration.screenWidthDp)
                    }
                    "web configuration" -> renderer.configure(config.copy(autoFitWidth = !config.autoFitWidth))
                    "text zoom" -> renderer.settings.textZoom += 12
                }
                passive.onPageCommitVisible(renderer, navigation.baseUrl)
                assertEquals(change, navigation.baseUrl, renderer.committedReaderDocumentUrl)
                slot.removeView(renderer)
                assertSame(renderer, pool.adoptReady(home, renderer, width) { true })
                slot.addView(renderer)
                // Keep the changed settings in the selected bind. The old code sampled them at
                // commit and would have mistaken them for the settings used to dispatch the DOM.
                var commits = 0
                renderer.displayReaderDocument(html, null) { commits++ }
                assertFalse(change, renderer.schedulingPlainPromotion)
                val selected = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
                assertNotEquals(change, navigation.baseUrl, selected.baseUrl)
                assertEquals(0, commits)
                passive.onPageCommitVisible(renderer, navigation.baseUrl)
                assertEquals(0, commits)
                renderer.webViewClient.onPageCommitVisible(renderer, selected.baseUrl)
                assertEquals(1, commits)
            } finally {
                if (change == "resources") {
                    @Suppress("DEPRECATION")
                    resources.updateConfiguration(originalConfiguration, resources.displayMetrics)
                }
            }
        }
    }

    @Test
    fun selectedGeometryConfigurationAndWindowChangesAfterPredrawInvalidatePromotion() {
        for (change in listOf("width", "layout", "configuration", "detach")) fixture { home, pool, slot, renderer ->
            renderer.displayPressedPlainDocument(html)
            val passive = shadowOf(renderer).lastLoadDataWithBaseURL
            renderer.webViewClient.onPageCommitVisible(renderer, passive.baseUrl)
            val width = renderer.width
            assertRendererLayout("passive adoption before $change", slot, renderer, 320)
            slot.removeView(renderer)
            assertSame(renderer, pool.adoptReady(home, renderer, width) { true })
            slot.addView(renderer)
            var selectedCommits = 0
            renderer.displayReaderDocument(html, null) { selectedCommits++ }
            layout(slot, width)
            renderer.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(change, 1, selectedCommits)
            assertTrue(renderer.confirmingPlainPromotion)
            val resources = renderer.resources
            val originalConfiguration = Configuration(resources.configuration)
            try {
                when (change) {
                    "width" -> layout(slot, width + 24)
                    "layout" -> renderer.requestLayout()
                    "configuration" -> {
                        val changed = Configuration(originalConfiguration).apply { screenWidthDp += 8 }
                        @Suppress("DEPRECATION")
                        resources.updateConfiguration(changed, resources.displayMetrics)
                        assertEquals(width, renderer.width)
                        assertEquals(changed.screenWidthDp, resources.configuration.screenWidthDp)
                    }
                    "detach" -> {
                        assertNotNull(renderer.windowToken)
                        slot.removeView(renderer)
                        assertNull(renderer.windowToken)
                    }
                }
                assertTrue(change, renderer.promotionInvalidated())
                assertSame(passive, shadowOf(renderer).lastLoadDataWithBaseURL)
            } finally {
                if (change == "configuration") {
                    @Suppress("DEPRECATION")
                    resources.updateConfiguration(originalConfiguration, resources.displayMetrics)
                }
            }
        }
    }

    @Test
    fun retiredLayoutObserverCannotCommitOrRestartTheDiscardedDocument() = fixture { home, pool, slot, renderer ->
        renderer.displayPressedPlainDocument(html)
        val original = shadowOf(renderer).lastLoadDataWithBaseURL
        renderer.webViewClient.onPageCommitVisible(renderer, original.baseUrl)
        val width = renderer.width
        slot.removeView(renderer)
        assertSame(renderer, pool.adoptReady(home, renderer, width) { true })
        slot.addView(renderer)
        var commits = 0
        renderer.displayReaderDocument(html, null) { commits++ }
        renderer.retireReaderDocument()
        layout(slot, width)
        renderer.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0, commits)
        assertNull(renderer.committedReaderDocumentUrl)
        assertSame(original, shadowOf(renderer).lastLoadDataWithBaseURL)
    }

    @Test
    fun cancellationAndTrimRetireTheSingleStagedViewAndRejectLatePublication() {
        for (trim in listOf(false, true)) withPool { _, pool, slot ->
            val row = mock<MessageListItem>()
            val reference = MessageReference(AccountIdFactory.create(), 5L, "pressed")
            whenever(row.messageReference).thenReturn(reference)
            whenever(row.databaseId).thenReturn(21)
            val generation = ReaderHtmlCache.shared.currentGeneration()
            val source = PreparedReaderImagePolicy(reference, 21, 22, generation,
                HtmlSettings(false, false), ShowPictures.NEVER, false)
            val configProvider = mock<WebViewConfigProvider>()
            whenever(configProvider.createForMessageView()).thenReturn(config)
            pool.warm()
            val press = PressedReaderDocument(pool, row, generation)
            try {
                press.stage(slot, 320, 480, html, source, configProvider)
                val hidden = slot.getChildAt(0) as MessageWebView
                assertEquals(View.INVISIBLE, hidden.visibility)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, hidden.importantForAccessibility)
                assertTrue(hidden.settings.blockNetworkLoads)
                assertFalse(pool.hasReady)
                val old = hidden.webViewClient
                val url = shadowOf(hidden).lastLoadDataWithBaseURL.baseUrl
                if (trim) pool.trim() else press.close()
                assertEquals(0, slot.childCount)
                assertFalse(press.hasLease)
                assertNull(pool.pressedDocument)
                old.onPageCommitVisible(hidden, url)
                assertNull(hidden.committedReaderDocumentUrl)
                press.stage(slot, 320, 480, html, source, configProvider)
                assertEquals(0, slot.childCount)
            } finally {
                press.close()
            }
        }
    }

    @Test
    fun wrongRowUnselectedPageAndForeignContextCannotClaimTheLease() = withPool { home, pool, slot ->
        val staged = stagePlain(pool, slot)
        staged.press.use { press ->
            val (account, message, original, _) = staged
            val info = selectedInfo(message, html)
            fun take(active: Boolean = true, context: android.content.Context = home) =
                press.takeSelected(pool, context, info, { account }, { active }, { true })
            assertNull(take(active = false))
            assertNull(take(context = home.applicationContext))
            whenever(message.uid).thenReturn("different")
            assertNull(take())
            whenever(message.uid).thenReturn("pressed")
            assertSame("A quick selection reclaims this unfinished renderer", original, take())
            assertEquals(0, slot.childCount)
            assertFalse(press.hasLease)
            assertNull(pool.pressedDocument)
            assertNull(take())
            pool.release(original)
        }
    }

    @Test
    fun selectedMountReusesOneRendererAndReloadsWhenTheAuthoritativeSourceOrPolicyChanges() {
        listOf(SelectedChange.PART, SelectedChange.ROW, SelectedChange.POLICY,
            SelectedChange.ACCOUNT, SelectedChange.GENERATION).forEach { change ->
            exerciseSelectedMount(change)
        }
    }

    @Test
    fun selectedMountKeepsAnExactCommittedDocumentUntilItsSelectedFence() {
        exerciseSelectedMount(SelectedChange.NONE)
    }

    private enum class SelectedChange {
        NONE, PART, ROW, POLICY, ACCOUNT, GENERATION,
    }

    private fun exerciseSelectedMount(change: SelectedChange) = withPool { home, pool, listSlot ->
        val staged = stagePlain(pool, listSlot)
        staged.press.use { press ->
            val (account, message, renderer, _) = staged
            val passive = shadowOf(renderer).lastLoadDataWithBaseURL
            val passiveClient = renderer.webViewClient
            assertServedInline(renderer, passiveClient, passive.data)
            passiveClient.onPageCommitVisible(renderer, passive.baseUrl)
            assertEquals(passive.baseUrl, renderer.committedReaderDocumentUrl)
            assertEquals(View.INVISIBLE, renderer.visibility)
            assertRendererLayout("staged row for $change", listSlot, renderer, 320)
            when (change) {
                SelectedChange.PART -> whenever(message.messagePartId).thenReturn(23)
                SelectedChange.ROW -> whenever(message.databaseId).thenReturn(24)
                SelectedChange.GENERATION -> ReaderHtmlCache.shared.clear()
                else -> Unit
            }
            val selectedAccount = if (change == SelectedChange.ACCOUNT) mock<LegacyAccount>() else account
            val selectedHtml = if (change == SelectedChange.PART) html.replace("First local message", "Changed selected text") else html
            val info = selectedInfo(message, selectedHtml)
            val container = LayoutInflater.from(home).inflate(R.layout.message_container, listSlot, false) as MessageContainerView
            try {
                container.mountRenderer { target, context ->
                    press.takeSelected(target, context, info, { selectedAccount.takeUnless { change == SelectedChange.POLICY } }, { true }, { true })
                }
                assertSame("$change must keep the same WebView at the normal selected mount", renderer, container.getChildAt(0))
                assertEquals("The old passive mount must be empty", 0, listSlot.childCount)
                assertNull(pool.pressedDocument)
                assertFalse(pool.hasReady)
                assertTrue(renderer.settings.blockNetworkLoads)
                listSlot.addView(container)
                renderer.minimumHeight = 120
                var coversRetired = 0
                container.onDocumentReadyForDraw = { coversRetired++ }
                container.displayMessageViewContainer(info, false, { false }, false, null, mock())
                assertNotSame(passiveClient, renderer.webViewClient)
                assertNull(checkNotNull(passiveClient.shouldInterceptRequest(renderer, request(inlinePrefix))).data)
                assertNull(renderer.webViewClient.shouldInterceptRequest(renderer, request(inlinePrefix)))
                assertEquals(View.INVISIBLE, renderer.visibility)
                assertEquals(0, coversRetired)
                if (change == SelectedChange.NONE) {
                    assertTrue(renderer.schedulingPlainPromotion)
                    assertSame(passive, shadowOf(renderer).lastLoadDataWithBaseURL)
                    layout(listSlot, 320)
                    renderer.viewTreeObserver.dispatchOnPreDraw()
                    assertTrue(renderer.confirmingPlainPromotion)
                    assertEquals(passive.baseUrl, renderer.committedReaderDocumentUrl)
                    assertSame(passive, shadowOf(renderer).lastLoadDataWithBaseURL)
                } else {
                    assertFalse(renderer.schedulingPlainPromotion)
                    assertFalse(renderer.confirmingPlainPromotion)
                    val selected = shadowOf(renderer).lastLoadDataWithBaseURL
                    assertNotEquals(passive.baseUrl, selected.baseUrl)
                    if (change == SelectedChange.PART) assertTrue(selected.data.contains("Changed selected text"))
                    passiveClient.onPageCommitVisible(renderer, passive.baseUrl)
                    assertNull(renderer.committedReaderDocumentUrl)
                    assertEquals(0, coversRetired)
                }
            } finally {
                container.release()
                listSlot.removeView(container)
            }
        }
    }

    private fun assertServedInline(renderer: MessageWebView, client: WebViewClient, projectedHtml: String) {
        val response = checkNotNull(client.shouldInterceptRequest(renderer, request(inlinePrefix)))
        val content = requireNotNull(response.data).bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue(projectedHtml.contains("Content-Security-Policy"))
        assertEquals(projectedHtml, content)
    }

    private fun selectedInfo(message: LocalMessage, html: String) = MessageViewInfo(
        message, false, message, null, false, html, null, emptyList(), null, null, null, emptyList(), null,
    )

    private data class StagedRow(
        val account: LegacyAccount,
        val message: LocalMessage,
        val renderer: MessageWebView,
        val press: PressedReaderDocument,
    )

    private fun stagePlain(pool: ReaderWebViewPool, slot: FrameLayout): StagedRow {
        val account = mock<LegacyAccount>()
        val id = AccountIdFactory.create()
        val reference = MessageReference(id, 5L, "pressed")
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.databaseId).thenReturn(21)
        whenever(row.account).thenReturn(account)
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = PreparedReaderImagePolicy(reference, 21, 22, generation,
            HtmlSettings(false, false), ShowPictures.NEVER, false)
        val configProvider = mock<WebViewConfigProvider>()
        whenever(configProvider.createForMessageView()).thenReturn(config)
        val message = mock<LocalMessage>()
        val folder = mock<LocalFolder>()
        whenever(folder.databaseId).thenReturn(5)
        whenever(message.folder).thenReturn(folder)
        whenever(message.accountId).thenReturn(id)
        whenever(message.uid).thenReturn("pressed")
        whenever(message.isMimeType("text/plain")).thenReturn(true)
        whenever(message.databaseId).thenReturn(21)
        whenever(message.messagePartId).thenReturn(22)
        pool.warm()
        val press = PressedReaderDocument(pool, row, generation)
        press.stage(slot, 320, 480, html, source, configProvider)
        layout(slot, 320)
        return StagedRow(account, message, slot.getChildAt(0) as MessageWebView, press)
    }
}
