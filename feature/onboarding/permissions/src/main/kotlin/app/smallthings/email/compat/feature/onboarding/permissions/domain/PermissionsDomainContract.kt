package app.smallthings.email.compat.feature.onboarding.permissions.domain

import app.smallthings.email.compat.core.android.permissions.Permission
import app.smallthings.email.compat.core.android.permissions.PermissionState

interface PermissionsDomainContract {

    interface UseCase {

        fun interface CheckPermission {
            operator fun invoke(permission: Permission): PermissionState
        }
    }
}
