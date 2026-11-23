package app.smallthings.email.compat.feature.account.common.ui

import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode

/**
 * Interface for screens that can be used in different interaction modes.
 */
interface WithInteractionMode {
    val mode: InteractionMode
}
