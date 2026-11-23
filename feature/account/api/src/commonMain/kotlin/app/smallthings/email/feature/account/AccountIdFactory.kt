package app.smallthings.email.feature.account

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.BaseUuidIdentifierFactory

/**
 * Factory object for creating unique identifiers for [Account] instances.
 */
@OptIn(ExperimentalUuidApi::class)
object AccountIdFactory : BaseUuidIdentifierFactory<AccountId>(::AccountId)
