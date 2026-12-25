package app.smallthings.email.legacy.mail.store.imap

import androidx.annotation.VisibleForTesting
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.power.WakeLock
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.InputStream
import java.io.OutputStream
import java.io.Serializable
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal fun setUpImapCompression(
    socketInput: InputStream,
    socketOutput: OutputStream,
    install: (InputStream, OutputStream) -> Unit,
) {
    val inflater = Inflater(true)
    var deflater: Deflater? = null
    var installed = false
    try {
        deflater = Deflater(Deflater.BEST_SPEED, true)
        val input = object : InflaterInputStream(socketInput, inflater) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    inf.end()
                }
            }
        }
        // RFC 4978 requires one raw stream whose peer can read a command at each flush.
        val output = object : DeflaterOutputStream(socketOutput, deflater, true) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    def.end()
                }
            }
        }
        install(input, output)
        installed = true
    } finally {
        if (!installed) {
            inflater.end()
            deflater?.end()
        }
    }
}

interface ImapFolderIdler {
    fun idle(): IdleResult
    fun refresh()
    fun stop()

    companion object {
        private val connectionProvider = object : ImapConnectionProvider {
            override fun getConnection(folder: ImapFolder): ImapConnection? {
                require(folder is RealImapFolder)
                return folder.connection
            }
        }

        fun create(
            idleRefreshManager: IdleRefreshManager,
            wakeLock: WakeLock,
            imapStore: ImapStore,
            folderServerId: String,
            idleRefreshTimeoutProvider: IdleRefreshTimeoutProvider,
        ): ImapFolderIdler {
            return RealImapFolderIdler(
                idleRefreshManager,
                wakeLock,
                imapStore,
                connectionProvider,
                folderServerId,
                idleRefreshTimeoutProvider,
            )
        }
    }
}

enum class IdleResult {
    SYNC,
    STOPPED,
    NOT_SUPPORTED,
}

/**
 * Represents a single response from the IMAP server.
 *
 * Tagged responses have a non-null tag.
 * Untagged responses have a null tag.
 * Continuation requests are identified with a `+`.
 * The object will contain all of the available tokens at the time the response is received.
 */
internal class ImapResponse private constructor(
    var callback: ImapResponseCallback?,
    val isContinuationRequested: Boolean,
    val tag: String?,
) : ImapList(), Serializable {

    companion object {
        private const val serialVersionUID: Long = 6886458551615975669L

        @JvmStatic
        fun newContinuationRequest(callback: ImapResponseCallback?): ImapResponse {
            return ImapResponse(callback, true, null)
        }

        @JvmStatic
        fun newUntaggedResponse(callback: ImapResponseCallback?): ImapResponse {
            return ImapResponse(callback, false, null)
        }

        @JvmStatic
        fun newTaggedResponse(callback: ImapResponseCallback?, tag: String): ImapResponse {
            return ImapResponse(callback, false, tag)
        }
    }

    val isTagged: Boolean
        get() = tag != null

    override fun toString(): String {
        val displayTag = if (isContinuationRequested) "+" else tag
        return "#$displayTag# ${super.toString()}"
    }
}

internal fun interface ImapResponseCallback {
    /**
     * Callback method that is called by the parser when a literal string
     * is found in an IMAP response.
     *
     * @param response ImapResponse object with the fields that have been
     *                 parsed up until now (excluding the literal string).
     * @param literal  FixedLengthInputStream that can be used to access
     *                 the literal string.
     *
     * @return an Object that will be put in the ImapResponse object at the
     *         place of the literal string.
     *
     * @throws java.io.IOException passed-through if thrown by FixedLengthInputStream
     * @throws Exception if something goes wrong. Parsing will be resumed
     *                   and the exception will be thrown after the
     *                   complete IMAP response has been parsed.
     */
    @Throws(Exception::class)
    fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any?
}

/**
 * Settings source for IMAP. Implemented in order to remove coupling between [ImapStore] and [ImapConnection].
 */
internal interface ImapSettings {
    val host: String
    val port: Int
    val connectionSecurity: ConnectionSecurity
    val authType: AuthType
    val username: String
    val password: String?
    val clientCertificateAlias: String?
    val useCompression: Boolean
    val clientInfo: ImapClientInfo?

    var pathPrefix: String?
    var pathDelimiter: String?
    fun setCombinedPrefix(prefix: String?)
}

