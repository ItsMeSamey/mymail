package app.smallthings.email.legacy.preferences

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.preference.AnimationPreference
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.SubTheme
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.notification.NotificationLightDecoder
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CLIENT_CERTIFICATE_ALIAS
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.CONNECTION_SECURITY
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.HOST
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PORT
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import java.util.Collections

internal fun ValidatedSettings.Server.toServerSettings(): ServerSettings {
    val host = settings[HOST] as String
    val port = settings[PORT] as Int
    val connectionSecurity = ConnectionSecurity.valueOf(settings[CONNECTION_SECURITY] as String)
    val authenticationType = AuthType.valueOf(settings[AUTHENTICATION_TYPE] as String)
    val username = (settings[USERNAME] as? String) ?: ""
    val rawPassword = settings[PASSWORD] as? String
    val password = if (authenticationType == AuthType.XOAUTH2) "" else rawPassword
    val clientCertificateAlias = settings[CLIENT_CERTIFICATE_ALIAS] as? String

    return ServerSettings(
        type,
        host,
        port,
        connectionSecurity,
        authenticationType,
        username,
        password,
        clientCertificateAlias,
        extras,
    )
}

internal class AccountSettingsUpgrader(
    private val identitySettingsUpgrader: IdentitySettingsUpgrader,
    private val folderSettingsUpgrader: FolderSettingsUpgrader,
    private val serverSettingsUpgrader: ServerSettingsUpgrader,
    private val latestVersion: Int = Settings.VERSION,
    private val settingsDescriptions: SettingsDescriptions = AccountSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = AccountSettingsDescriptions.UPGRADERS,
    private val combinedUpgraders: Map<Int, CombinedSettingsUpgraderFactory> = CombinedSettingsUpgraders.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {

    fun upgrade(contentVersion: Int, account: ValidatedSettings.Account): ValidatedSettings.Account {
        if (contentVersion == latestVersion) return account
        val versions = IntArray(Math.addExact(1, combinedUpgraders.size))
        versions[0] = contentVersion
        combinedUpgraders.keys.forEachIndexed { index, version -> versions[index + 1] = version }
        val stages = BackupPolicy.project(1001, latestVersion, versions)
        check(stages.size % 3 == 0)
        val last = Settings.Replay()
        var current = account
        for (offset in stages.indices step 3) {
            val from = stages[offset]
            val target = stages[offset + 1]
            if (stages[offset + 2] == 1) {
                current = combinedUpgraders[target]!!.invoke().upgrade(current)
            }
            current = current.copy(
                settings = SettingsUpgradeHelper.upgradeToVersion(
                    target, from, upgraders, settingsDescriptions, current.settings, generalSettingsManager, last,
                ),
                incoming = serverSettingsUpgrader.upgrade(target, from, current.incoming, last),
                outgoing = serverSettingsUpgrader.upgrade(target, from, current.outgoing, last),
                identities = current.identities.map { identitySettingsUpgrader.upgrade(target, from, it, last) },
                folders = current.folders.map { folderSettingsUpgrader.upgrade(target, from, it, last) },
            )
        }
        return current
    }
}

internal class AccountSettingsValidator {
    private val identitySettingsValidator = IdentitySettingsValidator()
    private val folderSettingsValidator = FolderSettingsValidator()
    private val serverSettingsValidator = ServerSettingsValidator()

    fun validate(contentVersion: Int, account: SettingsFile.Account): ValidatedSettings.Account {
        val validatedSettings = AccountSettingsDescriptions.validate(contentVersion, account.settings.orEmpty(), true)

        val last = Settings.Replay()
        fun server(value: SettingsFile.Server?, role: String) = serverSettingsValidator.validate(
            contentVersion, value ?: throw InvalidSettingValueException("Missing $role server settings"), last,
        )
        val incoming = server(account.incoming, "incoming")
        val outgoing = server(account.outgoing, "outgoing")
        val identities = account.identities
        if (identities.isNullOrEmpty()) {
            throw InvalidSettingValueException("Missing identities, there should be at least one.")
        }
        return ValidatedSettings.Account(
            uuid = account.uuid,
            name = account.name,
            incoming = incoming,
            outgoing = outgoing,
            settings = validatedSettings,
            identities = identities.map { identitySettingsValidator.validate(contentVersion, it, last) },
            folders = account.folders.orEmpty().map { folderSettingsValidator.validate(contentVersion, it, last) },
            avatarImage = account.avatarImage,
        )
    }
}

/** Type boundary for a single synchronous historical migration. Never shared between imports. */
internal class BackupEdits private constructor(
    private val settings: MutableMap<String, Any?>,
    private val lights: NotificationLightDecoder?,
    private val serializer: ServerSettingsDtoSerializer?,
) {
    private var path: String? = null
    private var auth: String? = null
    private var lightFlag: Boolean? = null
    private var lightColor: Int? = null

    // JNI Access tags. Only scalars leave this method; in particular no server
    // DTO, path, username, address, password or other arbitrary text is returned.
    @Suppress("MagicNumber", "CyclomaticComplexMethod")
    fun visit(kind: Int, key: String, token: String, value: Int): Long {
        when (kind) {
            1 -> return (settings[key] as AppTheme?)?.ordinal?.toLong() ?: ABSENT
            2 -> return (settings[key] as Int?)?.toLong() ?: ABSENT
            3 -> return (settings[key] as Int?)!!.toLong()
            4 -> return bit(settings[key] as Boolean?)
            5 -> return bit(settings[key] as? Boolean)
            6 -> return (settings[key] as? Int)?.toLong() ?: ABSENT
            7 -> return bit((settings[key] as String?) == token)
            8 -> return when (settings[key] as? String) {
                "NONE" -> 1
                "STARTTLS_OPTIONAL" -> 2
                "STARTTLS_REQUIRED" -> 3
                "SSL_TLS_REQUIRED" -> 4
                else -> 0
            }
            9 -> {
                auth = settings[key] as? String
                return when (auth) { "AUTOMATIC" -> 1; "LOGIN" -> 2; else -> 0 }
            }
            10 -> return bit((settings[key] as? String).isNullOrEmpty())
            11 -> {
                path = (settings[key] as? String)?.let { serializer!!.deserialize(it).extra[token] }
                return bit(path.isNullOrBlank())
            }
            12 -> return bit(settings.remove(key) as? Boolean)
            13 -> {
                lightFlag = settings[key] as Boolean?
                return bit(lightFlag)
            }
            14 -> {
                lightColor = settings[key] as Int?
                return lightColor?.toLong() ?: ABSENT
            }
            20 -> settings[key] = null
            21 -> settings[key] = value
            22 -> settings[key] = value != 0
            23 -> settings[key] = token
            24 -> settings[key] = AppTheme.valueOf(token)
            25 -> settings[key] = SubTheme.valueOf(token)
            26 -> settings[key] = AnimationPreference.valueOf(token)
            27 -> settings[key] = settings[token]
            28 -> settings[key] = auth
            29 -> settings[key] = lights!!.decode(lightFlag!!, lightColor!!, value).name
            30 -> settings[key] = checkNotNull(path)
            else -> error("Unsupported backup edit")
        }
        return 0
    }

    private fun bit(value: Boolean?) = when (value) { true -> 1L; false -> 0L; null -> ABSENT }

    companion object {
        private const val ABSENT = Long.MIN_VALUE

        @JvmStatic
        fun bind(
            version: Int,
            lights: NotificationLightDecoder? = null,
            serializer: ServerSettingsDtoSerializer? = null,
        ): SettingsUpgrader = SettingsUpgrader { values ->
            MailNativeLibrary.load()
            check(Settings.editV1(version, BackupEdits(values, lights, serializer)))
        }
    }
}

/** Materialize trusted tables separately so opening preferences need not
 * resolve account dependencies or touch file and server storage. */
internal object BackupPolicy {
    fun table(id: Int): Map<String, String> {
        MailNativeLibrary.load()
        val data = checkNotNull(Settings.policyV1(id))
        return buildMap {
            for (line in data.lineSequence()) {
                if (line.isEmpty()) continue
                val tab = line.indexOf('\t')
                check(tab > 0 && put(line.substring(0, tab), line.substring(tab + 1)) == null)
            }
        }
    }

    fun project(op: Int, flags: Int, rows: IntArray): IntArray {
        MailNativeLibrary.load()
        return checkNotNull(Settings.projectV1(op, flags, rows))
    }

    val release by lazy { table(0) }
    val debug by lazy { table(1) }
    val account by lazy { table(2) }
    val shortcuts by lazy { table(3).mapValues { it.value.toBooleanStrict() } }
    val aliases by lazy { table(4) }
    val roles by lazy { table(5) }
    private val withFont by lazy { table(6) }
    private val optional by lazy { table(7) }
    val globals by lazy { table(10) }
    val accounts by lazy { table(11) }
    val folders by lazy { table(12) }
    private val combined by lazy { table(20) }
    private val ignored by lazy { table(21) }

    fun preserve(version: Int, source: InternalSettingsMap, output: MutableMap<String, Any?>) {
        for ((key, target) in if (version < 31) withFont else optional) {
            if (key !in source) output.remove(target)
        }
    }

    @JvmStatic
    fun hooks(scope: Int): Map<Int, SettingsUpgrader> =
        Collections.unmodifiableMap(table(30 + scope).entries.associate { (version, service) ->
            version.toInt() to BackupEdits.bind(
                version.toInt(),
                if (service == "light") DI.get(NotificationLightDecoder::class.java) else null,
                if (service == "server") ServerSettingsDtoSerializer() else null,
            )
        })

    fun combinedHooks(): Map<Int, CombinedSettingsUpgraderFactory> =
        combined.keys.associate { key -> key.toInt() to { combinedHook(key.toInt()) } }

    fun combinedHook(version: Int): CombinedSettingsUpgrader {
        val spec = combined.getValue(version.toString())
        return CombinedSettingsUpgrader { account ->
            if (version == 104) avatar(account, spec)
            else folderSettings(account, version, spec.substringBefore(':'), spec.substringAfter(':'))
        }
    }

    private fun avatar(account: ValidatedSettings.Account, key: String): ValidatedSettings.Account {
        val current = account.settings[key] as? String
        val name = account.name
        val email = account.identities.firstOrNull()?.email
        val flags = flag(current != null && current != "XX", 1) or
            flag(!name.isNullOrEmpty(), 2) or flag(!email.isNullOrEmpty(), 4)
        val source = when (project(104, flags, intArrayOf()).single()) {
            0 -> return account
            1 -> name!!
            2 -> email!!
            3 -> "XX"
            else -> error("Unknown monogram source")
        }
        // Kotlin takes UTF-16 code units before invariant uppercase.
        val monogram = source.replace(" ", "").take(2).uppercase()
        if (monogram == current) return account
        return account.copy(settings = account.settings.toMutableMap().apply { this[key] = monogram })
    }

    private fun folderSettings(
        account: ValidatedSettings.Account,
        version: Int,
        source: String,
        target: String,
    ): ValidatedSettings.Account {
        val mode = account.settings[source] as? FolderMode ?: FolderMode.NONE
        val excluded: Set<String> = if (version == 96) buildSet {
            for ((key, inbox) in ignored) {
                val name = account.settings[key] as? String ?: continue
                if (!name.equals(inbox, ignoreCase = true)) add(name)
            }
        } else emptySet()
        val rows = IntArray(account.folders.size) { index ->
            val folder = account.folders[index]
            fun code(key: String) = (folder.settings[key] as? FolderClass ?: FolderClass.NO_CLASS).ordinal
            code("notifyMode") or (code("pushMode") shl 2) or (code("syncMode") shl 4) or
                (code("displayMode") shl 6) or flag(folder.name in excluded, 256)
        }
        val enabled = project(version, mode.ordinal, rows)
        check(enabled.size == rows.size)
        return account.copy(folders = account.folders.mapIndexed { index, folder ->
            folder.copy(settings = folder.settings.toMutableMap().apply { this[target] = enabled[index] != 0 })
        })
    }

    fun flag(on: Boolean, bit: Int) = if (on) bit else 0
}

fun interface CombinedSettingsUpgrader {
    fun upgrade(account: ValidatedSettings.Account): ValidatedSettings.Account
}

internal typealias CombinedSettingsUpgraderFactory = () -> CombinedSettingsUpgrader

internal object CombinedSettingsUpgraders {
    val UPGRADERS = BackupPolicy.combinedHooks()
}

interface FilePrefixProvider {
    val filePrefix: String
}

internal class FolderSettingsUpgrader(
    private val settingsDescriptions: SettingsDescriptions = FolderSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = FolderSettingsDescriptions.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun upgrade(
        targetVersion: Int,
        contentVersion: Int,
        folder: ValidatedSettings.Folder,
        last: Settings.Replay? = null,
    ): ValidatedSettings.Folder = if (contentVersion == targetVersion) folder else folder.copy(
        settings = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion, contentVersion, upgraders, settingsDescriptions, folder.settings, generalSettingsManager, last,
        ),
    )
}

