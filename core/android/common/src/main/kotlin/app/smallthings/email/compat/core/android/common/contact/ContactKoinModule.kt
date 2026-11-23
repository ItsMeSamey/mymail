package app.smallthings.email.compat.core.android.common.contact

import android.content.Context
import kotlin.time.ExperimentalTime
import app.smallthings.email.core.common.cache.Cache
import app.smallthings.email.core.common.cache.ExpiringCache
import app.smallthings.email.core.common.cache.SynchronizedCache
import app.smallthings.email.core.common.mail.EmailAddress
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
    factory<ContactRepository> {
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
