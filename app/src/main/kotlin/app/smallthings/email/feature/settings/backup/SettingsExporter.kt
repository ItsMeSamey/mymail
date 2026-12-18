package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.FixedSettingsPolicy
import android.content.ContentResolver
import android.net.Uri
import android.util.Xml
import app.smallthings.email.legacy.notification.NotificationSettingsUpdater
import app.smallthings.email.legacy.preferences.ServerTypeConverter.fromServerSettingsType
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.Settings.SettingsDescription
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler.Companion.ACCOUNT_DESCRIPTION_KEY
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler.Companion.IDENTITY_DESCRIPTION_KEY
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler.Companion.IDENTITY_EMAIL_KEY
import app.smallthings.email.feature.account.storage.LegacyAccountStorageHandler.Companion.IDENTITY_NAME_KEY
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.logging.Log
import org.xmlpull.v1.XmlSerializer
import androidx.core.net.toUri
import android.util.Base64
import java.io.IOException
import app.smallthings.email.feature.account.storage.profile.AvatarDto

private const val TAG = "SettingsExporter"

class SettingsExporter(
    private val contentResolver: ContentResolver,
    private val accountManager: LegacyAccountManager,
    private val storageProvider: StorageProvider,
    private val folderSettingsProvider: FolderSettingsProvider,
    private val folderQueryRepository: FolderQueryRepository,
    private val notificationSettingsUpdater: NotificationSettingsUpdater,
    private val filePrefixProvider: FilePrefixProvider,
    private val isDebugBuild: Boolean = false,
) {
    @Throws(SettingsImportExportException::class)
    suspend fun exportToUri(includeGlobals: Boolean, accountUuids: Set<String>, uri: Uri) {
        try {
            contentResolver.openOutputStream(uri, "wt")!!.use { outputStream ->
                exportPreferences(outputStream, includeGlobals, accountUuids, includePasswords = false)
            }
        } catch (e: Exception) {
            throw SettingsImportExportException(e)
        }
    }

    @Throws(SettingsImportExportException::class)
    suspend fun exportPreferences(
        outputStream: OutputStream,
        includeGlobals: Boolean,
        accountUuids: Set<String>,
        includePasswords: Boolean,
    ) {
        updateNotificationSettings(accountUuids)

        try {
            val serializer = Xml.newSerializer()
            serializer.setOutput(outputStream, "UTF-8")

            serializer.startDocument(null, true)

            // Output with indentation
            serializer.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output", true)

            serializer.startTag(null, XmlTag.ROOT.wire)
            serializer.attribute(null, XmlTag.VERSION.wire, Settings.VERSION.toString())
            serializer.attribute(null, XmlTag.FORMAT.wire, BackupWire.file.getValue("format"))

            Log.i(TAG, "Exporting preferences")

            val storage = storageProvider.storage

            val prefs: Map<String, Any> = (storage.getAll() + FixedSettingsPolicy.storageValues(isDebugBuild)).toSortedMap()
            if (includeGlobals) {
                serializer.startTag(null, XmlTag.GLOBAL.wire)
                writeSettings(serializer, prefs)
                serializer.endTag(null, XmlTag.GLOBAL.wire)
            }

            serializer.startTag(null, XmlTag.ACCOUNTS.wire)
            for (accountUuid in accountUuids) {
                val accountId = AccountIdFactory.of(accountUuid)
                accountManager.findById(accountId)?.let { account ->
                    writeAccount(serializer, account, prefs, includePasswords)
                }
            }
            serializer.endTag(null, XmlTag.ACCOUNTS.wire)

            serializer.endTag(null, XmlTag.ROOT.wire)
            serializer.endDocument()
            serializer.flush()
        } catch (e: Exception) {
            throw SettingsImportExportException(e.localizedMessage, e)
        }
    }

    private fun updateNotificationSettings(accountUuids: Set<String>) {
        try {
            notificationSettingsUpdater.updateNotificationSettings(accountUuids)
        } catch (e: Exception) {
            // An error here could mean we export notification settings that don't reflect the current configuration
            // of the notification channels. But we prefer stale data over failing the export.
            Log.w(TAG, e, "Error while updating accounts with notification configuration from system")
        }
    }

    private fun writeSettings(serializer: XmlSerializer, prefs: Map<String, Any>) {
        val fields = GeneralSettingsDescriptions.SETTINGS
        for ((key, action) in BackupPolicy.globals) {
            // Even a retired key historically performed the typed storage read.
            val value = prefs[globalSettingStorageKey(key)] as String?
            if (action == "retired") continue
            val setting = fields.getValue(key).lastEntry()?.value ?: continue
            if (value == null && action == "default") {
                Log.d(TAG, "Couldn't find key \"%s\" in preference storage. Using default value.", key)
                writeKeyAndDefaultValueFromSetting(serializer, key, setting)
            } else if (value != null) {
                writeStored(serializer, key, setting, value, "Global")
            }
        }
    }

    private fun writeServer(
        serializer: XmlSerializer,
        container: XmlTag,
        server: ServerSettings,
        includePasswords: Boolean,
    ) {
        serializer.startTag(null, container.wire)
        serializer.attribute(null, XmlTag.TYPE.wire, fromServerSettingsType(server.type))
        for (slot in BackupWire.children(container).values) {
            val tag = slot.tag.wire
            when (slot.tag) {
                XmlTag.HOST -> writeElement(serializer, tag, server.host)
                XmlTag.PORT -> if (server.port != -1) writeElement(serializer, tag, server.port.toString())
                XmlTag.SECURITY -> writeElement(serializer, tag, server.connectionSecurity.name)
                XmlTag.AUTH -> writeElement(serializer, tag, server.authenticationType.name)
                XmlTag.USERNAME -> writeElement(serializer, tag, server.username)
                XmlTag.ALIAS -> writeElement(serializer, tag, server.clientCertificateAlias)
                XmlTag.PASSWORD -> if (includePasswords && !server.password.isNullOrEmpty()) {
                    writeElement(serializer, tag, server.password)
                }
                XmlTag.EXTRA -> {
                    val extras = server.extra
                    if (!extras.isNullOrEmpty()) {
                        serializer.startTag(null, tag)
                        for ((key, value) in extras) writeKeyAndPrettyValueFromSetting(serializer, key, value)
                        serializer.endTag(null, tag)
                    }
                }
                else -> error("Unexpected server field")
            }
        }
        serializer.endTag(null, container.wire)
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    private suspend fun writeAccount(
        serializer: XmlSerializer,
        account: LegacyAccount,
        prefs: Map<String, Any>,
        includePasswords: Boolean,
    ) {
        val accountUuid = account.id.toString()

        serializer.startTag(null, XmlTag.ACCOUNT.wire)
        serializer.attribute(null, XmlTag.UUID.wire, accountUuid)

        val name = prefs["$accountUuid.$ACCOUNT_DESCRIPTION_KEY"] as String?
        if (name != null) {
            serializer.startTag(null, XmlTag.NAME.wire)
            serializer.text(name)
            serializer.endTag(null, XmlTag.NAME.wire)
        }

        writeServer(serializer, XmlTag.INCOMING, account.incomingServerSettings, includePasswords)
        writeServer(serializer, XmlTag.OUTGOING, account.outgoingServerSettings, includePasswords)

        // Write account settings
        serializer.startTag(null, XmlTag.SETTINGS.wire)
        val prefix = "$accountUuid."
        val accountPreferences = prefs.filterKeys { it.startsWith(prefix) }.mapKeys { (key) ->
            key.substring(prefix.length)
        }
        for ((keyPart, value) in (accountPreferences + FixedAccountSettings.storageValues).toSortedMap()) {
            val indexOfLastDot = keyPart.lastIndexOf(".")
            val hasThirdPart = indexOfLastDot != -1 && indexOfLastDot < keyPart.length - 1
            if (hasThirdPart) {
                val secondPart = keyPart.substring(0, indexOfLastDot)
                val thirdPart = keyPart.substring(indexOfLastDot + 1)
                if (secondPart == IDENTITY_EMAIL_KEY || thirdPart in BackupPolicy.folders) {
                    continue
                }
            }

            if (keyPart !in BackupPolicy.roles) {
                writeAccountSettingIfValid(serializer, keyPart, value.toString(), account)
            }
        }

        writeFolderNameSettings(account, folderQueryRepository, serializer)

        serializer.endTag(null, XmlTag.SETTINGS.wire)
        writeAvatarImage(account,serializer)

        val identities = BackupIdentityField.group(accountPreferences)
        if (identities.isNotEmpty()) {
            serializer.startTag(null, XmlTag.IDENTITIES.wire)
            for ((index, fields) in identities) {
                writeIdentity(serializer, accountUuid, index, prefs, fields)
            }
            serializer.endTag(null, XmlTag.IDENTITIES.wire)
        }

        val folders = folderSettingsProvider.getFolderSettings(account)
        if (folders.isNotEmpty()) {
            serializer.startTag(null, XmlTag.FOLDERS.wire)
            for (folder in folders) {
                writeFolder(serializer, folder)
            }
            serializer.endTag(null, XmlTag.FOLDERS.wire)
        }

        serializer.endTag(null, XmlTag.ACCOUNT.wire)
    }

    private fun writeAccountSettingIfValid(
        serializer: XmlSerializer,
        keyPart: String,
        valueString: String,
        account: LegacyAccount,
    ) {
        val fields = AccountSettingsDescriptions.SETTINGS
        when (BackupPolicy.accounts[keyPart]) {
            "stored", "role" -> writeStored(
                serializer, keyPart, fields.getValue(keyPart).lastEntry()?.value ?: return,
                valueString, "Account", account,
            )
        }
    }

    private fun writeStored(
        serializer: XmlSerializer,
        key: String,
        setting: SettingsDescription<*>,
        value: String,
        scope: String,
        account: LegacyAccount? = null,
    ) {
        try {
            writeKeyAndPrettyValueFromSetting(serializer, key, setting, value)
        } catch (_: InvalidSettingValueException) {
            val warning = "has invalid value \"%s\" in preference storage. This shouldn't happen!"
            if (account == null) Log.w(TAG, "$scope setting \"%s\" $warning", key, value)
            else Log.w(TAG, "Account setting \"%s\" (%s) $warning", key, account, value)
        }
    }

    private fun writeAvatarImage(
        account: LegacyAccount,
        serializer: XmlSerializer
    ){
        val avatar = account.profile.avatar
        val uriString = avatar.avatarImageUri

        if (avatar.avatarType != AvatarTypeDto.IMAGE ||
            uriString == null ||
            uriString == AvatarDto.PLACEHOLDER_IMAGE_URI
            ){
            return
        }
        val uri = uriString.toUri()

        val bytes = try {
            contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes()
            }
        } catch (e: IOException) {
            Log.w(TAG, e, "Avatar image could not be exported")
            null
        }?: return

        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        serializer.startTag(null, XmlTag.AVATAR.wire)
        serializer.text(encoded)
        serializer.endTag(null, XmlTag.AVATAR.wire)
    }
    private suspend fun writeFolderNameSettings(
        account: LegacyAccount,
        folderQueryRepository: FolderQueryRepository,
        serializer: XmlSerializer,
    ) {
        suspend fun writeFolderNameSetting(
            key: String,
            folderId: Long?,
            importedFolderServerId: String?,
        ) {
            val folderServerId = folderId?.let {
                folderQueryRepository.findFolderServerIdById(account.id, folderId)
                    .fold(
                        onSuccess = { it },
                        onFailure = { error ->
                            when (val throwable = error.throwable) {
                                null -> null
                                else -> throw throwable
                            }
                        },
                    )
                    ?.serverId
            } ?: importedFolderServerId

            if (folderServerId != null) {
                writeAccountSettingIfValid(serializer, key, folderServerId, account)
            } else if (BackupPolicy.roles.getValue(key) == "empty") {
                writeAccountSettingIfValid(serializer, key, valueString = "", account)
            }
        }

        for (key in BackupPolicy.roles.keys) {
            when (key) {
                "autoExpandFolderName" -> writeFolderNameSetting(key, account.autoExpandFolderId, account.importedAutoExpandFolder)
                "archiveFolderName" -> writeFolderNameSetting(key, account.archiveFolderId, account.importedArchiveFolder)
                "draftsFolderName" -> writeFolderNameSetting(key, account.draftsFolderId, account.importedDraftsFolder)
                "sentFolderName" -> writeFolderNameSetting(key, account.sentFolderId, account.importedSentFolder)
                "spamFolderName" -> writeFolderNameSetting(key, account.spamFolderId, account.importedSpamFolder)
                "trashFolderName" -> writeFolderNameSetting(key, account.trashFolderId, account.importedTrashFolder)
                else -> error("Unknown folder role")
            }
        }
    }

    private fun writeIdentity(
        serializer: XmlSerializer,
        accountUuid: String,
        identity: String,
        prefs: Map<String, Any>,
        rows: List<BackupIdentityField>,
    ) {
        serializer.startTag(null, XmlTag.IDENTITY.wire)

        val prefix = "$accountUuid."
        val suffix = ".$identity"

        // Write name belonging to the identity
        val name = prefs[prefix + IDENTITY_NAME_KEY + suffix] as String?
        if (name != null) {
            serializer.startTag(null, XmlTag.NAME.wire)
            serializer.text(name)
            serializer.endTag(null, XmlTag.NAME.wire)
        }

        // Write email address belonging to the identity
        val email = prefs[prefix + IDENTITY_EMAIL_KEY + suffix] as String?
        serializer.startTag(null, XmlTag.EMAIL.wire)
        serializer.text(email)
        serializer.endTag(null, XmlTag.EMAIL.wire)

        // Write identity description
        val description = prefs[prefix + IDENTITY_DESCRIPTION_KEY + suffix] as String?
        if (description != null) {
            serializer.startTag(null, XmlTag.DESCRIPTION.wire)
            serializer.text(description)
            serializer.endTag(null, XmlTag.DESCRIPTION.wire)
        }

        // Write identity settings
        serializer.startTag(null, XmlTag.SETTINGS.wire)
        for (row in rows) {
            val description = IdentitySettingsDescriptions.SETTINGS.getValue(row.key).lastEntry()?.value ?: continue
            writeStored(serializer, row.key, description, row.value.toString(), "Identity")
        }
        serializer.endTag(null, XmlTag.SETTINGS.wire)

        serializer.endTag(null, XmlTag.IDENTITY.wire)
    }

    private fun writeFolder(serializer: XmlSerializer, folder: FolderSettings) {
        serializer.startTag(null, XmlTag.FOLDER.wire)
        serializer.attribute(null, XmlTag.NAME.wire, folder.serverId)

        // Write folder settings
        writeFolderSetting(serializer, "inTopGroup", folder.isInTopGroup.toString())
        writeFolderSetting(serializer, "syncEnabled", folder.isSyncEnabled.toString())
        writeFolderSetting(serializer, "visible", folder.isVisible.toString())
        writeFolderSetting(serializer, "notificationsEnabled", folder.isNotificationsEnabled.toString())
        writeFolderSetting(serializer, "pushEnabled", folder.isPushEnabled.toString())

        serializer.endTag(null, XmlTag.FOLDER.wire)
    }

    private fun writeFolderSetting(serializer: XmlSerializer, key: String, value: String) {
        val fields = FolderSettingsDescriptions.SETTINGS
        if (BackupPolicy.folders[key] == "stored") {
            val setting = fields.getValue(key).lastEntry()?.value ?: return
            writeStored(serializer, key, setting, value, "Folder")
        }
    }

    private fun writeElement(serializer: XmlSerializer, elementName: String, value: String?) {
        if (value != null) {
            serializer.startTag(null, elementName)
            serializer.text(value)
            serializer.endTag(null, elementName)
        }
    }

    private fun <T> writeKeyAndPrettyValueFromSetting(
        serializer: XmlSerializer,
        key: String,
        setting: SettingsDescription<T>,
        valueString: String,
    ) {
        val value = setting.fromString(valueString)
        val outputValue = setting.toPrettyString(value)
        writeKeyAndPrettyValueFromSetting(serializer, key, outputValue)
    }

    private fun <T> writeKeyAndDefaultValueFromSetting(
        serializer: XmlSerializer,
        key: String,
        setting: SettingsDescription<T>,
    ) {
        val value = setting.getDefaultValue()
        val outputValue = setting.toPrettyString(value)
        writeKeyAndPrettyValueFromSetting(serializer, key, outputValue)
    }

    private fun writeKeyAndPrettyValueFromSetting(serializer: XmlSerializer, key: String, literalValue: String?) {
        serializer.startTag(null, XmlTag.VALUE.wire)
        serializer.attribute(null, XmlTag.KEY.wire, key)
        if (literalValue != null) {
            serializer.text(literalValue)
        }
        serializer.endTag(null, XmlTag.VALUE.wire)
    }

    fun generateDatedExportFileName(): String {
        val now = Calendar.getInstance()
        val dateFormat = SimpleDateFormat(BackupWire.file.getValue("date"), Locale.US)
        return String.format(
            Locale.US,
            "%s_%s_%s.%s",
            filePrefixProvider.filePrefix,
            BackupWire.file.getValue("middle"),
            dateFormat.format(now.time),
            BackupWire.file.getValue("extension"),
        )
    }
}