interface ImapStore {
    /**
     * The IMAP prefix combined with the Path delimiter given by the server.
     */
    val combinedPrefix: String?

    @Throws(MessagingException::class)
    fun checkSettings()

    fun getFolder(name: String): ImapFolder

    @Throws(MessagingException::class)
    fun getFolders(): List<FolderListItem>

    fun closeAllConnections()

    fun fetchImapPrefix()

    companion object : ImapStoreFactory {
        override fun create(
            serverSettings: ServerSettings,
            config: ImapStoreConfig,
            trustedSocketFactory: TrustedSocketFactory,
            oauthTokenProvider: OAuth2TokenProvider?,
        ): ImapStore {
            return RealImapStore(serverSettings, config, trustedSocketFactory, oauthTokenProvider)
        }
    }
}

fun interface ImapStoreFactory {
    fun create(
        serverSettings: ServerSettings,
        config: ImapStoreConfig,
        trustedSocketFactory: TrustedSocketFactory,
        oauthTokenProvider: OAuth2TokenProvider?,
    ): ImapStore
}

/**
 * Extract IMAP-specific server settings from [ServerSettings]
 */
object ImapStoreSettings {
    @VisibleForTesting
    const val AUTODETECT_NAMESPACE_KEY = "autoDetectNamespace"

    @VisibleForTesting
    const val PATH_PREFIX_KEY = "pathPrefix"

    @VisibleForTesting
    const val SEND_CLIENT_INFO = "sendClientInfo"

    @VisibleForTesting
    const val CLIENT_ID_PRESET_KEY = "clientIdPresetKey"

    @VisibleForTesting
    const val CLIENT_ID_CUSTOM_NAME = "clientIdCustomName"

    @VisibleForTesting
    const val CLIENT_ID_CUSTOM_VERSION = "clientIdCustomVersion"

    @VisibleForTesting
    const val CLIENT_ID_OAUTH_CLIENT_ID = "clientIdOauthClientId"

    @VisibleForTesting
    const val CLIENT_ID_OAUTH_REDIRECT_URI = "clientIdOauthRedirectUri"

    @VisibleForTesting
    const val USE_COMPRESSION = "useCompression"

    @JvmStatic
    val ServerSettings.autoDetectNamespace: Boolean
        get() = extra[AUTODETECT_NAMESPACE_KEY]?.toBoolean() ?: true

    @JvmStatic
    val ServerSettings.pathPrefix: String?
        get() = extra[PATH_PREFIX_KEY]

    @JvmStatic
    val ServerSettings.isUseCompression: Boolean
        get() = extra[USE_COMPRESSION]?.toBoolean() ?: true

    @JvmStatic
    val ServerSettings.isSendClientInfo: Boolean
        get() = extra[SEND_CLIENT_INFO]?.toBoolean() ?: true

    @JvmStatic
    val ServerSettings.clientIdPresetKey: String?
        get() = extra[CLIENT_ID_PRESET_KEY]?.takeIf { it.isNotEmpty() }

    @JvmStatic
    val ServerSettings.clientIdCustomName: String?
        get() = extra[CLIENT_ID_CUSTOM_NAME]?.takeIf { it.isNotEmpty() }

    @JvmStatic
    val ServerSettings.clientIdCustomVersion: String?
        get() = extra[CLIENT_ID_CUSTOM_VERSION]?.takeIf { it.isNotEmpty() }

    @JvmStatic
    val ServerSettings.clientIdOauthClientId: String?
        get() = extra[CLIENT_ID_OAUTH_CLIENT_ID]?.takeIf { it.isNotEmpty() }

    @JvmStatic
    val ServerSettings.clientIdOauthRedirectUri: String?
        get() = extra[CLIENT_ID_OAUTH_REDIRECT_URI]?.takeIf { it.isNotEmpty() }

    // Note: These extras are currently held in the instance referenced by Account.incomingServerSettings
    @JvmStatic
    fun createExtra(autoDetectNamespace: Boolean, pathPrefix: String?): Map<String, String?> {
        return mapOf(
            AUTODETECT_NAMESPACE_KEY to autoDetectNamespace.toString(),
            PATH_PREFIX_KEY to pathPrefix,
        )
    }

