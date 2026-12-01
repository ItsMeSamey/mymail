package app.smallthings.email.compat.autodiscovery.autoconfig

import okhttp3.HttpUrl

internal interface HttpFetcher {
    suspend fun fetch(url: HttpUrl): HttpFetchResult
}
