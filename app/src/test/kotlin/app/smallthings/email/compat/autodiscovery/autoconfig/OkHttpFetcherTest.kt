package app.smallthings.email.compat.autodiscovery.autoconfig

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class OkHttpFetcherTest {
    @Test
    fun shouldHandleNonexistentUrl() = runTest {
        val missingHostDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(hostname)
        }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(missingHostDns).build()
        val fetcher = OkHttpFetcher(client)
        val nonExistentUrl =
            "https://autoconfig.domain.invalid/mail/config-v1.1.xml?emailaddress=test%40domain.example".toHttpUrl()

        assertFailure {
            fetcher.fetch(nonExistentUrl)
        }.isInstanceOf<UnknownHostException>()
    }

    @Test
    fun shouldHandleEmptyResponse() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("").setResponseCode(204))
            server.start()
            val fetcher = OkHttpFetcher(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())

            val result = fetcher.fetch(server.url("/empty/"))

            assertThat(result).isInstanceOf<HttpFetchResult.SuccessResponse>().all {
                prop(HttpFetchResult.SuccessResponse::inputStream).transform { it.available() }.isEqualTo(0)
            }
        }
    }
}
