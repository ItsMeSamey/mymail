package app.smallthings.email.compat.core.android.common.contact

class TestContactPermissionResolver(hasPermission: Boolean) : ContactPermissionResolver {
    var hasContactPermission = hasPermission

    override fun hasContactPermission(): Boolean {
        return hasContactPermission
    }
}
