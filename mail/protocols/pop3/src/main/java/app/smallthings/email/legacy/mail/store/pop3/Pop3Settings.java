package app.smallthings.email.legacy.mail.store.pop3;


import app.smallthings.email.legacy.mail.AuthType;
import app.smallthings.email.legacy.mail.ConnectionSecurity;


interface Pop3Settings {
    String getHost();

    int getPort();

    ConnectionSecurity getConnectionSecurity();

    AuthType getAuthType();

    String getUsername();

    String getPassword();

    String getClientCertificateAlias();
}
