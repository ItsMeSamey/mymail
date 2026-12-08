package app.smallthings.email.compat.feature.account.oauth.ui

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.prop
import org.junit.Test

class AccountOAuthStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).all {
            prop(State::hostname).isEqualTo("")
            prop(State::emailAddress).isEqualTo("")
            prop(State::perAccountPresetKey).isEqualTo("")
            prop(State::customOauthClientId).isEqualTo(null)
            prop(State::customOauthRedirectUri).isEqualTo(null)
            prop(State::isGoogleSignIn).isEqualTo(false)
            prop(State::error).isEqualTo(null)
            prop(State::isLoading).isEqualTo(false)
        }
    }
}
