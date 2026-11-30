package app.smallthings.email.feature.mcp.policy

import java.math.BigDecimal
import java.security.MessageDigest

/**
 * Plain-map codec for a compact JSON journal. The Android adapter supplies JSON IO.
 * Reject corruption/unknown formats; never reset an existing journal to an enabled default.
 */
object PolicyStateCodec {
    const val MAX_JOURNAL_BYTES: Long = 32L * 1024 * 1024
    // Fixed journal envelope/checksum and final newline stay outside the state payload.
    const val MAX_PAYLOAD_BYTES: Long = MAX_JOURNAL_BYTES - 1_024
    private const val FORMAT = 1L

    fun toMap(state: PolicyState): Map<String, Any?> = mapOf(
        "format" to FORMAT,
        "enabled" to state.enabled,
        "revision" to state.revision,
        "connections" to state.connections.values.sortedBy { it.id }.map(::connection),
        "requests" to state.connectionRequests.values.sortedBy { it.id }.map(::request),
        "operations" to state.operations.values.sortedBy { it.id }.map(::operation),
    )

    fun fromMap(value: Map<String, Any?>, limits: PolicyLimits = PolicyLimits()): PolicyState {
        try {
            value.keysExactly("format", "enabled", "revision", "connections", "requests", "operations")
            require(value.long("format") == FORMAT)
            val connections = value.list("connections", limits.maxConnectionRecords).map { readConnection(it.obj()) }
            val requests = value.list("requests", limits.maxConnectionRequestRecords).map { readRequest(it.obj()) }
            val operations = value.list("operations", limits.maxStoredOperations).map { readOperation(it.obj(), limits) }
            require(connections.map { it.id }.distinct().size == connections.size)
            require(requests.map { it.id }.distinct().size == requests.size)
            require(operations.map { it.id }.distinct().size == operations.size)
            require(operations.map { it.connectionId to it.clientOperationId }.distinct().size == operations.size)
            val state = PolicyState(
                enabled = value.bool("enabled"),
                revision = value.long("revision"),
                connections = connections.associateBy { it.id },
                connectionRequests = requests.associateBy { it.id },
                operations = operations.associateBy { it.id },
            )
            require(state.revision >= 0)
            val tokenHashes = state.connections.values.flatMap { connection ->
                (listOf(connection.tokenHash) + connection.sessionCredentials.map { it.hash }).distinct()
            }
            require(tokenHashes.distinct().size == tokenHashes.size)
            require(state.connectionRequests.values.map { it.proofHash }.distinct().size == state.connectionRequests.size)
            require(state.operations.values.all {
                val connection = state.connections[it.connectionId]
                connection != null && it.caller == connection.caller &&
                    it.connectionRevision <= connection.revision && it.globalRevision <= state.revision
            })
            require(estimatedEncodedBytes(state) <= MAX_PAYLOAD_BYTES)
            return state
        } catch (_: Exception) {
            throw IllegalStateException("Invalid MCP policy journal")
        }
    }

    /** Conservative compact-JSON UTF-8 bound, including worst-case escaping of Unicode. */
    fun estimatedEncodedBytes(state: PolicyState): Long = encodedValueBytes(toMap(state)) + 1

    fun encodedStringBytes(value: String): Long {
        var bytes = 2L
        for (character in value) {
            bytes += when (character) {
                '"', '\\' -> 2
                in ' '..'~' -> 1
                else -> 6
            }
        }
        return bytes
    }

    private fun encodedValueBytes(value: Any?): Long = when (value) {
        null -> 4
        is String -> encodedStringBytes(value)
        is Boolean -> if (value) 4 else 5
        is Number -> value.toString().length.toLong()
        is Map<*, *> -> 2L + maxOf(0, value.size - 1) + value.entries.sumOf {
            encodedStringBytes(it.key as String) + 1 + encodedValueBytes(it.value)
        }
        is List<*> -> 2L + maxOf(0, value.size - 1) + value.sumOf(::encodedValueBytes)
        else -> throw IllegalArgumentException("Unsupported policy value")
    }

    private fun caller(value: CallerIdentity) = mapOf(
        "uid" to value.uid, "package" to value.packageName, "installed" to value.firstInstallTime,
        "signers" to value.signerDigests,
    )

    private fun policy(value: ConnectionPolicy) = mapOf(
        "accounts" to value.accountIds.sorted(),
        "permissions" to Capability.entries.associate { it.name to value.mode(it).name },
    )

    private fun connection(value: ConnectionRecord) = mapOf(
        "id" to value.id, "caller" to caller(value.caller), "label" to value.label, "policy" to policy(value.policy),
        "revision" to value.revision, "tokenHash" to value.tokenHash, "created" to value.createdAt, "revoked" to value.revoked,
    ) + buildMap {
        if (value.sessionCredentials.isNotEmpty()) {
            put("sessions", value.sessionCredentials.map { mapOf("hash" to it.hash, "expires" to it.expiresAt) })
        }
        value.sessionSigningKey?.let { put("session_key", it) }
    }

