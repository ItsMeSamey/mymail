package app.smallthings.email.compat.core.android.common.contact

import android.net.Uri
import app.smallthings.email.core.common.cache.Cache
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrNull

interface ContactRepository {

    fun getContactFor(emailAddress: EmailAddress): Contact?

    fun hasContactFor(emailAddress: EmailAddress): Boolean

    fun hasAnyContactFor(emailAddresses: List<EmailAddress>): Boolean

    fun getPhotoUri(emailAddress: String): Uri?
}

interface CachingRepository {
    fun clearCache()
}

internal class CachingContactRepository(
    private val cache: Cache<EmailAddress, Contact?>,
    private val dataSource: ContactDataSource,
) : ContactRepository, CachingRepository {

    private var generation = 0L

    override fun getContactFor(emailAddress: EmailAddress): Contact? {
        val lookupGeneration = synchronized(cache) {
            if (cache.hasKey(emailAddress)) return cache[emailAddress]
            generation
        }

        return dataSource.getContactFor(emailAddress).also { contact ->
            synchronized(cache) {
                if (lookupGeneration == generation) cache[emailAddress] = contact
            }
        }
    }

    override fun hasContactFor(emailAddress: EmailAddress): Boolean {
        synchronized(cache) {
            if (cache.hasKey(emailAddress)) return cache[emailAddress] != null
        }

        return dataSource.hasContactFor(emailAddress)
    }

    override fun hasAnyContactFor(emailAddresses: List<EmailAddress>): Boolean =
        emailAddresses.any { emailAddress -> hasContactFor(emailAddress) }

    override fun getPhotoUri(emailAddress: String): Uri? {
        return emailAddress.toEmailAddressOrNull()?.let { emailAddress ->
            getContactFor(emailAddress)?.photoUri
        }
    }

    override fun clearCache() {
        synchronized(cache) {
            generation++
            cache.clear()
        }
    }
}
