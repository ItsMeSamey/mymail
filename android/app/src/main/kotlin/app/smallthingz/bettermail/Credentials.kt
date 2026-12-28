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

    fun save(entries: List<JSONObject>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(JSONArray(entries).toString().toByteArray())
        check(store.edit().putString("vault", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    fun syncSettings():Pair<String,String>? {
        val raw=store.getString("centeral-sync-v1",null) ?:return null
        val data=Base64.decode(raw,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data,0,12))
        val value=JSONObject(String(cipher.doFinal(data,12,data.size-12),Charsets.UTF_8))
        return value.getString("passphrase") to value.getString("signer")
    }

    fun saveSyncSettings(passphrase:String,signer:String){
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key)
        val data=cipher.iv+cipher.doFinal(JSONObject().put("passphrase",passphrase)
            .put("signer",signer).toString().toByteArray(Charsets.UTF_8))
        check(store.edit().putString("centeral-sync-v1",Base64.encodeToString(data,Base64.NO_WRAP)).commit())
    }
    fun syncPending()=store.getBoolean("centeral-sync-pending",false)
    fun setSyncPending(pending:Boolean){
        check(store.edit().putBoolean("centeral-sync-pending",pending).commit())
    }
}