internal class FolderSettingsValidator {
    fun validate(contentVersion: Int, folder: SettingsFile.Folder, last: Settings.Replay? = null): ValidatedSettings.Folder {
        val settings = folder.settings!!
        val folderName = folder.name!!

        val validatedSettings = Settings.validate(contentVersion, FolderSettingsDescriptions.SETTINGS, settings, true, last)

        return ValidatedSettings.Folder(
            name = folderName,
            settings = validatedSettings,
        )
    }
}

internal object FolderSettingsWriter {
    fun pendingSettings(accountId: AccountId, folders: List<ValidatedSettings.Folder>): Map<String, String?> =
        buildMap {
            for (folder in folders) {
                val prefix = "$accountId.${folder.name}."
                for ((key, value) in FolderSettingsDescriptions.convert(folder.settings)) {
                    put(prefix + key, value)
                }
            }
        }
}

internal class GeneralSettingsUpgrader {
    fun upgrade(contentVersion: Int, internalSettings: InternalSettingsMap): InternalSettingsMap {
        if (contentVersion == Settings.VERSION) {
            return internalSettings
        }

        val upgradedSettings = GeneralSettingsDescriptions.upgrade(contentVersion, internalSettings).toMutableMap()
        BackupPolicy.preserve(contentVersion, internalSettings, upgradedSettings)
        return upgradedSettings
    }
}

