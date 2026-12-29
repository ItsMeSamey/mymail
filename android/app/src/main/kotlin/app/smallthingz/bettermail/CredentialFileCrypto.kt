package app.smallthingz.bettermail

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable v1 file. Header: ASCII BMCR1, 16-byte salt, 12-byte nonce, AES-GCM data. */
internal object CredentialFileCrypto {
    private val magic = "BMCR1".toByteArray(Charsets.US_ASCII)

    fun isEncrypted(input: java.io.InputStream): Boolean =
        magic.all { input.read() == it.toInt() }
    private const val iterations = 210_000
    private fun key(passphrase: String, salt: ByteArray): SecretKeySpec {
        require(passphrase.isNotEmpty())
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            chars.fill('\u0000')
            spec.clearPassword()
        }
    }
    fun encrypt(plain: ByteArray, passphrase: String): ByteArray {
        require(plain.size <= 256 * 1024)
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val header = magic + salt + nonce
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(header)
        return header + cipher.doFinal(plain)
    }
    fun decrypt(file: ByteArray, passphrase: String): ByteArray {
        require(file.size in 50..(256 * 1024 + 49) && file.copyOfRange(0, 5).contentEquals(magic))
        val header = file.copyOfRange(0, 33)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(passphrase, file.copyOfRange(5, 21)),
            GCMParameterSpec(128, file.copyOfRange(21, 33)))
        cipher.updateAAD(header)
        return cipher.doFinal(file, 33, file.size - 33)
    }
}
