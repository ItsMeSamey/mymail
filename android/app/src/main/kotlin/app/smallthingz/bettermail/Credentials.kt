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

/** Android-only storage. Writes are serialized on the mail worker. */
internal class Credentials(context: Context) {
    private val store = context.getSharedPreferences("bettermail.accounts", Context.MODE_PRIVATE)
    private val alias = "BetterMail.Login.v1"
    private val key by lazy {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey) ?: run {
            check(!store.contains("vault"))
            KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
    }

    fun accounts(): List<JSONObject> {
        val raw = store.getString("vault", null) ?: return emptyList()
        val data = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        val entries = JSONArray(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
        return List(entries.length()) { entries.getJSONObject(it) }
    }

    private fun seal(bytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(bytes), Base64.NO_WRAP)
    }

    fun save(entries: List<JSONObject>, settings: SyncSettings? = null) {
        val edit = store.edit().putString("vault", seal(JSONArray(entries).toString().toByteArray()))
        if (settings != null) putSettings(edit,settings)
        check(edit.commit())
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
        check(edit.commit())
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
        val raw = store.getString("centeral-sync-v1", null) ?: return null
        val data = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        val value = JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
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
        return settings
    }
}