internal class GeneralSettingsValidator {
    fun validate(contentVersion: Int, settings: SettingsMap): InternalSettingsMap {
        return GeneralSettingsDescriptions.validate(contentVersion, settings)
    }
}

internal class IdentitySettingsUpgrader(
    private val settingsDescriptions: SettingsDescriptions = IdentitySettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = IdentitySettingsDescriptions.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun upgrade(
        targetVersion: Int,
        contentVersion: Int,
        identity: ValidatedSettings.Identity,
        last: Settings.Replay? = null,
    ): ValidatedSettings.Identity = if (contentVersion == targetVersion) identity else identity.copy(
        settings = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion, contentVersion, upgraders, settingsDescriptions, identity.settings, generalSettingsManager, last,
        ),
    )
}

internal class IdentitySettingsValidator {
    fun validate(contentVersion: Int, identity: SettingsFile.Identity, last: Settings.Replay? = null): ValidatedSettings.Identity {
        val email = identity.email
        if (email == null || !MailboxNative.isValidAddressOnly(email)) {
            throw InvalidSettingValueException("Invalid email address: " + email)
        }

        val settings = identity.settings.orEmpty()
        val validatedSettings = Settings.validate(
            contentVersion, IdentitySettingsDescriptions.SETTINGS, settings, true, last,
        )

        return ValidatedSettings.Identity(
            name = identity.name.orEmpty(),
            email = email,
            description = identity.description,
            settings = validatedSettings,
        )
    }
}

