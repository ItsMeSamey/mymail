package app.smallthings.email.compat.core.android.common.contact

import android.Manifest.permission.READ_CONTACTS
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import app.smallthings.email.compat.core.android.common.database.EmptyCursor
import app.smallthings.email.compat.core.android.common.database.getLongOrThrow
import app.smallthings.email.compat.core.android.common.database.getStringOrNull
import app.smallthings.email.core.common.cache.Cache
import app.smallthings.email.core.common.cache.ExpiringCache
import app.smallthings.email.core.common.cache.SynchronizedCache
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import kotlin.time.ExperimentalTime
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal val contactModule = module {
    single<Cache<EmailAddress, Contact?>>(named(CACHE_NAME)) {
        @OptIn(ExperimentalTime::class)
        SynchronizedCache(
            delegateCache = ExpiringCache(clock = get()),
        )
    }
    factory<ContactDataSource> {
        ContentResolverContactDataSource(
            contentResolver = get<Context>().contentResolver,
            contactPermissionResolver = get(),
        )
    }
    single<ContactRepository> {
        CachingContactRepository(
            cache = get(named(CACHE_NAME)),
            dataSource = get(),
        )
    }
    factory<ContactPermissionResolver> {
        AndroidContactPermissionResolver(context = get())
    }
}

internal const val CACHE_NAME = "ContactCache"

interface ContactDataSource {

    fun getContactFor(emailAddress: EmailAddress): Contact?

    fun hasContactFor(emailAddress: EmailAddress): Boolean
}

internal class ContentResolverContactDataSource(
    private val contentResolver: ContentResolver,
    private val contactPermissionResolver: ContactPermissionResolver,
) : ContactDataSource {

    override fun getContactFor(emailAddress: EmailAddress): Contact? {
        getCursorFor(emailAddress).use { cursor ->
            if (cursor.moveToFirst()) {
                val contactId = cursor.getLongOrThrow(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                val lookupKey = cursor.getStringOrNull(ContactsContract.Contacts.LOOKUP_KEY)
                val uri = ContactsContract.Contacts.getLookupUri(contactId, lookupKey)

                val name = cursor.getStringOrNull(ContactsContract.CommonDataKinds.Identity.DISPLAY_NAME)

                val photoUri = cursor.getStringOrNull(ContactsContract.CommonDataKinds.Photo.PHOTO_URI)
                    ?.let { photoUriString -> Uri.parse(photoUriString) }

                return Contact(
                    id = contactId,
                    name = name,
                    emailAddress = emailAddress,
                    uri = uri,
                    photoUri = photoUri,
                )
            } else {
                return null
            }
        }
    }

    override fun hasContactFor(emailAddress: EmailAddress): Boolean {
        getCursorFor(emailAddress).use { cursor ->
            return cursor.count > 0
        }
    }

    private fun getCursorFor(emailAddress: EmailAddress): Cursor {
        return if (contactPermissionResolver.hasContactPermission()) {
            val uri = Uri.withAppendedPath(
                ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI,
                Uri.encode(emailAddress.address),
            )

            try {
                contentResolver.query(
                    uri,
                    PROJECTION,
                    null,
                    null,
                    SORT_ORDER,
                ) ?: EmptyCursor()
            } catch (_: SecurityException) {
                // Permission can be revoked between the check and the provider call.
                EmptyCursor()
            }
        } else {
            EmptyCursor()
        }
    }

    private companion object {

        private const val SORT_ORDER = ContactsContract.Contacts.DISPLAY_NAME +
            ", " + ContactsContract.CommonDataKinds.Email._ID

        private val PROJECTION = arrayOf(
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Identity.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Photo.PHOTO_URI,
            ContactsContract.Contacts.LOOKUP_KEY,
        )
    }
}

interface ContactPermissionResolver {
    fun hasContactPermission(): Boolean
}

internal class AndroidContactPermissionResolver(private val context: Context) : ContactPermissionResolver {
    override fun hasContactPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, READ_CONTACTS) == PERMISSION_GRANTED
    }
}

interface ContactRepository {

    fun getContactFor(emailAddress: EmailAddress): Contact?

    fun hasContactFor(emailAddress: EmailAddress): Boolean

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
