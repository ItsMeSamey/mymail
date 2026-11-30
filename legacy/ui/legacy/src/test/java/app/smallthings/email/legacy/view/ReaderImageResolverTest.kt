package app.smallthings.email.legacy.view

import android.net.Uri
import android.webkit.WebResourceRequest
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class ReaderImageResolverTest {
    @get:Rule val temp = TemporaryFolder()
    private val url = "https://fixtures.invalid/image.png"
    private val png = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQb3r8HwAErAJ8/twQVwAAAABJRU5ErkJggg==",
    )
    private fun request(value: String, headers: Map<String, String> = mapOf("Accept" to "image/png")) =
        object : WebResourceRequest {
            override fun getUrl() = Uri.parse(value)
            override fun isForMainFrame() = false
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = headers
        }

    private fun document(key: String) =
        ReaderImageDocument(key, setOf(url), mapOf("fixture" to url), ReaderHtmlCache.shared.currentGeneration())

    @Test fun firstApprovalStreamsOfflineReopenIsMessageScoped() {
        val folder = temp.newFolder()
        var withdrawals = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            withdrawals++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(folder, 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, document("a"), true) { client }
            assertNull(resolver.intercept(request(url))!!.data)
            resolver.activate()
            val stream = resolver.intercept(request(url))!!.data
            // WebView can consume the declared length and close without an extra EOF callback.
            stream.use { assertArrayEquals(png, java.io.DataInputStream(it).let { d -> ByteArray(png.size).also(d::readFully) }) }
            assertTrue(cache.contains("a", url))
            resolver.retire()
        }
        ReaderImageCache(folder, 1024).use { cache ->
            fun offline(key: String) = ReaderImageResolver({ cache }, document(key), false) { error("Offline used network") }
                .apply { activate() }
            val first = offline("a")
            assertArrayEquals(png, first.intercept(request("cid:fixture"))!!.data.use { it.readBytes() })
            assertNull(first.intercept(request(url))!!.data)
            assertNull(offline("b").intercept(request("cid:fixture"))!!.data)
            cache.clear()
            assertNull(first.intercept(request("cid:fixture"))!!.data)
            first.retire()
        }
        assertEquals(1, withdrawals)
    }

    @Test fun retirementAndQuotaFailurePreserveOnlyEligibleBytes() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, document("a"), true) { client }.apply { activate() }
            val stream = resolver.intercept(request(url))!!.data
            assertEquals(137, stream.read())
            resolver.retire()
            try { stream.read(); fail("retired stream") } catch (_: IOException) { }
            stream.close()
            assertFalse(cache.contains("a", url))
            cache.resize(64)
            val fresh = ReaderImageResolver({ cache }, document("a"), true) { client }.apply { activate() }
            assertArrayEquals(png, fresh.intercept(request(url))!!.data.use { it.readBytes() })
            assertFalse(cache.contains("a", url))
            assertNull(fresh.intercept(request(url, mapOf("Accept" to "text/css"))))
            assertNull(fresh.intercept(request(url, mapOf("Cookie" to "fixture"))))
            fresh.retire()
        }
    }

    @Test fun unknownLengthNeedsEofAndMissIsReportedOnce() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val source = Buffer().write(png)
            val body = object : ResponseBody() {
                override fun contentLength() = -1L
                override fun contentType() = "image/png".toMediaType()
                override fun source() = source
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val first = ReaderImageResolver({ cache }, document("a"), true) { client }.apply { activate() }
            first.intercept(request(url))!!.data.use { input ->
                java.io.DataInputStream(input).readFully(ByteArray(png.size))
            }
            assertFalse(cache.contains("a", url))
            first.intercept(request(url))!!.data.use { input -> assertArrayEquals(png, input.readBytes()) }
            assertTrue(cache.contains("a", url))
            first.retire()
            cache.clear()
            var misses = 0
            val offline = ReaderImageResolver({ cache }, document("a"), false, { misses++ }) { error("network") }
            offline.activate()
            repeat(2) { assertNull(offline.intercept(request("cid:fixture"))!!.data) }
            assertEquals(1, misses)
            offline.retire()
        }
    }

    @Test fun unsupportedRedirectAndMislabeledImageReturnToChromium() {
        var code = 302
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .header("Location", "https://another.invalid/target")
                .body("<html/>".toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, document("a"), true) { client }.apply { activate() }
            assertNull(resolver.intercept(request(url)))
            code = 200
            assertNull(resolver.intercept(request(url)))
            assertEquals(2, calls)
            assertFalse(cache.contains("a", url))
            resolver.retire()
        }
    }
}
