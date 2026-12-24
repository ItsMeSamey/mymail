package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isSendClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isUseCompression
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import java.io.IOException
import java.util.Deque
import java.util.LinkedList
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log

private const val TAG = "RealImapStore"

internal open class RealImapStore(
    private val serverSettings: ServerSettings,
    override val config: ImapStoreConfig,
    private val trustedSocketFactory: TrustedSocketFactory,
    private val oauthTokenProvider: OAuth2TokenProvider?,
) : ImapStore, ImapConnectionManager, InternalImapStore {
    private val host: String = checkNotNull(serverSettings.host)

    private var pathPrefix: String?

    private var _combinedPrefix: String? = null
    override val combinedPrefix: String?
        get() = _combinedPrefix ?: pathPrefix?.let { MailBackend.namespace(it, pathDelimiter) }
            .also { _combinedPrefix = it }

    private var pathDelimiter: String? = null

    private val permanentFlagsIndex: MutableSet<Flag> = mutableSetOf()
    private val connections: Deque<ImapConnection> = LinkedList()

    @Volatile
    private var connectionGeneration = 1

    init {
        require(serverSettings.type == "imap") { "Expected IMAP ServerSettings" }

        val autoDetectNamespace = serverSettings.autoDetectNamespace
        val pathPrefixSetting = serverSettings.pathPrefix

        // Make extra sure pathPrefix is null if "auto-detect namespace" is configured
        pathPrefix = if (autoDetectNamespace) null else pathPrefixSetting
    }

    override fun getFolder(name: String): ImapFolder {
        return RealImapFolder(
            internalImapStore = this,
            connectionManager = this,
            serverId = name,
        )
    }

    override fun fetchImapPrefix() {
        if (combinedPrefix != null) return

        val connection = createImapConnection()
        try {
            connection.open()
            if (connection.hasCapability(Capabilities.NAMESPACE)) {
                val responses = connection.executeSimpleCommand(Commands.NAMESPACE)
                NamespaceResponse.parse(responses)?.let { response ->
                    pathPrefix = FolderNameCodec.decode(response.prefix, connection.isUtf8AcceptCapable)
                    pathDelimiter = response.hierarchyDelimiter
                    _combinedPrefix = null
                }
            }
        } finally {
            connection.close()
        }
    }

    @Throws(MessagingException::class)
    override fun getFolders(): List<FolderListItem> {
        val connection = getConnection()

        return try {
            val subscriptions = config.isSubscribedFoldersOnly()
            val folders = listFolders(connection, null, subscriptions)
            if (subscriptions) listFolders(connection, folders, subscriptions) else folders
        } catch (e: AuthenticationFailedException) {
            connection.close()
            throw e
        } catch (e: IOException) {
            connection.close()
            throw MessagingException("Unable to get folder list.", e)
        } catch (e: MessagingException) {
            connection.close()
            throw MessagingException("Unable to get folder list.", e)
        } finally {
            releaseConnection(connection)
        }
    }

    @Throws(IOException::class, MessagingException::class)
    private fun listFolders(connection: ImapConnection, listed: List<FolderListItem>?, subscriptions: Boolean): List<FolderListItem> {
        val subscribedOnly = listed != null
        connection.open()
        val special = !subscribedOnly && connection.supportsListExtended
        val wirePrefix = FolderNameCodec.encode(combinedPrefix.orEmpty(), connection.isUtf8AcceptCapable)
        // The discovery driver owns the stream through tagged completion.
        // Never pool it afterwards, since it may have read ahead. Extended
        // LIST, prefixed namespaces and LSUB retain their negotiated syntax.
        val listResponses = if (connection is RealImapConnection && !special && !subscribedOnly &&
            !subscriptions && wirePrefix.isEmpty() && !connection.isUtf8AcceptCapable
        ) {
            try {
                ListResponse.fromPimalaya(connection.discoverMailboxes(detailed = true))
            } finally {
                connection.close()
            }
        } else {
            val command = MailBackend.listing(wirePrefix, subscribedOnly, special)
            ListResponse.parse(connection.executeSimpleCommand(command), subscribedOnly, strict = true)
        }
        val plan = FolderRoleBackend.discover(host, subscribedOnly, listResponses,
            { it.name }, { it.attributes }, { it.hierarchyDelimiter }, listed)
        val n = listResponses.size
        val fallback = plan.last() != 0
        val previous = pathDelimiter
        val initialPrefix = combinedPrefix.orEmpty()
        val transition = if (previous == null) plan[plan.size - 2] else -1
        if (previous == null && n > 0) {
            pathDelimiter = listResponses.getOrNull(transition)?.hierarchyDelimiter
            _combinedPrefix = null
        }
        if (listed != null) {
            if (fallback) return listOf(listed.first().copy(fallbackInbox = true))
            return listed.filterIndexed { i, _ -> plan[n + i] == 1 }
        }

        // Output slots are keyed by first insertion, not the winning LIST
        // row's position. Project the delimiter in effect *at the winner*.
        val prefix = combinedPrefix.orEmpty()
        return buildList {
            add(FolderListItem(RealImapFolder.INBOX, RealImapFolder.INBOX, FolderType.INBOX, pathDelimiter, fallback))
            for (i in listResponses.indices) {
                val winner = plan[n + i]
                if (winner < 0) continue
                val id = listResponses[winner].name
                val early = winner < transition
                add(FolderListItem(id, id.removePrefix(if (early) initialPrefix else prefix),
                    FolderType.fromNativeRole(plan[winner]), if (early) previous else pathDelimiter))
            }
        }
    }

    @Throws(MessagingException::class, IOException::class)
    override fun checkSettings() {
        val connection = createImapConnection()
        try {
            connection.open()
            if (connection is RealImapConnection) connection.discoverMailboxes(detailed = false)
        } finally {
            connection.close()
        }
    }

    @Throws(MessagingException::class)
    override fun getConnection(): ImapConnection {
        while (true) {
            val connection = synchronized(connections) { connections.poll() } ?: return createImapConnection()

            try {
                connection.executeSimpleCommand(Commands.NOOP)

                // If the command completes without an error this connection is still usable.
                return connection
            } catch (ioe: IOException) {
                connection.close()
            }
        }
    }

    override fun releaseConnection(connection: ImapConnection?) {
        if (connection == null || !connection.isConnected) return
        if (connection.connectionGeneration == connectionGeneration) {
            synchronized(connections) { connections.offer(connection) }
        } else {
            connection.close()
        }
    }

    override fun closeAllConnections() {
        Log.v(TAG, "ImapStore.closeAllConnections()")

        val retired = synchronized(connections) {
            connections.toList().also {
                connectionGeneration++
                connections.clear()
            }
        }
        for (connection in retired) connection.close()
    }

    open fun createImapConnection(): ImapConnection {
        return RealImapConnection(
            StoreImapSettings(),
            trustedSocketFactory,
            oauthTokenProvider,
            connectionGeneration,
        )
    }

    override val logLabel: String
        get() = config.logLabel

    override fun getPermanentFlagsIndex() = permanentFlagsIndex

    private inner class StoreImapSettings : ImapSettings {
        override val host: String = this@RealImapStore.host
        override val port: Int = serverSettings.port
        override val connectionSecurity: ConnectionSecurity = serverSettings.connectionSecurity
        override val authType: AuthType = serverSettings.authenticationType
        override val username: String = serverSettings.username
        override val password: String? = serverSettings.password
        override val clientCertificateAlias: String? = serverSettings.clientCertificateAlias

        override val useCompression: Boolean = serverSettings.isUseCompression

        override val clientInfo: ImapClientInfo?
            get() {
                val provider = config.clientInfoProvider()
                return if (provider != null) provider() else resolveClientInfo()
            }

        private fun resolveClientInfo(): ImapClientInfo? {
            return resolveImapClientInfo(
                isSendClientInfo = serverSettings.isSendClientInfo,
                perAccountPresetKey = serverSettings.clientIdPresetKey,
                perAccountCustomName = serverSettings.clientIdCustomName,
                perAccountCustomVersion = serverSettings.clientIdCustomVersion,
                defaultPresetKey = config.defaultClientIdPresetKey(),
                defaultClientInfo = config.clientInfo(),
            )
        }

        override var pathPrefix: String?
            get() = this@RealImapStore.pathPrefix
            set(value) {
                this@RealImapStore.pathPrefix = value
            }

        override var pathDelimiter: String?
            get() = this@RealImapStore.pathDelimiter
            set(value) {
                this@RealImapStore.pathDelimiter = value
            }

        override fun setCombinedPrefix(prefix: String?) {
            _combinedPrefix = prefix
        }
    }
}

