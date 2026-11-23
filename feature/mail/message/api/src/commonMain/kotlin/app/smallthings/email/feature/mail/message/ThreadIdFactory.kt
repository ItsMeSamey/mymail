package app.smallthings.email.feature.mail.message

import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.architecture.model.BaseUuidIdentifierFactory

/**
 * Factory for creating [ThreadId] values.
 */
@OptIn(ExperimentalUuidApi::class)
object ThreadIdFactory : BaseUuidIdentifierFactory<ThreadId>(::ThreadId)