/**
 * Class to list the contents of an import file/stream.
 *
 * @see SettingsImporter.getImportStreamContents
 */
data class ImportContents(
    /**
     * True, if the import file contains global settings.
     */
    val globalSettings: Boolean,

    /**
     * The list of accounts found in the import file.
     */
    val accounts: List<AccountDescription>,
)

data class ImportResults(
    val globalSettings: Boolean,
    val importedAccounts: List<AccountDescriptionPair>,
    val erroneousAccounts: List<AccountDescription>,
)

data class AccountDescriptionPair(
    val original: AccountDescription,
    val imported: AccountDescription,
    val authorizationNeeded: Boolean,
    val incomingPasswordNeeded: Boolean,
    val outgoingPasswordNeeded: Boolean,
    val incomingServerName: String,
    val outgoingServerName: String,
)

data class AccountDescription(
    val name: String,
    val uuid: String,
)

/** Publishes a provisioned account and its deferred folder preferences in one storage commit. */
fun interface ImportedAccountPublisher {
    suspend fun publishImportedAccount(account: LegacyAccount, pendingFolderSettings: Map<String, String?>)
}

internal class ServerSettingsUpgrader(
    private val settingsDescriptions: SettingsDescriptions = ServerSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = ServerSettingsDescriptions.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun upgrade(
        targetVersion: Int,
        contentVersion: Int,
        server: ValidatedSettings.Server,
        last: Settings.Replay? = null,
    ): ValidatedSettings.Server = if (contentVersion == targetVersion) server else server.copy(
        settings = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion, contentVersion, upgraders, settingsDescriptions, server.settings, generalSettingsManager, last,
        ),
    )
}

internal object ServerTypeConverter {
    @JvmStatic
    fun toServerSettingsType(exportType: String): String = exportType.lowercase()

    @JvmStatic
    fun fromServerSettingsType(serverSettingsType: String): String = when (serverSettingsType) {
        Protocols.IMAP -> "IMAP"
        Protocols.POP3 -> "POP3"
        Protocols.SMTP -> "SMTP"
        else -> throw AssertionError("Unsupported type: $serverSettingsType")
    }
}

internal class SettingsParserException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
