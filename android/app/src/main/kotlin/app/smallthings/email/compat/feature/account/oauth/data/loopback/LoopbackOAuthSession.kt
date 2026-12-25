package app.smallthings.email.compat.feature.account.oauth.data.loopback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse

internal object LoopbackSessionRegistry {
    private val sessions = ConcurrentHashMap<String, LoopbackOAuthSession>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Synchronized
    fun create(context: Context, request: AuthorizationRequest): LoopbackOAuthSession {
        require(sessions.values.none { it.originalState == request.state })
        val capability = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
        val session = LoopbackOAuthSession(capability, context.packageName, request) {
            cleanupScope.launch {
                delay(RETURN_TIMEOUT_MILLIS)
                release(capability)
            }
        }
        sessions[capability] = session
        session.start()
        return session
    }

    fun find(capability: String?): LoopbackOAuthSession? = capability?.let(sessions::get)

    fun release(capability: String) {
        sessions.remove(capability)?.close()
    }

    private const val RETURN_TIMEOUT_MILLIS = 60_000L
}

/** Keeps only this authorization request alive while its external browser is in front. */
internal class LoopbackOAuthSession(
    val capability: String,
    private val packageName: String,
    private val originalRequest: AuthorizationRequest,
    private val onCompleted: () -> Unit,
) {
    val originalState: String? = originalRequest.state
    @Volatile var ownerTaskId: Int = -1

    sealed interface State {
        data object Preparing : State
        data class Ready(val request: AuthorizationRequest) : State
        data class Complete(val result: Intent) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<State>(State.Preparing)
    val state = mutableState.asStateFlow()
    private val clients = mutableSetOf<Socket>()
    private val slots = Semaphore(8)
    private var server: ServerSocket? = null
    private var completionClient: Socket? = null
    private var browserLaunched = false
    private var resultConsumed = false

    fun start() {
        scope.launch {
            delay(AUTHORIZATION_TIMEOUT_MILLIS)
            complete(AuthorizationException.GeneralErrors.PROGRAM_CANCELED_AUTH_FLOW.toIntent())
        }
        scope.launch {
            try {
                listen()
            } catch (_: Exception) {
                complete(AuthorizationException.GeneralErrors.NETWORK_ERROR.toIntent())
            }
        }
    }

    @Synchronized
    fun takeBrowserRequest(): AuthorizationRequest? {
        val ready = mutableState.value as? State.Ready ?: return null
        if (browserLaunched) return null
        browserLaunched = true
        return ready.request
    }

    @Synchronized
    fun takeResult(): Intent? {
        val complete = mutableState.value as? State.Complete ?: return null
        if (resultConsumed) return null
        resultConsumed = true
        return complete.result
    }

    @Synchronized
    fun hasResult(): Boolean = mutableState.value is State.Complete && !resultConsumed

    fun cancel() {
        complete(AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.toIntent())
    }

    fun close() {
        cancel()
        synchronized(this) {
            runCatching { server?.close() }
            // A visible multiwindow Activity may finish while the callback is sending its return link.
            // The response has no suspension points; its use/finally block owns that socket until written.
            clients.filter { it !== completionClient }.forEach { runCatching { it.close() } }
        }
        scope.cancel()
    }

    private fun listen() {
        val redirect = URI(originalRequest.redirectUri.toString())
        require(redirect.scheme == "http" && redirect.host in setOf("localhost", "127.0.0.1"))
        require(redirect.rawUserInfo == null && redirect.rawQuery == null && redirect.rawFragment == null)
        require(redirect.port == -1 || redirect.port in 1..65535)
        require(!originalRequest.state.isNullOrEmpty())
        require(!originalRequest.codeVerifier.isNullOrEmpty() && originalRequest.codeVerifierChallengeMethod == "S256")

        val listener = ServerSocket()
        listener.reuseAddress = false
        synchronized(this) {
            if (mutableState.value is State.Complete) {
                listener.close()
                return
            }
            server = listener
        }
        listener.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), redirect.port.takeIf { it > 0 } ?: 0))
        val boundRedirect = redirect.withLoopbackPort(listener.localPort)
        // Round-trip the immutable AppAuth request, changing only the listening port.
        val request = AuthorizationRequest.jsonDeserialize(
            originalRequest.jsonSerialize().put("redirectUri", boundRedirect.toASCIIString()),
        )
        val validator = LoopbackCallbackValidator(boundRedirect.toASCIIString(), requireNotNull(request.state))
        synchronized(this) {
            if (mutableState.value is State.Complete) return
            mutableState.value = State.Ready(request)
        }

        while (!listener.isClosed) {
            val client = listener.accept()
            if (!slots.tryAcquire()) {
                client.close()
                continue
            }
            synchronized(this) {
                if (mutableState.value is State.Complete) {
                    client.close()
                    slots.release()
                    return
                }
                clients.add(client)
            }
            scope.launch {
                try {
                    client.use { receive(it, request, validator) }
                } catch (_: Exception) {
                    // A malformed or stalled local connection cannot cancel the authorization.
                } finally {
                    synchronized(this@LoopbackOAuthSession) {
                        clients.remove(client)
                        if (completionClient === client) completionClient = null
                    }
                    slots.release()
                }
            }
        }
    }

    private fun receive(client: Socket, request: AuthorizationRequest, validator: LoopbackCallbackValidator) {
        client.soTimeout = SOCKET_TIMEOUT_MILLIS
        val lines = readHeaders(client) ?: return
        val hostFields = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).equals("Host", ignoreCase = true)) {
                line.substring(colon + 1).trim()
            } else null
        }
        val callback = if (hostFields.size == 1) validator.validate(lines.first(), hostFields.single()) else null
        if (callback == null) {
            respond(client, "400 Bad Request", "", "Invalid request.")
            return
        }
        val uri = Uri.parse(callback.toASCIIString())
        val result = if (uri.getQueryParameter("error") != null) {
            AuthorizationException.fromOAuthRedirect(uri).toIntent()
        } else {
            AuthorizationResponse.Builder(request).fromUri(uri).build().toIntent()
        }
        if (!complete(result, client)) {
            respond(client, "400 Bad Request", "", "Request already completed.")
            return
        }
        // No authorization code, state or verifier is exposed in this return URL or HTML.
        val returnUri = "$packageName.oauth://return/$capability"
        respond(
            client,
            "302 Found",
            "Location: $returnUri\r\n",
            "<!doctype html><meta name=\"referrer\" content=\"no-referrer\"><a href=\"$returnUri\">Continue</a>",
        )
    }

    private fun readHeaders(client: Socket): List<String>? {
        val bytes = ByteArrayOutputStream()
        var ending = 0
        val input = client.getInputStream()
        while (bytes.size() < MAX_HEADER_BYTES) {
            val value = input.read()
            if (value == -1 || value == 0 || value > 127) return null
            bytes.write(value)
            ending = (ending shl 8) or value
            if (ending == 0x0d0a0d0a) {
                val lines = bytes.toString("US-ASCII").removeSuffix("\r\n\r\n").split("\r\n")
                return lines.takeIf { it.size <= MAX_HEADER_LINES && it.isNotEmpty() }
            }
        }
        return null
    }

    private fun respond(client: Socket, status: String, extraHeaders: String, body: String) {
        val content = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\n" +
            "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
            "Content-Security-Policy: default-src 'none'\r\nContent-Type: text/html; charset=utf-8\r\n" +
            extraHeaders + "Content-Length: ${content.size}\r\n\r\n"
        client.getOutputStream().apply {
            write(headers.toByteArray(Charsets.US_ASCII))
            write(content)
            flush()
        }
    }

    @Synchronized
    private fun complete(result: Intent, keepOpen: Socket? = null): Boolean {
        if (mutableState.value is State.Complete) return false
        completionClient = keepOpen
        mutableState.value = State.Complete(result)
        runCatching { server?.close() }
        clients.filter { it !== keepOpen }.forEach { runCatching { it.close() } }
        onCompleted()
        return true
    }

    private companion object {
        const val AUTHORIZATION_TIMEOUT_MILLIS = 300_000L
        const val SOCKET_TIMEOUT_MILLIS = 2_000
        const val MAX_HEADER_BYTES = 16_384
        const val MAX_HEADER_LINES = 64
    }
}
