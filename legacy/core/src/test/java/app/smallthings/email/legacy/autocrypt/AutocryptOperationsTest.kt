package app.smallthings.email.legacy.autocrypt

import android.content.Intent
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openintents.openpgp.AutocryptPeerUpdate
import org.openintents.openpgp.util.OpenPgpApi

@Suppress("DEPRECATION")
class AutocryptOperationsTest : RobolectricTest() {
    private val operations = AutocryptOperations.getInstance()
    private val received = Date(1720000000000)
    private val peer = "sender@example.invalid"

    @Test
    fun missingFromLeavesPeerMetadataOutOfCryptoIntent() {
        val message = messageWithAutocryptHeader().apply {
            internalDate = received
            setHeader("Sender", peer)
        }
        val intent = Intent(OpenPgpApi.ACTION_DECRYPT_VERIFY)

        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        assertFalse(intent.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
    }

    @Test
    fun ambiguousFromLeavesPeerMetadataOutOfCryptoIntent() {
        val message = messageWithAutocryptHeader().apply {
            internalDate = received
            setHeader("From", "$peer, other@example.invalid")
        }
        val intent = Intent()

        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        assertFalse(intent.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
    }

    @Test
    fun missingSentDateUsesKnownReceivedDateAndMissingBothSkipsUpdate() {
        val message = messageWithAutocryptHeader().apply { setFrom(Address(peer)) }
        val noDates = Intent()
        assertFalse(operations.addAutocryptPeerUpdateToIntentIfPresent(message, noDates))
        assertFalse(noDates.hasExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))

        message.internalDate = received
        val intent = Intent()
        assertTrue(operations.addAutocryptPeerUpdateToIntentIfPresent(message, intent))
        val update = requireNotNull(intent.getParcelableExtra<AutocryptPeerUpdate>(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_UPDATE))
        assertEquals(received, update.effectiveDate)
        assertEquals(peer, intent.getStringExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_ID))
    }

    @Test
    fun gossipWithMissingSentDateStillExcludesEveryCaseVariantOfDeliveredAddress() {
        val message = MimeMessage.create().apply {
            internalDate = received
            setHeader("To", "self@example.invalid, other@example.invalid")
            setHeader("Cc", "SELF@example.invalid")
            setHeader("Delivered-To", "Self@example.invalid")
        }
        val decrypted = MimeBodyPart().apply {
            addHeader("Autocrypt-Gossip", "addr=self@example.invalid; keydata=AQID")
            addHeader("Autocrypt-Gossip", "addr=other@example.invalid; keydata=BAUG")
        }
        val intent = Intent()
        assertTrue(operations.addAutocryptGossipUpdateToIntentIfPresent(message, decrypted, intent))
        val updates = requireNotNull(intent.getBundleExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_GOSSIP_UPDATES))
        assertEquals(setOf("other@example.invalid"), updates.keySet())
        assertEquals(received, updates.getParcelable<AutocryptPeerUpdate>("other@example.invalid")?.effectiveDate)
    }

    private fun messageWithAutocryptHeader() = MimeMessage.create().apply {
        setHeader("Autocrypt", "addr=$peer; keydata=AQID")
    }
}
