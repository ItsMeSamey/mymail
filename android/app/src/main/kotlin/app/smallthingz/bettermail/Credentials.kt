package app.smallthingz.bettermail

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class VaultFailure(val notice: String) {
    MISSING_KEY("Saved accounts cannot be unlocked: the encryption key is missing."),
    INVALID_KEY("Saved accounts cannot be unlocked: the encryption key is unavailable."),
    BAD_CIPHER("Saved accounts cannot be unlocked: the encrypted data is invalid."),
    STORAGE("Saved account storage could not be read or written."),
    COMMIT_UNCERTAIN("Credential recovery was not confirmed. Restart MyMail before trying again.")
}
internal class VaultUnavailable(val failure: VaultFailure): IllegalStateException(failure.notice)

/** Exact opaque local authority, never printed or sent outside the app. */
internal data class VaultReceipt(val alias: String, val vault: String?, val sync: String?, val pending: Boolean) {
    override fun toString() = "VaultReceipt(<redacted>)"
}

/** Android-only storage. Writes are serialized on the mail worker. */
internal class Credentials(
    context: Context,
    private val keys: KeyAccess = AndroidKeys,
    private val commit: (android.content.SharedPreferences.Editor) -> Boolean = { it.commit() },
    private val syncDirectory: (java.io.File) -> Unit = { directory ->
        val fd = android.system.Os.open(directory.absolutePath,
            android.system.OsConstants.O_RDONLY, 0)
        try {
            check(android.system.OsConstants.S_ISDIR(android.system.Os.fstat(fd).st_mode))
            android.system.Os.fsync(fd)
        } finally { android.system.Os.close(fd) }
    }
) {
    internal interface KeyAccess {
        fun get(alias: String): SecretKey?
        fun create(alias: String): SecretKey
    }
    private object AndroidKeys : KeyAccess {
        private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        override fun get(alias: String) = store().getKey(alias, null) as? SecretKey
        override fun create(alias: String): SecretKey {
            check(!store().containsAlias(alias))
            return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
    }
    private val store = context.getSharedPreferences("bettermail.accounts", Context.MODE_PRIVATE)
    private val archiveDirectory = context.noBackupFilesDir.resolve("credential-vault-recovery")
    private var uncertain = false
    private var cachedKey: Pair<String,SecretKey>? = null
    private val legacyAlias = "BetterMail.Login.v1"

    private fun available() { if (uncertain) throw VaultUnavailable(VaultFailure.COMMIT_UNCERTAIN) }
    private fun alias(): String {
        val name = store.getString("active-key-alias", null) ?: legacyAlias
        if (name != legacyAlias && !name.matches(Regex("BetterMail[.]Login[.]recovery[.][0-9a-f-]{36}")))
            throw VaultUnavailable(VaultFailure.STORAGE)
        return name
    }
    fun receipt(): VaultReceipt {
        available()
        return try { VaultReceipt(alias(), store.getString("vault", null),
            store.getString("centeral-sync-v1", null), store.getBoolean("centeral-sync-pending", false)) }
        catch (failure: VaultUnavailable) { throw failure }
        catch (_: Exception) { throw VaultUnavailable(VaultFailure.STORAGE) }
    }
    fun hasRecoveryArchive(): Boolean = archiveDirectory.exists()
    private fun keyFor(name: String, create: Boolean): SecretKey {
        cachedKey?.takeIf { it.first == name }?.let { return it.second }
        val key = try { keys.get(name) ?: if (create) keys.create(name) else throw VaultUnavailable(VaultFailure.MISSING_KEY) }
        catch (failure: VaultUnavailable) { throw failure }
        catch (_: Exception) { throw VaultUnavailable(VaultFailure.INVALID_KEY) }
        cachedKey = name to key
        return key
    }
    private fun open(raw: String, name: String): ByteArray {
        val key = keyFor(name, false)
        return try {
            val data = Base64.decode(raw, Base64.NO_WRAP)
            require(data.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
            cipher.doFinal(data, 12, data.size - 12)
        } catch (_: java.security.InvalidKeyException) { throw VaultUnavailable(VaultFailure.INVALID_KEY) }
        catch (_: Exception) { throw VaultUnavailable(VaultFailure.BAD_CIPHER) }
    }

    fun accounts(): List<JSONObject> {
        val exact = receipt()
        val raw = exact.vault ?: return emptyList()
        val bytes = open(raw, exact.alias)
        return try {
            val entries = JSONArray(bytes.decodeToString(throwOnInvalidSequence = true))
            List(entries.length()) { entries.getJSONObject(it) }
        } catch (_: Exception) { throw VaultUnavailable(VaultFailure.BAD_CIPHER) }
        finally { bytes.fill(0) }
    }

    private fun sealWith(bytes: ByteArray, key: SecretKey): String {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == 12)
            return Base64.encodeToString(cipher.iv + cipher.doFinal(bytes), Base64.NO_WRAP)
        } catch (_: java.security.InvalidKeyException) { throw VaultUnavailable(VaultFailure.INVALID_KEY) }
        finally { bytes.fill(0) }
    }
    private fun seal(bytes: ByteArray): String {
        val exact = receipt()
        return sealWith(bytes,keyFor(exact.alias, exact.vault == null && exact.sync == null))
    }
    private fun checkedCommit(edit: android.content.SharedPreferences.Editor) {
        try { if (commit(edit)) return } catch (_: Exception) { }
        // SharedPreferences may change its in-memory map even when the
        // synchronous disk commit fails. Never continue on ambiguous state.
        uncertain = true
        throw VaultUnavailable(VaultFailure.COMMIT_UNCERTAIN)
    }

    /** Differentiate unreadable credentials from readable credentials with an
     * unreadable sync binding. Only known cryptographic failures mean no
     * readable local accounts; storage/uncertainty errors must stop. */
    fun readableAccountsForRecovery(): List<JSONObject> = try { accounts() }
        catch (failure: VaultUnavailable) {
            when (failure.failure) {
                VaultFailure.MISSING_KEY, VaultFailure.INVALID_KEY, VaultFailure.BAD_CIPHER -> emptyList()
                else -> throw failure
            }
        }

    /** Only a fully validated, explicitly confirmed portable import calls this.
     * Caller holds the serialized worker; no remote operations are possible. */
    fun recover(expected: VaultReceipt, entries: List<JSONObject>, stillLive: () -> Unit = {}) {
        available()
        require(entries.isNotEmpty())
        if (receipt() != expected || expected.vault == null && expected.sync == null)
            throw VaultUnavailable(VaultFailure.STORAGE)
        val existing = readableAccountsForRecovery()
        val failure = try { accounts(); syncSettings(); null } catch (failure: VaultUnavailable) { failure }
        if (failure == null) throw VaultUnavailable(VaultFailure.STORAGE)
        when (failure.failure) {
            VaultFailure.MISSING_KEY, VaultFailure.INVALID_KEY, VaultFailure.BAD_CIPHER -> Unit
            else -> throw failure
        }
        // The sync binding may be the only unreadable ciphertext. Never
        // replace a still-readable local record, even during explicit recovery.
        if (existing.any { original -> entries.none { it.toString() == original.toString() } })
            throw VaultUnavailable(VaultFailure.STORAGE)
        val archived = JSONObject().put("format","mymail-opaque-vault-v1").put("alias",expected.alias)
            .put("vault",expected.vault ?: JSONObject.NULL).put("sync",expected.sync ?: JSONObject.NULL)
            .put("pending",expected.pending).toString().toByteArray()
        try {
            if (!archiveDirectory.isDirectory) {
                check(archiveDirectory.mkdir() || archiveDirectory.isDirectory)
            }
            check(archiveDirectory.canonicalFile == archiveDirectory.absoluteFile)
            android.system.Os.chmod(archiveDirectory.absolutePath, 448) // 0700
            // A prior failed creation may have left the directory present but
            // not durable; always sync the parent before relying on it.
            syncDirectory(archiveDirectory.parentFile!!)
            val file = archiveDirectory.resolve("original-"+java.util.UUID.randomUUID()+".json")
            check(file.createNewFile())
            android.system.Os.chmod(file.absolutePath, 384) // 0600
            java.io.FileOutputStream(file).use { output ->
                output.write(archived); output.fd.sync()
            }
            check(file.readBytes().contentEquals(archived))
            syncDirectory(archiveDirectory)
        } catch (_: Exception) { throw VaultUnavailable(VaultFailure.STORAGE) }
        finally { archived.fill(0) }
        // Consent may expire while the opaque archive is being persisted.
        // Keep that archive; do not mint a replacement alias unless still live.
        stillLive()
        val name = "BetterMail.Login.recovery."+java.util.UUID.randomUUID()
        val key = try { keys.create(name) }
            catch (_: Exception) { throw VaultUnavailable(VaultFailure.INVALID_KEY) }
        val sealed = sealWith(JSONArray(entries).toString().toByteArray(), key)
        if (receipt() != expected) throw VaultUnavailable(VaultFailure.STORAGE)
        stillLive()
        checkedCommit(store.edit().putString("active-key-alias",name).putString("vault",sealed)
            .remove("centeral-sync-v1").remove("centeral-sync-pending"))
        cachedKey = name to key
        // Never report success until the newly selected active data decrypts
        // and matches the exact validated input.
        try {
            check(receipt().alias == name && receipt().vault == sealed && receipt().sync == null)
            check(accounts().map { it.toString() } == entries.map { it.toString() })
        } catch (_: Exception) { uncertain = true; throw VaultUnavailable(VaultFailure.COMMIT_UNCERTAIN) }
    }

    fun save(entries: List<JSONObject>, settings: SyncSettings? = null) {
        val edit = store.edit().putString("vault", seal(JSONArray(entries).toString().toByteArray()))
        if (settings != null) putSettings(edit,settings)
        checkedCommit(edit)
    }

    private fun putSettings(edit:android.content.SharedPreferences.Editor,settings:SyncSettings) {
        val pending = JSONArray()
        settings.pending.forEach { (host,user) -> pending.put(JSONArray().put(host).put(user)) }
        val credentialPending=JSONArray()
        settings.credentialPending.forEach{(host,user)->credentialPending.put(JSONArray().put(host).put(user))}
        val data=JSONObject().put("signer",settings.signer).put("account",settings.account)
            .put("local",settings.local).put("uncertain",settings.uncertain).put("pending",pending)
            .put("preferenceKey",settings.preferenceKey).put("preferenceDigest",settings.preferenceDigest)
            .put("credentialKey",settings.credentialKey).put("credentialCipherDigest",settings.credentialCipherDigest)
            .put("credentialPending",credentialPending)
        edit.putString("centeral-sync-v1",seal(data.toString().toByteArray())).remove("centeral-sync-pending")
    }

    fun saveSyncSettings(settings:SyncSettings) {
        if(syncSettings()==settings)return
        val edit=store.edit()
        putSettings(edit,settings)
        checkedCommit(edit)
    }

    data class SyncSettings(val signer:String,var account:String="",
                       val pending:MutableSet<CredentialId> = mutableSetOf(),
                       var local:String="",var uncertain:Boolean=false,
                       var preferenceKey:String="",var preferenceDigest:String="",
                       var credentialKey:String="",var credentialCipherDigest:String="",
                       val credentialPending:MutableSet<CredentialId> = mutableSetOf()){
        override fun toString()="MyMailSyncSettings(<redacted>)"
    }

    fun syncSettings(): SyncSettings? {
        val exact = receipt()
        val raw = exact.sync ?: return null
        val bytes = open(raw, exact.alias)
        val value = try { JSONObject(bytes.decodeToString(throwOnInvalidSequence = true)) }
            catch (_: Exception) { throw VaultUnavailable(VaultFailure.BAD_CIPHER) }
            finally { bytes.fill(0) }
        return try {
        val settings = SyncSettings(value.getString("signer"), value.optString("account"),
            local=value.optString("local"),uncertain=value.optBoolean("uncertain",false),
            preferenceKey=value.optString("preferenceKey"),preferenceDigest=value.optString("preferenceDigest"),
            credentialKey=value.optString("credentialKey"),credentialCipherDigest=value.optString("credentialCipherDigest"))
        value.optJSONArray("pending")?.let { rows ->
            for (i in 0 until rows.length()) {
                val pair = rows.getJSONArray(i)
                settings.pending.add(pair.getString(0) to pair.getString(1))
            }
        }
        value.optJSONArray("credentialPending")?.let{rows->
            for(i in 0 until rows.length()){
                val pair=rows.getJSONArray(i)
                settings.credentialPending.add(pair.getString(0) to pair.getString(1))
            }
        }
        if (store.getBoolean("centeral-sync-pending", false))
            settings.pending.addAll(CredentialSnapshot.saved(accounts()).keys)
        settings
        } catch (failure: VaultUnavailable) { throw failure }
        catch (_: Exception) { throw VaultUnavailable(VaultFailure.BAD_CIPHER) }
    }
}
