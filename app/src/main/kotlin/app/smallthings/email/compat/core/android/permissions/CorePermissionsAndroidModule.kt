package app.smallthings.email.compat.core.android.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import org.koin.core.module.Module
import org.koin.dsl.module

val corePermissionsAndroidModule: Module = module {
    factory<PermissionChecker> { AndroidPermissionChecker(context = get()) }
}

/**
 * Checks if a [Permission] has been granted to the app.
 */
class AndroidPermissionChecker(
    private val context: Context,
) : PermissionChecker {

    override fun checkPermission(permission: Permission): PermissionState {
        return when (permission) {
            Permission.Contacts -> {
                checkSelfPermission(Manifest.permission.READ_CONTACTS)
            }

            Permission.Notifications -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    PermissionState.GrantedImplicitly
                }
            }
        }
    }

    private fun checkSelfPermission(permission: String): PermissionState {
        return if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            PermissionState.Granted
        } else {
            PermissionState.Denied
        }
    }
}

/**
 * System permissions we ask for during onboarding.
 */
enum class Permission {
    Contacts,
    Notifications,
}

/**
 * Checks if a [Permission] has been granted to the app.
 */
interface PermissionChecker {
    fun checkPermission(permission: Permission): PermissionState
}

enum class PermissionState {
    /**
     * The permission is not a runtime permission in the Android version we're running on.
     */
    GrantedImplicitly,
    Granted,
    Denied,
}