    private fun request(value: ConnectionRequestRecord) = mapOf(
        "id" to value.id, "caller" to caller(value.caller), "label" to value.label, "proofHash" to value.proofHash,
        "created" to value.createdAt, "expires" to value.expiresAt, "state" to value.state.name,
        "policy" to value.approvedPolicy?.let(::policy), "connectionId" to value.connectionId,
    )

    private fun operation(value: OperationRecord) = mapOf(
        "id" to value.id, "connectionId" to value.connectionId, "caller" to caller(value.caller),
        "connectionRevision" to value.connectionRevision, "globalRevision" to value.globalRevision,
        "clientId" to value.clientOperationId, "capability" to value.capability.name,
        "accounts" to value.requestedAccountIds.sorted(), "command" to value.canonicalCommand,
        "commandHash" to value.commandHash, "fingerprint" to value.fingerprint, "summary" to value.summary,
        "created" to value.createdAt, "expires" to value.expiresAt, "state" to value.state.name,
        "dispatchNonce" to value.dispatchNonce, "commitAttempted" to value.commitAttempted,
        "result" to value.resultJson, "error" to value.errorCode, "retryAllowed" to value.retryAllowedByUser,
    )

    private fun readCaller(value: Map<String, Any?>): CallerIdentity {
        value.keysExactly("uid", "package", "installed", "signers")
        val uid = value.long("uid")
        require(uid in 0..Int.MAX_VALUE.toLong())
        return CallerIdentity(
            uid.toInt(), value.string("package", 255), value.long("installed"),
            value.list("signers", 8).map { it as? String ?: invalid() },
        )
    }

    private fun readPolicy(value: Map<String, Any?>): ConnectionPolicy {
        value.keysExactly("accounts", "permissions")
        val accountIds = value.accounts(Int.MAX_VALUE)
        val modes = value.getValue("permissions").obj()
        require(modes.keys.all { key -> Capability.entries.any { it.name == key } })
        val permissions = Capability.entries.associateWith { capability ->
            (modes[capability.name] as? String)?.let(PermissionMode::valueOf) ?: PermissionMode.DENY
        }
        return ConnectionPolicy(accountIds, permissions)
    }

    private fun readConnection(value: Map<String, Any?>): ConnectionRecord {
        val keys = setOf("id", "caller", "label", "policy", "revision", "tokenHash", "created", "revoked")
        require(value.keys.containsAll(keys) && (keys + setOf("sessions", "session_key")).containsAll(value.keys))
        val sessions = if ("sessions" in value) {
            value.list("sessions", MAX_LEGACY_CONNECTION_SESSIONS).map {
                val entry = it.obj()
                entry.keysExactly("hash", "expires")
                SessionCredential(entry.secret("hash"), entry.long("expires"))
            }.also { require(it.isNotEmpty() && it.map(SessionCredential::hash).distinct().size == it.size) }
        } else emptyList()
        val result = ConnectionRecord(
            value.secret("id"), readCaller(value.getValue("caller").obj()), value.label(),
            readPolicy(value.getValue("policy").obj()), value.long("revision"), value.secret("tokenHash"),
            value.long("created"), value.bool("revoked"), sessions,
            if ("session_key" in value) value.secret("session_key") else null,
        )
        require(result.revision >= 0 && result.createdAt >= 0)
        require(sessions.all { it.expiresAt > 0 })
        require(!result.revoked || result.sessionSigningKey == null)
        return result
    }

    private fun readRequest(value: Map<String, Any?>): ConnectionRequestRecord {
        value.keysExactly("id", "caller", "label", "proofHash", "created", "expires", "state", "policy", "connectionId")
        val result = ConnectionRequestRecord(
            value.secret("id"), readCaller(value.getValue("caller").obj()), value.label(), value.secret("proofHash"),
            value.long("created"), value.long("expires"), ConnectionRequestState.valueOf(value.string("state", 32)),
            value["policy"]?.let { readPolicy(it.obj()) }, value.optionalSecret("connectionId"),
        )
        require(result.createdAt >= 0 && result.expiresAt >= result.createdAt)
        require((result.state == ConnectionRequestState.APPROVED) == (result.approvedPolicy != null))
        require((result.state == ConnectionRequestState.CLAIMED) == (result.connectionId != null))
        return result
    }

