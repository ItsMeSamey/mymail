package app.smallthings.email.compat.feature.account.oauth.data

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import net.openid.appauth.AuthState
import app.smallthings.email.legacy.logging.Log
import org.json.JSONException

private const val TAG = "AuthStateExtension"

fun AuthState.toAuthorizationState(): AuthorizationState {
    return try {
        AuthorizationState(value = jsonSerializeString())
    } catch (e: JSONException) {
        Log.e(TAG, e, "Error serializing AuthorizationState")
        AuthorizationState()
    }
}

fun AuthorizationState.toAuthState(): AuthState {
    return try {
        value?.let { AuthState.jsonDeserialize(it) } ?: AuthState()
    } catch (e: JSONException) {
        Log.e(TAG, e, "Error deserializing AuthorizationState")
        AuthState()
    }
}
