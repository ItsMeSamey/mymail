package app.smallthings.email.legacy.mail.ssl

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import app.smallthings.email.legacy.logging.Log
import org.apache.commons.io.output.CloseShieldOutputStream

private const val KEY_STORE_FILE_NAME = "KeyStore_v1.bks"
private val PASSWORD = charArrayOf()

private const val TAG = "LocalKeyStore"

class LocalKeyStore internal constructor(
    directoryProvider: KeyStoreDirectoryProvider,
    private val serialize: (KeyStore, OutputStream) -> Unit,
) {
    constructor(directoryProvider: KeyStoreDirectoryProvider) : this(directoryProvider, { store, output ->
        store.store(output, PASSWORD)
    })

    private val keyStoreFile: File by lazy { File(directoryProvider.getDirectory(), KEY_STORE_FILE_NAME) }
    private var cachedStore: KeyStore? = null

    private fun readStore(): KeyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        val file = keyStoreFile
        if (!file.exists() || (file.isFile && file.length() == 0L)) {
            load(null, PASSWORD)
        } else {
            file.inputStream().use { load(it, PASSWORD) }
        }
    }

    private fun currentStore(): KeyStore? = cachedStore ?: try {
        readStore().also { cachedStore = it }
    } catch (e: GeneralSecurityException) {
        Log.e(TAG, e, "Failed to initialize local key store")
        null
    } catch (e: IOException) {
        Log.e(TAG, e, "Failed to read local key store")
        null
    }

    @Synchronized
    @Throws(CertificateException::class)
    fun addCertificate(host: String, port: Int, certificate: X509Certificate?) {
        updateStore { setCertificateEntry(getCertKey(host, port), certificate) }
    }

    private fun updateStore(change: KeyStore.() -> Unit) {
        try {
            val candidate = readStore().apply(change)
            val file = keyStoreFile
            val temporary = File.createTempFile("KeyStore_v1_", ".tmp", file.parentFile)
            try {
                FileOutputStream(temporary).use { output ->
                    // Some providers close their output. Keep the descriptor open through sync.
                    serialize(candidate, CloseShieldOutputStream.wrap(output))
                    output.fd.sync()
                }
                Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                cachedStore = candidate
            } finally {
                if (temporary.exists() && !temporary.delete()) {
                    Log.w(TAG, "Failed to remove a temporary key store file")
                }
            }
        } catch (e: GeneralSecurityException) {
            throw CertificateException("Unable to update local key store", e)
        } catch (e: IOException) {
            throw CertificateException("Unable to write local key store", e)
        }
    }

    @Synchronized
    fun isValidCertificate(certificate: Certificate, host: String, port: Int): Boolean {
        val keyStore = currentStore() ?: return false

        return try {
            val storedCert = keyStore.getCertificate(getCertKey(host, port))
            if (storedCert == null) {
                Log.v(TAG, "Couldn't find a stored certificate for %s:%d", host, port)
                false
            } else if (storedCert != certificate) {
                Log.v(
                    TAG,
                    "Stored certificate for %s:%d doesn't match.\nExpected:\n%s\nActual:\n%s",
                    host,
                    port,
                    storedCert,
                    certificate,
                )
                false
            } else {
                Log.v(TAG, "Stored certificate for %s:%d matches the server certificate", host, port)
                true
            }
        } catch (e: KeyStoreException) {
            Log.w(TAG, e, "Error reading from KeyStore")
            false
        }
    }

    @Synchronized
    fun deleteCertificate(oldHost: String, oldPort: Int) {
        try {
            updateStore { deleteEntry(getCertKey(oldHost, oldPort)) }
        } catch (e: CertificateException) {
            Log.e(TAG, e, "Error updating the local key store file")
        }
    }

    private fun getCertKey(host: String, port: Int): String {
        return "$host:$port"
    }
}
