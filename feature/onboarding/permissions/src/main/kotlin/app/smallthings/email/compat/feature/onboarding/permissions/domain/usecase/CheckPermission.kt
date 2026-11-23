package app.smallthings.email.compat.feature.onboarding.permissions.domain.usecase

import app.smallthings.email.compat.core.android.permissions.Permission
import app.smallthings.email.compat.core.android.permissions.PermissionChecker
import app.smallthings.email.compat.core.android.permissions.PermissionState
import app.smallthings.email.compat.feature.onboarding.permissions.domain.PermissionsDomainContract.UseCase

/**
 * Checks if a [Permission] has been granted to the app.
 */
class CheckPermission(
    private val permissionChecker: PermissionChecker,
) : UseCase.CheckPermission {

    override fun invoke(permission: Permission): PermissionState {
        return permissionChecker.checkPermission(permission)
    }
}
