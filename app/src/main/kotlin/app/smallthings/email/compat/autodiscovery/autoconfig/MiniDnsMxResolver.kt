package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.net.Domain
import app.smallthings.email.core.common.net.toDomainOrNull
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request.Builder
import okhttp3.Response
import org.minidns.hla.DnssecResolverApi
import org.minidns.record.MX

internal class MiniDnsMxResolver : MxResolver {
    override fun lookup(domain: Domain): MxLookupResult {
        val result = DnssecResolverApi.INSTANCE.resolve(domain.value, MX::class.java)

        val mxNames = result.answersOrEmptySet
            .sortedBy { it.priority }
            .mapNotNull { it.target.toString().toDomainOrNull() }

        return MxLookupResult(
            mxNames = mxNames,
            isTrusted = if (result.wasSuccessful()) result.isAuthenticData else false,
        )
    }
}

internal class OkHttpFetcher(
    private val okHttpClient: OkHttpClient,
) : HttpFetcher {

    override suspend fun fetch(url: HttpUrl): HttpFetchResult {
        return suspendCancellableCoroutine { cancellableContinuation ->
            val request = Builder()
                .url(url)
                .build()

            val call = okHttpClient.newCall(request)

            cancellableContinuation.invokeOnCancellation {
                call.cancel()
            }

            val responseCallback = object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cancellableContinuation.cancel(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (response.isSuccessful) {
                        val result = HttpFetchResult.SuccessResponse(
                            inputStream = response.body.byteStream(),
                            isTrusted = response.isTrusted(),
                        )
                        cancellableContinuation.resume(result)
                    } else {
                        // We don't care about the body of error responses.
                        response.close()

                        val result = HttpFetchResult.ErrorResponse(response.code)
                        cancellableContinuation.resume(result)
                    }
                }
            }

            call.enqueue(responseCallback)
        }
    }

    private tailrec fun Response.isTrusted(): Boolean {
        val priorResponse = priorResponse
        return when {
            !request.isHttps -> false
            priorResponse == null -> true
            else -> priorResponse.isTrusted()
        }
    }
}
