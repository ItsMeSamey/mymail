package app.smallthings.email.legacy.controller;

import java.io.Serializable;
import java.util.Objects;

import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.legacy.mail.AuthType;
import app.smallthings.email.legacy.mail.ServerSettings;

/** Non-secret identifiers of the remote mailbox selected when a destructive action was confirmed. */
public final class IncomingMailboxScope implements Serializable {
    private static final long serialVersionUID = 1L;
    // Preserve unrecognized JSON when a held command is rewritten for review.
    transient String unrecognizedJson;
    public final int version;
    public final String protocol;
    public final String host;
    public final int port;
    public final String security;
    public final String authentication;
    public final String username;
    public final String certificateAlias;
    public final boolean autoDetectNamespace;
    public final String pathPrefix;
    public final String folderDelimiter;

    // Restoration alone can represent held evidence. Its version must never match a live account.
    IncomingMailboxScope(String held, String protocol, String host, int port, String security, String authentication,
            String username, String alias, boolean autoDetect, String prefix, String delimiter) {
        unrecognizedJson = held;
        version = held == null ? 1 : 0;
        this.protocol = protocol;
        this.host = host;
        this.port = port;
        this.security = security;
        this.authentication = authentication;
        this.username = username;
        certificateAlias = alias;
        autoDetectNamespace = autoDetect;
        pathPrefix = prefix;
        folderDelimiter = delimiter;
    }

    public IncomingMailboxScope(LegacyAccount account) {
        ServerSettings settings = account.getIncomingServerSettings();
        version = 1;
        protocol = settings.type;
        host = settings.host;
        port = settings.port;
        security = settings.connectionSecurity.name();
        authentication = settings.authenticationType.name();
        username = settings.username;
        certificateAlias = settings.authenticationType == AuthType.EXTERNAL ? settings.clientCertificateAlias : null;
        String autoDetect = settings.getExtra().get("autoDetectNamespace");
        autoDetectNamespace = autoDetect == null || Boolean.parseBoolean(autoDetect);
        pathPrefix = settings.getExtra().get("pathPrefix");
        folderDelimiter = account.getFolderPathDelimiter();
    }

    public static boolean isUnreadableEmptyTarget(long folderId, String serverId, IncomingMailboxScope scope) {
        return scope == null ? folderId != 0L || serverId != null : scope.unrecognizedJson != null;
    }

    public boolean matches(LegacyAccount account) {
        IncomingMailboxScope current = new IncomingMailboxScope(account);
        return version == current.version && port == current.port && autoDetectNamespace == current.autoDetectNamespace
                && Objects.equals(protocol, current.protocol) && Objects.equals(host, current.host)
                && Objects.equals(security, current.security) && Objects.equals(authentication, current.authentication)
                && Objects.equals(username, current.username) && Objects.equals(certificateAlias, current.certificateAlias)
                && Objects.equals(pathPrefix, current.pathPrefix) && Objects.equals(folderDelimiter, current.folderDelimiter);
    }
}
