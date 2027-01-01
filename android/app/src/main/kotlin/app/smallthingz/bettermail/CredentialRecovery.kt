package app.smallthingz.bettermail

import android.content.Context
import android.content.pm.PackageManager
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Exceptional local package-identity recovery. No persistent key, file, or network. */
internal object CredentialRecovery {
    const val OLD = "app.smallthingz.bettermail"
    const val NEW = "app.itsmesamey.mymail"
    const val PERMISSION = "app.smallthingz.bettermail.permission.RECOVER_CREDENTIALS_V1"
    const val LIMIT = 256 * 1024
    const val SESSION_MS = 120_000L
    private const val SIGNER = "3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe"
    private val random = SecureRandom()
    fun challenge() = ByteArray(32).also(random::nextBytes)
    fun keys() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    fun trusted(context: Context, name: String): Boolean = try {
        val pm = context.packageManager
        val info = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
        val uid = checkNotNull(info.applicationInfo).uid
        val signers = checkNotNull(info.signingInfo).apkContentsSigners
        pm.getPackagesForUid(uid)?.toList() == listOf(name) && signers.size == 1 &&
            MessageDigest.getInstance("SHA-256").digest(signers.single().toByteArray())
                .joinToString("") { "%02x".format(it) } == SIGNER
    } catch (_: Exception) { false }
    data class Sealed(val key: ByteArray, val nonce: ByteArray, val content: ByteArray)
    private fun rsa(mode: Int, key: java.security.Key) =
        Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
            init(mode, key, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        }
    private fun gcm(mode: Int, secret: ByteArray, nonce: ByteArray, challenge: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            require(challenge.size == 32 && nonce.size == 12 && secret.size == 32)
            init(mode, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(challenge)
        }
    fun decode(public: ByteArray): PublicKey {
        require(public.size in 1..512)
        return (KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(public)) as RSAPublicKey)
            .also { require(it.modulus.bitLength() == 2048 && it.publicExponent.toInt() == 65537 && it.publicExponent.bitLength() == 17) }
    }
    fun seal(bytes: ByteArray, public: PublicKey, challenge: ByteArray): Sealed {
        require(bytes.size in 1..LIMIT)
        val secret = ByteArray(32).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        return try { Sealed(rsa(Cipher.ENCRYPT_MODE, public).doFinal(secret), nonce,
            gcm(Cipher.ENCRYPT_MODE, secret, nonce, challenge).doFinal(bytes)) }
        finally { secret.fill(0) }
    }
    fun open(sealed: Sealed, private: PrivateKey, challenge: ByteArray): ByteArray {
        require(sealed.key.size == 256 && sealed.content.size in 17..(LIMIT + 16))
        val secret = rsa(Cipher.DECRYPT_MODE, private).doFinal(sealed.key)
        return try { gcm(Cipher.DECRYPT_MODE, secret, sealed.nonce, challenge).doFinal(sealed.content) }
        finally { secret.fill(0) }
    }
    /** A new package may only rotate an unreadable local vault after the
     * separately confirmed exact local receipt and full authenticated input
     * have both been verified. The old owner remains untouched. */
    fun restoreUnreadable(bytes: ByteArray, vault: Credentials, expected: VaultReceipt,
                          stillLive: () -> Unit): CredentialSnapshot.Companion.Recovery {
        val readable = vault.readableAccountsForRecovery()
        val recovered = credentialImportStage(CredentialImportStage.FORMAT) {
            CredentialSnapshot.recoverAbsent(bytes, readable)
        }
        if (recovered.added + recovered.same + recovered.conflicts == 0)
            throw CredentialImportFailure(CredentialImportStage.FORMAT)
        stillLive()
        vault.recover(expected, recovered.accounts, stillLive)
        return recovered
    }

}
