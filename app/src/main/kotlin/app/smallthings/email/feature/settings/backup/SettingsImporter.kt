package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.BackupPolicy.flag
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.HOST
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import java.io.InputStream
import app.smallthings.email.legacy.logging.Log

private const val TAG = "SettingsImporter"

@Suppress("LongParameterList")
class SettingsImporter internal constructor(
    private val settingsFileParser: SettingsFileParser,
    private val generalSettingsValidator: GeneralSettingsValidator,
    private val accountSettingsValidator: AccountSettingsValidator,
    private val generalSettingsUpgrader: GeneralSettingsUpgrader,
    private val accountSettingsUpgrader: AccountSettingsUpgrader,
    private val generalSettingsWriter: GeneralSettingsWriter,
    private val accountSettingsWriter: AccountSettingsWriter,
) {
    /**
     * Parses an import [InputStream] and returns information on whether it contains global settings and/or account
     * settings. For all account configurations found, the name of the account along with the account UUID is returned.
     *
     * @param inputStream An `InputStream` to read the settings from.
     *
     * @return An [ImportContents] instance containing information about the contents of the settings file.
     *
     * @throws SettingsImportExportException In case of an error.
     */
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    @Throws(SettingsImportExportException::class)
    fun getImportStreamContents(inputStream: InputStream): ImportContents {
        try {
            val imported = settingsFileParser.parseSettings(inputStream)

            // If the stream contains global settings the "globalSettings" member will not be null
            val globalSettings = (imported.globalSettings != null)

            val accounts = imported.accounts.map { importedAccount ->
                AccountDescription(
                    name = getAccountDisplayName(importedAccount),
                    uuid = importedAccount.uuid,
                )
            }

            if (!globalSettings && accounts.isEmpty()) {
                throw SettingsImportExportException("Neither global settings nor account settings could be found")
            }

            return ImportContents(globalSettings, accounts)
        } catch (e: SettingsImportExportException) {
            throw e
        } catch (e: Exception) {
            throw SettingsImportExportException(e)
        }
    }

    /**
     * Reads an import [InputStream] and imports the global settings and/or account configurations specified by the
     * arguments.
     *
     * @param inputStream The `InputStream` to read the settings from.
     * @param globalSettings `true` if global settings should be imported from the file.
     * @param accountUuids A list of UUIDs of the accounts that should be imported.
     *
     * @return An [ImportResults] instance containing information about errors and successfully imported accounts.
     *
     * @throws SettingsImportExportException In case of an error.
     */
    @Suppress("TooGenericExceptionCaught")
    @Throws(SettingsImportExportException::class)
    suspend fun importSettings(
        inputStream: InputStream,
        globalSettings: Boolean,
        accountUuids: List<String>,
    ): ImportResults {
        try {
            var globalSettingsImported = false
            val importedAccounts = mutableListOf<AccountDescriptionPair>()
            val erroneousAccounts = mutableListOf<AccountDescription>()

            val allContents = settingsFileParser.parseSettings(inputStream)
            val privacyDefaults = ImportedAccountPrivacy.fromGlobalSettings(allContents.globalSettings)

            val contents = filterSettings(allContents, globalSettings, accountUuids)

            // Account loading persists missing per-account privacy keys from the old defaults.
            // Failure aborts the entire import before any globals or accounts can be written.
            accountSettingsWriter.prepareForImport()

            if (contents.globalSettings != null) {
                globalSettingsImported = importGeneralSettings(contents.contentVersion, contents.globalSettings)
            }

            for (account in contents.accounts) {
                try {
                    val importResult = importAccount(contents.contentVersion, account, privacyDefaults)
                    importedAccounts.add(importResult)
                } catch (e: InvalidSettingValueException) {
                    Log.e(TAG, "A backup account has invalid settings")

                    erroneousAccounts.add(AccountDescription(account.name!!, account.uuid))
                } catch (e: Exception) {
                    Log.e(TAG, "A backup account could not be imported")

                    erroneousAccounts.add(AccountDescription(account.name!!, account.uuid))
                }
            }

            return ImportResults(globalSettingsImported, importedAccounts, erroneousAccounts)
        } catch (e: SettingsImportExportException) {
            throw e
        } catch (e: Exception) {
            throw SettingsImportExportException(e)
        }
    }

    private fun filterSettings(
        contents: SettingsFile.Contents,
        importGeneralSettings: Boolean,
        importAccountUuids: List<String>,
    ): SettingsFile.Contents {
        // Local equality indexes only. File order, duplicate entries and
        // repeated missing requests are intentional compatibility behavior.
        val count = contents.accounts.size
        val ids = HashMap<String, Int>()
        val rows = IntArray(Math.addExact(Math.addExact(count, 1), importAccountUuids.size))
        rows[0] = count
        contents.accounts.forEachIndexed { i, account -> rows[i + 1] = ids.getOrPut(account.uuid) { i } }
        importAccountUuids.forEachIndexed { i, uuid -> rows[count + 1 + i] = ids[uuid] ?: -1 }
        val flags = flag(importGeneralSettings, 1) or flag(contents.globalSettings != null, 2)
        val plan = BackupPolicy.project(1, flags, rows)
        if (plan[0] == -1) Log.w(TAG, "Was asked to import global settings but none found.")
        repeat(plan[1]) { Log.w(TAG, "A selected account was not found in the backup") }
        return contents.copy(
            globalSettings = contents.globalSettings.takeIf { plan[0] == 1 },
            accounts = List(plan.size - 2) { contents.accounts[plan[it + 2]] },
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private fun importGeneralSettings(contentVersion: Int, settings: SettingsMap): Boolean {
        return try {
            val validatedSettings = generalSettingsValidator.validate(contentVersion, settings)

            val currentSettings = generalSettingsUpgrader.upgrade(contentVersion, validatedSettings)

            generalSettingsWriter.write(currentSettings)
        } catch (e: Exception) {
            Log.e(TAG, "General settings could not be imported")
            false
        }
    }

    private suspend fun importAccount(
        contentVersion: Int,
        account: SettingsFile.Account,
        privacyDefaults: ImportedAccountPrivacy,
    ): AccountDescriptionPair {
        val validatedAccount = accountSettingsValidator.validate(contentVersion, account)

        val currentAccount = privacyDefaults.apply(
            accountSettingsUpgrader.upgrade(contentVersion, validatedAccount),
            account.settings,
        )

        val accountMapping = accountSettingsWriter.write(currentAccount)

        val incoming = currentAccount.incoming
        val incomingServerName = incoming.settings[HOST] as? String
        val incomingAuthenticationType = incoming.settings[AUTHENTICATION_TYPE] as String
        val incomingPassword = incoming.settings[PASSWORD] as? String
        val outgoing = currentAccount.outgoing
        val outgoingServerName = outgoing.settings[HOST] as? String
        val outgoingAuthenticationType = outgoing.settings[AUTHENTICATION_TYPE] as String
        val outgoingUsername = outgoing.settings[USERNAME] as? String ?: ""
        val outgoingPassword = outgoing.settings[PASSWORD] as? String
        fun auth(name: String) = when (name) { "EXTERNAL" -> 1; "XOAUTH2" -> 2; else -> 0 }
        val flags = flag(incomingPassword.isNullOrEmpty(), 1) or flag(outgoingUsername.isNotEmpty(), 2) or
            flag(outgoingPassword.isNullOrEmpty(), 4)
        val prompts = Settings.promptsV1(auth(incomingAuthenticationType), auth(outgoingAuthenticationType), flags)
        return AccountDescriptionPair(
            accountMapping.first,
            accountMapping.second,
            prompts and 1 != 0,
            prompts and 2 != 0,
            prompts and 4 != 0,
            incomingServerName!!,
            outgoingServerName!!,
        )
    }

    private fun getAccountDisplayName(account: SettingsFile.Account): String {
        return account.name?.takeIf { it.isNotEmpty() }
            ?: account.identities?.firstOrNull()?.email
            ?: error("Account name missing")
    }
}
