package app.smallthings.email.legacy.mail.oauth

interface AuthStateStorage {
    fun getAuthorizationState(): String?
    fun updateAuthorizationState(authorizationState: String?)

    /** Do not let an older token refresh overwrite a newer authorization. */
    fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean =
        synchronized(this) {
            if (getAuthorizationState() != expected) {
                false
            } else {
                updateAuthorizationState(authorizationState)
                true
            }
        }
}
