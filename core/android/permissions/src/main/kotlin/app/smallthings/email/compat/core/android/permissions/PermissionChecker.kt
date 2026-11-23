package app.smallthings.email.compat.core.android.permissions

/**
 * Checks if a [Permission] has been granted to the app.
 */
interface PermissionChecker {
    fun checkPermission(permission: Permission): PermissionState
}
