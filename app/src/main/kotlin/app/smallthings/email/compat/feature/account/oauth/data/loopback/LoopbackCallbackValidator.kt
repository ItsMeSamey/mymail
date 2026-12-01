package app.smallthings.email.compat.feature.account.oauth.data.loopback

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

/** Validates the HTTP callback before any AppAuth response is constructed. */
internal class LoopbackCallbackValidator(redirect: String, private val expectedState: String) {
    private val expected = URI(redirect)

    init {
        require(expected.scheme == "http")
        require(expected.host == "localhost" || expected.host == "127.0.0.1")
        require(expected.port in 1..65535)
        require(expected.rawUserInfo == null && expected.rawQuery == null && expected.rawFragment == null)
        require(expectedState.isNotEmpty())
    }

    fun validate(requestLine: String, host: String?): URI? = runCatching {
        require(requestLine.length <= MAX_REQUEST_LINE)
        val parts = requestLine.split(' ')
        require(parts.size == 3 && parts[0] == "GET")
        require(parts[2] == "HTTP/1.1" || parts[2] == "HTTP/1.0")
        require(host.equals(expected.rawAuthority, ignoreCase = true))
        val target = parts[1]
        require(target.startsWith("/") && !target.startsWith("//"))
        val relative = URI(target)
        require(!relative.isAbsolute && relative.rawAuthority == null && relative.rawFragment == null)
        require(relative.rawPath == expected.rawPath.ifEmpty { "/" })
        val parameters = linkedMapOf<String, String>()
        require(!relative.rawQuery.isNullOrEmpty())
        relative.rawQuery.split('&').forEach { field ->
            val pair = field.split('=', limit = 2)
            require(pair.size == 2)
            val key = URLDecoder.decode(pair[0], "UTF-8")
            val value = URLDecoder.decode(pair[1], "UTF-8")
            require(key.isNotEmpty() && key !in parameters)
            require(key.none(Char::isISOControl) && value.none(Char::isISOControl))
            parameters[key] = value
        }
        val state = parameters["state"] ?: error("Missing state")
        require(MessageDigest.isEqual(state.toByteArray(Charsets.UTF_8), expectedState.toByteArray(Charsets.UTF_8)))
        require(parameters.keys.none { it in setOf("access_token", "id_token", "token_type") })
        val code = parameters["code"]
        val error = parameters["error"]
        require((!code.isNullOrEmpty() && error == null) || (!error.isNullOrEmpty() && code == null))
        URI("http://${expected.rawAuthority}$target")
    }.getOrNull()

    private companion object {
        const val MAX_REQUEST_LINE = 8192
    }
}


/** Replaces only the port, retaining the exact registered raw path, including escaped separators. */
internal fun URI.withLoopbackPort(port: Int): URI {
    require(scheme == "http" && host in setOf("localhost", "127.0.0.1"))
    require(rawUserInfo == null && rawQuery == null && rawFragment == null)
    require(port in 1..65535)
    return URI("http://$host:$port${rawPath.orEmpty()}")
}
