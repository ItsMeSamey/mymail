package app.smallthings.email.legacy.helper

import app.smallthings.email.legacy.mail.Address

/**
 * Helper class to access the contacts stored on the device.
 */
class Contacts {
    /**
     * Mark contacts with the provided email addresses as contacted.
     */
    fun markAsContacted(addresses: Array<Address?>?) {
        // TODO: Keep track of this information in a local database. Then use this information when sorting contacts for
        // auto-completion.
    }
}