    private fun readOperation(value: Map<String, Any?>, limits: PolicyLimits): OperationRecord {
        value.keysExactly(
            "id", "connectionId", "caller", "connectionRevision", "globalRevision", "clientId", "capability",
            "accounts", "command", "commandHash", "fingerprint", "summary", "created", "expires", "state",
            "dispatchNonce", "commitAttempted", "result", "error", "retryAllowed",
        )
        val result = OperationRecord(
            id = value.secret("id"), connectionId = value.secret("connectionId"),
            caller = readCaller(value.getValue("caller").obj()),
            connectionRevision = value.long("connectionRevision"), globalRevision = value.long("globalRevision"),
            clientOperationId = value.string("clientId", 128),
            capability = Capability.valueOf(value.string("capability", 32)),
            requestedAccountIds = value.accounts(1),
            canonicalCommand = value.optionalString("command", limits.maxCommandBytes),
            commandHash = value.secret("commandHash"), fingerprint = value.secret("fingerprint"),
            summary = value.string("summary", 512), createdAt = value.long("created"), expiresAt = value.long("expires"),
            state = OperationState.valueOf(value.string("state", 32)),
            dispatchNonce = value.optionalSecret("dispatchNonce"), commitAttempted = value.bool("commitAttempted"),
            resultJson = value.optionalString("result", limits.maxResultBytes),
            errorCode = value.optionalString("error", 64), retryAllowedByUser = value.bool("retryAllowed"),
        )
        require(result.connectionRevision >= 0 && result.globalRevision >= 0)
        require(result.createdAt >= 0 && result.expiresAt >= result.createdAt)
        require(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}").matches(result.clientOperationId))
        require(result.capability in setOf(Capability.READ, Capability.APPLICATION) || result.requestedAccountIds.size == 1)
        result.canonicalCommand?.let {
            require(it.toByteArray(Charsets.UTF_8).size <= limits.maxCommandBytes)
            require(hash(it) == result.commandHash)
        }
        require(result.summary.toByteArray(Charsets.UTF_8).size <= 2_048)
        result.resultJson?.let { require(it.toByteArray(Charsets.UTF_8).size <= limits.maxResultBytes) }
        result.errorCode?.let { require(Regex("[a-z][a-z0-9_]{0,63}").matches(it)) }
        require((result.state == OperationState.STARTED) == (result.dispatchNonce != null))
        if (result.state in setOf(OperationState.PENDING, OperationState.READY, OperationState.STARTED)) {
            require(result.canonicalCommand != null)
        }
        if (result.state == OperationState.SUCCEEDED) require(result.commitAttempted)
        if (result.resultJson != null) require(result.state == OperationState.SUCCEEDED)
        if (result.retryAllowedByUser) require(result.state == OperationState.UNKNOWN)
        return result
    }

    private fun Map<String, Any?>.accounts(max: Int): Set<String> {
        val entries = list("accounts", max).map {
            val id = it as? String ?: invalid()
            require(id.isNotBlank() && id.length <= 128 && id.trim() == id && id.none(Char::isISOControl))
            id
        }
        require(entries.distinct().size == entries.size)
        return frozenSet(entries)
    }

    private fun Map<String, Any?>.label(): String = string("label", 80).also {
        require(it.isNotBlank() && it.trim() == it && it.none(Char::isISOControl))
    }

    private fun Map<String, Any?>.secret(key: String): String = string(key, 64).also {
        require(CallerIdentity.SECRET.matches(it))
    }

    private fun Map<String, Any?>.optionalSecret(key: String): String? =
        optionalString(key, 64)?.also { require(CallerIdentity.SECRET.matches(it)) }

    private fun Map<String, Any?>.string(key: String, maxChars: Int): String =
        (getValue(key) as? String ?: invalid()).also { require(it.length <= maxChars) }

    private fun Map<String, Any?>.optionalString(key: String, maxChars: Int): String? =
        getValue(key)?.let { (it as? String ?: invalid()).also { value -> require(value.length <= maxChars) } }

    private fun Map<String, Any?>.bool(key: String): Boolean = getValue(key) as? Boolean ?: invalid()

    private fun Map<String, Any?>.long(key: String): Long {
        val number = getValue(key) as? Number ?: invalid()
        return BigDecimal(number.toString()).longValueExact()
    }

    private fun Map<String, Any?>.list(key: String, max: Int): List<*> =
        (getValue(key) as? List<*> ?: invalid()).also { require(it.size <= max) }

    private fun Map<String, Any?>.keysExactly(vararg keys: String) {
        require(this.keys == keys.toSet())
    }

    private fun Any?.obj(): Map<String, Any?> {
        val map = this as? Map<*, *> ?: invalid()
        require(map.keys.all { it is String })
        @Suppress("UNCHECKED_CAST")
        return map as Map<String, Any?>
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun invalid(): Nothing = throw IllegalArgumentException("Invalid policy field")
}
