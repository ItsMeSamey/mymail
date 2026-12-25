package app.smallthings.email.feature.account.storage

import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountPreferences as Defaults
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.withConcreteClientIdentity
import app.smallthings.email.core.preference.clientid.ClientIdPreference
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern

private const val TAG = "LegacyAccountStorageHandler"

class LegacyAccountStorageHandler(
    private val serverSettingsDtoSerializer: ServerSettingsDtoSerializer,
    private val profileDtoStorageHandler: ProfileDtoStorageHandler,
    private val logger: Logger,
) : AccountStorageHandler {

    override fun needsPrivacyInitialization(accountId: AccountId, storage: Storage): Boolean {
        val keys = AccountKeyGenerator(accountId)
        return !storage.contains(keys.create("hideUserAgent")) || !storage.contains(keys.create("hideTimeZone"))
    }

    @Synchronized
    override fun initializePrivacySettings(accountId: AccountId, storage: Storage, editor: StorageEditor): Boolean {
        val keyGen = AccountKeyGenerator(accountId)
        var changed = false
        for (name in listOf("hideUserAgent", "hideTimeZone")) {
            val key = keyGen.create(name)
            if (!storage.contains(key)) {
                editor.putBoolean(key, storage.getBoolean(name, Defaults.flag(name)))
                changed = true
            }
        }
        val incomingKey = keyGen.create(INCOMING_SERVER_SETTINGS_KEY)
        val encoded = storage.getStringOrNull(incomingKey)
        if (encoded != null) {
            val incoming = serverSettingsDtoSerializer.deserialize(encoded)
            val initialized = incoming.withConcreteClientIdentity(
                storage.getStringOrDefault("client_id_preset_key", ClientIdPreference.EMAIL_MOBILE_KEY),
            )
            if (initialized != incoming) {
                editor.putString(incomingKey, serverSettingsDtoSerializer.serialize(initialized))
                changed = true
            }
        }
        return changed
    }

    @Suppress("LongMethod", "MagicNumber")
    @Synchronized
    override fun load(accountId: AccountId, storage: Storage): LegacyAccount {
        val keyGen = AccountKeyGenerator(accountId)

        val profileDto = profileDtoStorageHandler.load(accountId, storage)
        val identities = loadIdentities(accountId, storage)
        val email = identities.firstOrNull()?.email.orEmpty()
        val senderName = identities.firstOrNull()?.name

        fun value(name: String) = storage.getStringOrNull(keyGen.create(name))
        fun flag(name: String) = storage.getBoolean(keyGen.create(name), Defaults.flag(name))
        fun number(name: String) = storage.getInt(keyGen.create(name), Defaults.number(name))
        fun long(name: String) = storage.getLong(keyGen.create(name), Defaults.long(name))
        fun mode(name: String) = getEnumStringPref(storage, keyGen.create(name), Defaults.mode(name))
        fun privacy(name: String) = storage.getBoolean(keyGen.create(name), storage.getBoolean(name, Defaults.flag(name)))
        fun selection(role: String) = getEnumStringPref(storage, keyGen.create(role + "FolderSelection"), Defaults.selection)

        // Preserve the indexed id,selection read pairs and malformed enum warnings.
        val draftsFolderId = value("draftsFolderId")?.toLongOrNull()
        val draftsFolderSelection = selection("drafts")
        val sentFolderId = value("sentFolderId")?.toLongOrNull()
        val sentFolderSelection = selection("sent")
        val trashFolderId = value("trashFolderId")?.toLongOrNull()
        val trashFolderSelection = selection("trash")
        val archiveFolderId = value("archiveFolderId")?.toLongOrNull()
        val archiveFolderSelection = selection("archive")
        val spamFolderId = value("spamFolderId")?.toLongOrNull()
        val spamFolderSelection = selection("spam")

        val sortType = getEnumStringPref<SortType>(storage, keyGen.create("sortTypeEnum"), Defaults.sort)
        val sortAscending = SortType.entries.mapNotNull { type ->
            val key = keyGen.create("sortAscending.${type.name}")
            if (storage.contains(key)) type to storage.getBoolean(key, type.isDefaultAscending) else null
        }.toMap().toMutableMap()
        sortAscending[sortType] = storage.getBoolean(
            keyGen.create("sortAscending"),
            sortAscending[sortType] ?: sortType.isDefaultAscending,
        )

        val isFinishedSetup = flag("isFinishedSetup")

        val account = LegacyAccount(
            id = accountId,
            name = profileDto.name.takeIf { it.isNotEmpty() },
            email = email,
            senderName = senderName,
            profile = profileDto,
            incomingServerSettings = serverSettingsDtoSerializer.deserialize(
                storage.getStringOrDefault(keyGen.create(INCOMING_SERVER_SETTINGS_KEY), ""),
            ),
            outgoingServerSettings = serverSettingsDtoSerializer.deserialize(
                storage.getStringOrDefault(keyGen.create(OUTGOING_SERVER_SETTINGS_KEY), ""),
            ),
            oAuthState = value("oAuthState"),
            alwaysBcc = value("alwaysBcc"),
            automaticCheckIntervalMinutes = number("automaticCheckIntervalMinutes"),
            isNotifyNewMail = flag("notifyNewMail"),
            folderNotifyNewMailMode = mode("folderNotifyNewMailMode"),
            isNotifySelfNewMail = flag("notifySelfNewMail"),
            messagesNotificationChannelVersion = number("messagesNotificationChannelVersion"),
            legacyInboxFolder = value("inboxFolderName"),
            importedDraftsFolder = value("draftsFolderName"),
            importedSentFolder = value("sentFolderName"),
            importedTrashFolder = value("trashFolderName"),
            importedArchiveFolder = value("archiveFolderName"),
            importedSpamFolder = value("spamFolderName"),
            inboxFolderId = value("inboxFolderId")?.toLongOrNull(),
            draftsFolderId = draftsFolderId,
            draftsFolderSelection = draftsFolderSelection,
            sentFolderId = sentFolderId,
            sentFolderSelection = sentFolderSelection,
            trashFolderId = trashFolderId,
            trashFolderSelection = trashFolderSelection,
            archiveFolderId = archiveFolderId,
            archiveFolderSelection = archiveFolderSelection,
            spamFolderId = spamFolderId,
            spamFolderSelection = spamFolderSelection,
            autoExpandFolderId = value("autoExpandFolderId")?.toLongOrNull(),
            expungePolicy = getEnumStringPref(storage, keyGen.create("expungePolicy"), Defaults.expunge),
            isSyncRemoteDeletions = flag("syncRemoteDeletions"),
            maxPushFolders = number("maxPushFolders"),
            isSubscribedFoldersOnly = flag("subscribedFoldersOnly"),
            quoteStyle = getEnumStringPref(storage, keyGen.create("quoteStyle"), Defaults.quote),
            useCompression = flag("useCompression"),
            isSendClientInfoEnabled = flag("sendClientInfo"),
            isHideUserAgent = privacy("hideUserAgent"),
            isHideTimeZone = privacy("hideTimeZone"),
            importedAutoExpandFolder = value("autoExpandFolderName"),
            accountNumber = number("accountNumber"),
            sortType = sortType,
            sortAscending = sortAscending,
            showPictures = getEnumStringPref(storage, keyGen.create("showPicturesEnum"), Defaults.pictures),
            notificationSettings = NotificationSettings(
                isRingEnabled = flag("ring"),
                ringtone = storage.getStringOrDefault(keyGen.create("ringtone"), Defaults.ringtone),
                light = getEnumStringPref(storage, keyGen.create("notificationLight"), Defaults.light),
                vibration = NotificationVibration(
                    isEnabled = flag("vibrate"),
                    pattern = VibratePattern.deserialize(number("vibratePattern")),
                    repeatCount = number("vibrateTimes"),
                ),
            ),
            folderDisplayMode = mode("folderDisplayMode"),
            folderSyncMode = mode("folderSyncMode"),
            folderPushMode = mode("folderPushMode"),
            isSignatureBeforeQuotedText = flag("signatureBeforeQuotedText"),
            identities = identities,
            openPgpProvider = value("openPgpProvider")?.takeIf { it.isNotEmpty() },
            openPgpKey = long("cryptoKey"),
            isOpenPgpHideSignOnly = flag("openPgpHideSignOnly"),
            isOpenPgpEncryptSubject = flag("openPgpEncryptSubject"),
            isOpenPgpEncryptAllDrafts = flag("openPgpEncryptAllDrafts"),
            autocryptPreferEncryptMutual = flag("autocryptMutualMode"),
            isRemoteSearchFullText = flag("remoteSearchFullText"),
            remoteSearchNumResults = number("remoteSearchNumResults"),
            isUploadSentMessages = flag("uploadSentMessages"),
            lastSyncTime = long("lastSyncTime"),
            lastFolderListRefreshTime = long("lastFolderListRefreshTime"),
            shouldMigrateToOAuth = flag("migrateToOAuth"),
            folderPathDelimiter = storage.getStringOrDefault(
                key = keyGen.create(FOLDER_PATH_DELIMITER_KEY),
                defValue = FOLDER_DEFAULT_PATH_DELIMITER,
            ),
            isFinishedSetup = isFinishedSetup,
            removalId = value("removalId"),
        )
        return FixedAccountSettings.applyTo(account)
    }

    @Synchronized
    private fun loadIdentities(accountId: AccountId, storage: Storage): List<Identity> {
        val keyGen = AccountKeyGenerator(accountId)
        fun read(suffix: String): Identity? {
            fun key(name: String) = keyGen.create(name + suffix)
            val name = storage.getStringOrNull(key(IDENTITY_NAME_KEY))
            val email = storage.getStringOrNull(key(IDENTITY_EMAIL_KEY))
            val use = storage.getBoolean(key("signatureUse"), Defaults.flag("signatureUse"))
            val signature = storage.getStringOrNull(key("signature"))
            val html = storage.getBoolean(key("signatureIsHtml"), Defaults.flag("signatureIsHtml"))
            val description = if (suffix.isEmpty()) email else storage.getStringOrNull(key(IDENTITY_DESCRIPTION_KEY))
            val reply = if (suffix.isEmpty()) null else storage.getStringOrNull(key("replyTo"))
            if (suffix.isNotEmpty() && email == null) return null
            return Identity(
                name = name, email = email, signatureUse = use, signature = signature,
                signatureIsHtml = html, description = description, replyTo = reply,
            )
        }
        val identities = ArrayList<Identity>()
        while (true) {
            // Read all seven keys even for the terminal missing email.
            identities.add(read(".${identities.size}") ?: break)
        }
        if (identities.isEmpty()) identities.add(checkNotNull(read("")))
        return identities
    }

    @Suppress("LongMethod")
    @Synchronized
    override fun save(data: LegacyAccount, storage: Storage, editor: StorageEditor) {
        val keyGen = AccountKeyGenerator(data.id)

        profileDtoStorageHandler.save(data.profile, storage, editor)

        if (!storage.getStringOrDefault("accountUuids", "").contains(data.id.toString())) {
            var accountUuids = storage.getStringOrDefault("accountUuids", "")
            accountUuids += (if (accountUuids.isNotEmpty()) "," else "") + data.id.toString()
            editor.putString("accountUuids", accountUuids)
        }

        with(FixedAccountSettings.applyTo(data)) {
            val fixed = FixedAccountSettings.storageValues
            fun fixedFlag(name: String) = editor.putBoolean(keyGen.create(name), fixed.getValue(name).toBooleanStrict())
            fun fixedInt(name: String) = editor.putInt(keyGen.create(name), fixed.getValue(name).toInt())
            editor.putString(
                keyGen.create(INCOMING_SERVER_SETTINGS_KEY),
                serverSettingsDtoSerializer.serialize(incomingServerSettings.withConcreteClientIdentity()),
            )
            editor.putString(
                keyGen.create(OUTGOING_SERVER_SETTINGS_KEY),
                serverSettingsDtoSerializer.serialize(outgoingServerSettings),
            )
            editor.putString(keyGen.create("oAuthState"), oAuthState)
            editor.putString(keyGen.create("alwaysBcc"), alwaysBcc)
            editor.putInt(keyGen.create("automaticCheckIntervalMinutes"), automaticCheckIntervalMinutes)
            editor.putInt(keyGen.create("idleRefreshMinutes"), idleRefreshMinutes)
            fixedInt("displayCount")
            editor.putBoolean(keyGen.create("notifyNewMail"), isNotifyNewMail)
            editor.putString(keyGen.create("folderNotifyNewMailMode"), folderNotifyNewMailMode.name)
            editor.putBoolean(keyGen.create("notifySelfNewMail"), isNotifySelfNewMail)
            fixedFlag("notifyContactsMailOnly")
            fixedFlag("ignoreChatMessages")
            editor.putBoolean(keyGen.create("notifyMailCheck"), isNotifySync)
            editor.putInt(keyGen.create("messagesNotificationChannelVersion"), messagesNotificationChannelVersion)
            editor.putInt(keyGen.create("deletePolicy"), deletePolicy.setting)
            editor.putString(keyGen.create("inboxFolderName"), legacyInboxFolder)
            editor.putString(keyGen.create("draftsFolderName"), importedDraftsFolder)
            editor.putString(keyGen.create("sentFolderName"), importedSentFolder)
            editor.putString(keyGen.create("trashFolderName"), importedTrashFolder)
            editor.putString(keyGen.create("archiveFolderName"), importedArchiveFolder)
            editor.putString(keyGen.create("spamFolderName"), importedSpamFolder)
            editor.putString(keyGen.create("inboxFolderId"), inboxFolderId?.toString())
            editor.putString(keyGen.create("draftsFolderId"), draftsFolderId?.toString())
            editor.putString(keyGen.create("sentFolderId"), sentFolderId?.toString())
            editor.putString(keyGen.create("trashFolderId"), trashFolderId?.toString())
            editor.putString(keyGen.create("archiveFolderId"), archiveFolderId?.toString())
            editor.putString(keyGen.create("spamFolderId"), spamFolderId?.toString())
            editor.putString(keyGen.create("archiveFolderSelection"), archiveFolderSelection.name)
            editor.putString(keyGen.create("draftsFolderSelection"), draftsFolderSelection.name)
            editor.putString(keyGen.create("sentFolderSelection"), sentFolderSelection.name)
            editor.putString(keyGen.create("spamFolderSelection"), spamFolderSelection.name)
            editor.putString(keyGen.create("trashFolderSelection"), trashFolderSelection.name)
            editor.putString(keyGen.create("autoExpandFolderName"), importedAutoExpandFolder)
            editor.putString(keyGen.create("autoExpandFolderId"), autoExpandFolderId?.toString())
            editor.putInt(keyGen.create("accountNumber"), accountNumber)
            editor.putString(keyGen.create("sortTypeEnum"), sortType.name)
            editor.putBoolean(keyGen.create("sortAscending"), sortAscending[sortType] ?: sortType.isDefaultAscending)
            SortType.entries.forEach { type ->
                val key = keyGen.create("sortAscending.${type.name}")
                sortAscending[type]?.let { editor.putBoolean(key, it) } ?: editor.remove(key)
            }
            editor.putString(keyGen.create("showPicturesEnum"), showPictures.name)
            editor.putString(keyGen.create("folderDisplayMode"), folderDisplayMode.name)
            editor.putString(keyGen.create("folderSyncMode"), folderSyncMode.name)
            editor.putString(keyGen.create("folderPushMode"), folderPushMode.name)
            editor.putBoolean(keyGen.create("signatureBeforeQuotedText"), isSignatureBeforeQuotedText)
            editor.putString(keyGen.create("expungePolicy"), expungePolicy.name)
            editor.putBoolean(keyGen.create("syncRemoteDeletions"), isSyncRemoteDeletions)
            editor.putInt(keyGen.create("maxPushFolders"), maxPushFolders)
            editor.putBoolean(keyGen.create("subscribedFoldersOnly"), isSubscribedFoldersOnly)
            fixedInt("maximumPolledMessageAge")
            editor.putInt(keyGen.create("maximumAutoDownloadMessageSize"), maximumAutoDownloadMessageSize)
            editor.putString(keyGen.create("messageFormat"), messageFormat.name)
            fixedFlag("messageReadReceipt")
            editor.putString(keyGen.create("quoteStyle"), quoteStyle.name)
            editor.putString(keyGen.create("quotePrefix"), fixed.getValue("quotePrefix"))
            fixedFlag("defaultQuotedTextShown")
            fixedFlag("replyAfterQuote")
            fixedFlag("stripSignature")
            editor.putLong(keyGen.create("cryptoKey"), openPgpKey)
            editor.putBoolean(keyGen.create("openPgpHideSignOnly"), isOpenPgpHideSignOnly)
            editor.putBoolean(keyGen.create("openPgpEncryptSubject"), isOpenPgpEncryptSubject)
            editor.putBoolean(keyGen.create("openPgpEncryptAllDrafts"), isOpenPgpEncryptAllDrafts)
            editor.putString(keyGen.create("openPgpProvider"), openPgpProvider)
            editor.putBoolean(keyGen.create("autocryptMutualMode"), autocryptPreferEncryptMutual)
            editor.putBoolean(keyGen.create("remoteSearchFullText"), isRemoteSearchFullText)
            editor.putInt(keyGen.create("remoteSearchNumResults"), remoteSearchNumResults)
            editor.putBoolean(keyGen.create("uploadSentMessages"), isUploadSentMessages)
            editor.putBoolean(keyGen.create("markMessageAsReadOnView"), Defaults.flag("markMessageAsReadOnView"))
            editor.putBoolean(keyGen.create("markMessageAsReadOnDelete"), isMarkMessageAsReadOnDelete)
            fixedFlag("alwaysShowCcBcc")

            editor.putBoolean(keyGen.create("vibrate"), notificationSettings.vibration.isEnabled)
            editor.putInt(keyGen.create("vibratePattern"), notificationSettings.vibration.pattern.serialize())
            editor.putInt(keyGen.create("vibrateTimes"), notificationSettings.vibration.repeatCount)
            editor.putBoolean(keyGen.create("ring"), notificationSettings.isRingEnabled)
            editor.putString(keyGen.create("ringtone"), notificationSettings.ringtone)
            editor.putString(keyGen.create("notificationLight"), notificationSettings.light.name)
            editor.putLong(keyGen.create("lastSyncTime"), lastSyncTime)
            editor.putLong(keyGen.create("lastFolderListRefreshTime"), lastFolderListRefreshTime)
            editor.putBoolean(keyGen.create("isFinishedSetup"), isFinishedSetup)
            editor.putString(keyGen.create("removalId"), removalId)
            editor.putBoolean(keyGen.create("useCompression"), useCompression)
            editor.putBoolean(keyGen.create("sendClientInfo"), isSendClientInfoEnabled)
            editor.putBoolean(keyGen.create("hideUserAgent"), isHideUserAgent)
            editor.putBoolean(keyGen.create("hideTimeZone"), isHideTimeZone)
            editor.putBoolean(keyGen.create("migrateToOAuth"), shouldMigrateToOAuth)
            editor.putString(keyGen.create(FOLDER_PATH_DELIMITER_KEY), folderPathDelimiter)
        }

        saveIdentities(data, storage, editor)
    }

    @Synchronized
    override fun delete(accountId: AccountId, storage: Storage, editor: StorageEditor) {
        val accountUuid = accountId.toString()

        profileDtoStorageHandler.delete(accountId, storage, editor)

        // Get the list of account UUIDs
        val uuids = storage
            .getStringOrDefault("accountUuids", "")
            .split(",".toRegex())
            .dropLastWhile { it.isEmpty() }
            .toTypedArray()

        // Create a list of all account UUIDs excluding this account
        val newUuids = ArrayList<String>(uuids.size)
        for (uuid in uuids) {
            if (uuid != accountUuid) {
                newUuids.add(uuid)
            }
        }

        // Only change the 'accountUuids' value if this account's UUID was listed before
        if (newUuids.size < uuids.size) {
            val accountUuids = newUuids.joinToString(",")
            editor.putString("accountUuids", accountUuids)
        }

        // Remove all preference keys for this account
        val prefix = "$accountId."
        for (key in storage.getAll().keys) {
            if (key.startsWith(prefix)) {
                editor.remove(key)
            }
        }
    }

    @Synchronized
    private fun saveIdentities(data: LegacyAccount, storage: Storage, editor: StorageEditor) {
        deleteIdentities(data.id, storage, editor)
        var ident = 0
        val keyGen = AccountKeyGenerator(data.id)

        with(data) {
            for (identity in identities) {
                editor.putString(keyGen.create("$IDENTITY_NAME_KEY.$ident"), identity.name)
                editor.putString(keyGen.create("$IDENTITY_EMAIL_KEY.$ident"), identity.email)
                editor.putBoolean(keyGen.create("signatureUse.$ident"), identity.signatureUse)
                editor.putString(keyGen.create("signature.$ident"), identity.signature)
                editor.putBoolean(keyGen.create("signatureIsHtml.$ident"), identity.signatureIsHtml)
                editor.putString(keyGen.create("$IDENTITY_DESCRIPTION_KEY.$ident"), identity.description)
                editor.putString(keyGen.create("replyTo.$ident"), identity.replyTo)
                ident++
            }
        }
    }

    @Synchronized
    private fun deleteIdentities(accountId: AccountId, storage: Storage, editor: StorageEditor) {
        val keyGen = AccountKeyGenerator(accountId)

        var index = 0
        while (storage.getStringOrNull(keyGen.create("$IDENTITY_EMAIL_KEY.$index")) != null) {
            for (name in IDENTITY_KEYS) editor.remove(keyGen.create("$name.$index"))
            index++
        }
    }

    private inline fun <reified T : Enum<T>> getEnumStringPref(storage: Storage, key: String, defaultEnum: T): T {
        return try {
            storage.getEnumOrDefault<T>(key, defaultEnum)
        } catch (ex: IllegalArgumentException) {
            logger.warn(tag = TAG, throwable = ex) {
                "Unable to convert preference key [$key] to enum of type defaultEnum: $defaultEnum"
            }

            defaultEnum
        }
    }

    companion object {
        const val ACCOUNT_DESCRIPTION_KEY = "description"
        const val INCOMING_SERVER_SETTINGS_KEY = "incomingServerSettings"
        const val OUTGOING_SERVER_SETTINGS_KEY = "outgoingServerSettings"

        const val IDENTITY_NAME_KEY = "name"
        const val IDENTITY_EMAIL_KEY = "email"
        const val IDENTITY_DESCRIPTION_KEY = "description"

        private val IDENTITY_KEYS = arrayOf(
            IDENTITY_NAME_KEY, IDENTITY_EMAIL_KEY, "signatureUse", "signature", "signatureIsHtml", IDENTITY_DESCRIPTION_KEY, "replyTo",
        )

        const val FOLDER_PATH_DELIMITER_KEY = "folderPathDelimiter"
    }
}