fun resolveImapClientInfo(
    isSendClientInfo: Boolean,
    perAccountPresetKey: String?,
    perAccountCustomName: String?,
    perAccountCustomVersion: String?,
    defaultPresetKey: String?,
    defaultClientInfo: ImapClientInfo? = null,
): ImapClientInfo? {
    if (!isSendClientInfo) return null
    val explicitKey = perAccountPresetKey?.takeUnless { it.isBlank() || it == ClientIdPresets.DEFAULT_KEY }
    val effectiveKey = explicitKey ?: defaultPresetKey
    if (effectiveKey == ClientIdPresets.CUSTOM_KEY) {
        val name = perAccountCustomName?.takeIf(::isSafeClientIdValue) ?: return null
        val version = perAccountCustomVersion?.takeIf(::isSafeClientIdValue) ?: return null
        return ImapClientInfo(appName = name, appVersion = version)
    }
    if (explicitKey != null && ClientIdPresets.fromKey(explicitKey) == null) return null
    val preset = effectiveKey?.let(ClientIdPresets::fromKey)
        ?: defaultPresetKey?.let(ClientIdPresets::fromKey)
    return preset?.let { ImapClientInfo(appName = it.appName, appVersion = it.appVersion) }
        ?: defaultClientInfo
}

internal fun isSafeClientIdValue(value: String): Boolean =
    value.isNotBlank() && value.length <= 256 && value.none { it.code < 32 || it.code in 127..159 }

private val ImapConnection.supportsListExtended: Boolean
    get() = hasCapability(Capabilities.SPECIAL_USE) && hasCapability(Capabilities.LIST_EXTENDED)