    // Note: These extras are required when creating an ImapStore instance.
    fun createExtra(
        autoDetectNamespace: Boolean,
        pathPrefix: String?,
        useCompression: Boolean,
        sendClientInfo: Boolean,
        clientIdPresetKey: String? = null,
        clientIdCustomName: String? = null,
        clientIdCustomVersion: String? = null,
        clientIdOauthClientId: String? = null,
        clientIdOauthRedirectUri: String? = null,
    ): Map<String, String?> {
        val extras = mutableMapOf(
            AUTODETECT_NAMESPACE_KEY to autoDetectNamespace.toString(),
            PATH_PREFIX_KEY to pathPrefix,
            USE_COMPRESSION to useCompression.toString(),
            SEND_CLIENT_INFO to sendClientInfo.toString(),
        )
        if (clientIdPresetKey != null) {
            extras[CLIENT_ID_PRESET_KEY] = clientIdPresetKey
        }
        if (clientIdCustomName != null) {
            extras[CLIENT_ID_CUSTOM_NAME] = clientIdCustomName
        }
        if (clientIdCustomVersion != null) {
            extras[CLIENT_ID_CUSTOM_VERSION] = clientIdCustomVersion
        }
        if (clientIdOauthClientId != null) {
            extras[CLIENT_ID_OAUTH_CLIENT_ID] = clientIdOauthClientId
        }
        if (clientIdOauthRedirectUri != null) {
            extras[CLIENT_ID_OAUTH_REDIRECT_URI] = clientIdOauthRedirectUri
        }
        return extras
    }
}

/*
 * Copyright (C) 2012 The K-9 Dog Walkers
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
/**
 * Utility methods for use with IMAP.
 */
internal object ImapUtility {
    /**
     * Encode a string to be able to use it in an IMAP command.
     *
     * "A quoted string is a sequence of zero or more 7-bit characters,
     *  excluding CR and LF, with double quote (<">) characters at each
     *  end." - Section 4.3, RFC 3501
     *
     * Double quotes and backslash are escaped by prepending a backslash.
     *
     * @param str The input string (only 7-bit characters allowed).
     * @return The string encoded as quoted (IMAP) string.
     */
    // TODO use a literal string
    @JvmStatic
    fun encodeString(str: String): String {
        return "\"" + str
            .replace(oldValue = "\\", newValue = "\\\\")
            .replace(oldValue = "\"", newValue = "\\\"") + "\""
    }

    internal fun combineFlags(flags: Iterable<Flag>, canCreateForwardedFlag: Boolean): String =
        app.smallthings.email.backend.MailBackend.writeFlags(flags, canCreateForwardedFlag)
}

internal interface InternalImapStore {
    val logLabel: String
    val config: ImapStoreConfig

    /**
     * The IMAP prefix combined with the Path delimiter given by the server.
     */
    val combinedPrefix: String?

    fun getPermanentFlagsIndex(): MutableSet<Flag>
}

internal class NegativeImapResponseException(
    message: String?,
    private val responses: List<ImapResponse>,
) : MessagingException(message, true) {

    init {
        require(responses.isNotEmpty()) { "List of responses must not be empty" }
    }

    val lastResponse: ImapResponse
        get() = responses.last()

    val responseText: String? by lazy { ResponseTextExtractor.getResponseText(lastResponse) }

    val alertText: String? by lazy { AlertResponse.getAlertText(lastResponse) }

    fun wasByeResponseReceived(): Boolean {
        return responses.any { it.isByeResponse }
    }

    private val ImapResponse.isByeResponse: Boolean
        get() = !isTagged && isNotEmpty() && ImapResponseParser.equalsIgnoreCase(first(), Responses.BYE)
}

internal object Responses {
    const val CAPABILITY: String = "CAPABILITY"
    const val NAMESPACE: String = "NAMESPACE"
    const val LIST: String = "LIST"
    const val LSUB: String = "LSUB"
    const val OK: String = "OK"
    const val NO: String = "NO"
    const val BAD: String = "BAD"
    const val PREAUTH: String = "PREAUTH"
    const val BYE: String = "BYE"
    const val EXISTS: String = "EXISTS"
    const val EXPUNGE: String = "EXPUNGE"
    const val PERMANENTFLAGS: String = "PERMANENTFLAGS"
    const val COPYUID: String = "COPYUID"
    const val SEARCH: String = "SEARCH"
    const val UIDVALIDITY: String = "UIDVALIDITY"
    const val ENABLED: String = "ENABLED"
}
