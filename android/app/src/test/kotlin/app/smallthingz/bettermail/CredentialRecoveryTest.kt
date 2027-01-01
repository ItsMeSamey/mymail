package app.smallthingz.bettermail

import org.junit.Assert.*
import org.junit.Test

class CredentialRecoveryTest {
    @Test fun encryptedRoundTripAndChallengeBinding() {
        val keys = CredentialRecovery.keys()
        val challenge = CredentialRecovery.challenge()
        val plain = ByteArray(256 * 1024) { (it % 233).toByte() }
        val sealed = CredentialRecovery.seal(plain, CredentialRecovery.decode(keys.public.encoded), challenge)
        assertArrayEquals(plain, CredentialRecovery.open(sealed, keys.private, challenge))
        assertThrows(Exception::class.java) { CredentialRecovery.open(sealed, keys.private, CredentialRecovery.challenge()) }
        assertThrows(Exception::class.java) { CredentialRecovery.open(sealed, CredentialRecovery.keys().private, challenge) }
        assertThrows(Exception::class.java) { CredentialRecovery.seal(ByteArray(256 * 1024 + 1), keys.public, challenge) }
    }
}
