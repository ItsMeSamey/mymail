package app.smallthings.email.legacy.mail

enum class AuthType(val isUsernameRequired: Boolean, val isPasswordRequired: Boolean) {
    /*
     * The names of these authentication types are saved as strings when
     * settings are exported and are also saved as part of the Server URI stored
     * in the account settings.
     *
     * PLAIN and CRAM_MD5 originally referred to specific SASL authentication
     * mechanisms. Their meaning has since been broadened to mean authentication
     * with unencrypted and encrypted passwords, respectively. Nonetheless,
     * their original names have been retained for backward compatibility with
     * user settings.
     */
    PLAIN(isUsernameRequired = true, isPasswordRequired = true),
    CRAM_MD5(isUsernameRequired = true, isPasswordRequired = true),
    EXTERNAL(isUsernameRequired = true, isPasswordRequired = false),

    /**
     * XOAUTH2 is an OAuth2.0 protocol designed/used by GMail.
     *
     * https://developers.google.com/gmail/xoauth2_protocol#the_sasl_xoauth2_mechanism
     */
    XOAUTH2(isUsernameRequired = true, isPasswordRequired = false),
    NONE(isUsernameRequired = false, isPasswordRequired = false),
}
