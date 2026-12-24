package app.smallthings.email.legacy.view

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
    @Test fun firstApprovalStreamsOfflineReopenIsMessageScoped() {
        val folder = temp.newFolder()
        var withdrawals = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            withdrawals++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(folder, 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, { "a" }) { client }
            assertNull(resolver.openNativePicture(url))
            resolver.activate()
            val stream = checkNotNull(resolver.openNativePicture(url))
            // WebView can consume the declared length and close without an extra EOF callback.
            stream.use { assertArrayEquals(png, java.io.DataInputStream(it).let { d -> ByteArray(png.size).also(d::readFully) }) }
            assertTrue(cache.contains("a", url))
            resolver.retire()
        }
        ReaderImageCache(folder, 1024).use { cache ->
            val first = ReaderImageResolver({ cache }, { "a" }) { error("Cache hit used network") }
            first.activate()
            first.openNativePicture(url)!!.use { assertArrayEquals(png, it.readBytes()) }
            assertNull(cache.read("b", url))
            first.retire()
            assertNull(first.openNativePicture(url))

        }
        assertEquals(1, withdrawals)
    }

    @Test fun growingBudgetDuringAnApprovedDownloadKeepsTheImageForOfflineReopen() {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val folder = temp.newFolder()
        ReaderImageCache(folder, 128).use { cache ->
            val reader = ReaderImageResolver({ cache }, { "a" }) { client }.apply { activate() }
            reader.openNativePicture(url)!!.use { stream ->
                assertEquals(137, stream.read())
                cache.resize(256)
                assertArrayEquals(png.copyOfRange(1, png.size), stream.readBytes())
            }
            reader.retire()
        }
        ReaderImageCache(folder, 256).use { cache ->
            val reopened = ReaderImageResolver({ cache }, { "a" }) { client }
            assertNull(reopened.openNativePicture(url))
            reopened.activate()
            reopened.openNativePicture(url)!!.use { assertArrayEquals(png, it.readBytes()) }
            reopened.retire()
        }
        assertEquals(1, requests)
    }

    @Test fun retirementAndQuotaFailurePreserveOnlyEligibleBytes() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, { "a" }) { client }.apply { activate() }
            val stream = checkNotNull(resolver.openNativePicture(url))
            assertEquals("image/png", (stream as ReaderImageResolver.VerifiedPicture).mime)
            assertEquals(137, stream.read())
            resolver.retire()
            try { stream.skip(1); fail("retired skip") } catch (_: IOException) { }
            try { stream.read(); fail("retired stream") } catch (_: IOException) { }
            stream.close()
            assertFalse(cache.contains("a", url))
            cache.resize(64)
            val fresh = ReaderImageResolver({ cache }, { "a" }) { client }.apply { activate() }
            assertArrayEquals(png, fresh.openNativePicture(url)!!.use { it.readBytes() })
            assertFalse(cache.contains("a", url))
            assertNull(fresh.openNativePicture("http://example.invalid/image"))
            assertNull(fresh.openNativePicture("https://user:secret@example.invalid/image"))
            fresh.retire()
        }
    }

    @Test fun unknownLengthNeedsEofBeforeCaching() {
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
            val first = ReaderImageResolver({ cache }, { "a" }) { client }.apply { activate() }
            first.openNativePicture(url)!!.use { input ->
                java.io.DataInputStream(input).readFully(ByteArray(png.size))
            }
            assertFalse(cache.contains("a", url))
            first.openNativePicture(url)!!.use { input -> assertArrayEquals(png, input.readBytes()) }
            assertTrue(cache.contains("a", url))
            first.retire()
            cache.clear()
            assertFalse(cache.contains("a", url))
        }
    }

    @Test fun unsupportedRedirectAndMislabeledImageAreRejected() {
        var code = 302
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .header("Location", "https://another.invalid/target")
                .body("<html/>".toResponseBody("image/png".toMediaType())).build()
        }.build()
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val resolver = ReaderImageResolver({ cache }, { "a" }) { client }.apply { activate() }
            assertNull(resolver.openNativePicture(url))
            code = 200
            assertNull(resolver.openNativePicture(url))
            assertEquals(2, calls)
            assertFalse(cache.contains("a", url))
            resolver.retire()
        }
    }
}
