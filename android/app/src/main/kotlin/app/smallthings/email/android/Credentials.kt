package app.smallthings.email.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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

/** Android-only storage. Called exclusively on the mail worker. */
internal class Credentials(private val context: Context) {
    private val store = context.getSharedPreferences("mymail.accounts", Context.MODE_PRIVATE)
    private val alias = "MyMail.Login.v1"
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
        val raw = store.getString("vault", null) ?: return migrate().also { save(it) }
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

    // Remove this reader only after the personal installation has successfully migrated.
    private fun migrate(): List<JSONObject> {
        val path = context.getDatabasePath("preferences_storage")
        if (!path.isFile) return emptyList()
        return SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READONLY, {
            error("Cannot read old sign-ins")
        }).use { db ->
            fun read(key: String) = db.rawQuery(
                "SELECT value FROM preferences_storage WHERE primkey=?", arrayOf(key),
            ).use { if (it.moveToFirst()) it.getString(0) else null }
            read("accountUuids").orEmpty().split(',').filter(String::isNotBlank).mapNotNull { id ->
                if (read("$id.isFinishedSetup") == "false") return@mapNotNull null
                val source = read("$id.incomingServerSettings")?.let(::JSONObject) ?: return@mapNotNull null
                if (!source.optString("type").equals("imap", true) || source.optInt("port") != 993 ||
                    source.optString("connectionSecurity") != "SSL_TLS_REQUIRED") return@mapNotNull null
                val login = JSONObject().put("user", source.getString("username"))
                    .put("host", source.getString("host").lowercase())
                val auth = read("$id.oAuthState")?.takeIf { it.startsWith("{") }?.let(::JSONObject)
                val token = auth?.optJSONObject("mLastTokenResponse") ?: auth?.optJSONObject("tokenResponse")
                val refresh = auth?.optString("refreshToken").orEmpty().ifBlank { token?.optString("refresh_token").orEmpty() }
                if (refresh.isNotEmpty() && source.optString("authenticationType").contains("OAUTH", true)) {
                    val client = token?.optJSONObject("request")?.optString("clientId").orEmpty()
                        .ifBlank { auth?.optJSONObject("lastAuthorizationResponse")?.optJSONObject("request")?.optString("clientId").orEmpty() }
                        .ifBlank { source.optString("clientIdOauthClientId", "") }
                    login.put("clientId", client).put("refresh", refresh)
                } else {
                    if (source.isNull("password") || source.getString("password").isEmpty()) return@mapNotNull null
                    login.put("password", source.getString("password"))
                }
                val smtp = read("$id.outgoingServerSettings")?.let(::JSONObject)
                if (smtp != null && smtp.optInt("port") == 465 && !smtp.isNull("password") &&
                    smtp.optString("connectionSecurity") == "SSL_TLS_REQUIRED") {
                    login.put("smtp", JSONObject().put("host", smtp.getString("host")).put("user", smtp.getString("username"))
                        .put("password", smtp.getString("password")).put("from", read("$id.email.0")))
                }
                login
            }
        }
    }
}
