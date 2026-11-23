package app.smallthings.email.feature.account.settings.impl.domain.usecase

import kotlinx.coroutines.sync.Mutex

/** Serializes profile read-modify-write operations, including avatar publication. */
internal object AccountProfileMutationLock {
    val mutex = Mutex()
}
