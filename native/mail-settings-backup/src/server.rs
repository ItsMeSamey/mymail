//! Pure imported-server validation and versioned compatibility transformations.
//! Credentials and unknown extras stay opaque; this module performs no network or account work.
use crate::model::{Server, SettingsMap};

pub const HOST: &str = "host";
pub const PORT: &str = "port";
pub const CONNECTION_SECURITY: &str = "connectionSecurity";
pub const AUTHENTICATION_TYPE: &str = "authenticationType";
pub const USERNAME: &str = "username";
pub const PASSWORD: &str = "password";
pub const CLIENT_CERTIFICATE_ALIAS: &str = "clientCertificateAlias";

pub const SECURITY_LEGACY: &[&str] = &[
    "NONE", "STARTTLS_OPTIONAL", "STARTTLS_REQUIRED", "SSL_TLS_OPTIONAL", "SSL_TLS_REQUIRED",
];
pub const SECURITY_CURRENT: &[&str] = &["NONE", "STARTTLS_REQUIRED", "SSL_TLS_REQUIRED"];
pub const AUTH_LEGACY: &[&str] = &["PLAIN", "CRAM_MD5", "EXTERNAL", "XOAUTH2", "AUTOMATIC", "LOGIN"];
pub const AUTH_94: &[&str] = &["PLAIN", "CRAM_MD5", "EXTERNAL", "XOAUTH2"];
pub const AUTH_CURRENT: &[&str] = &["PLAIN", "CRAM_MD5", "EXTERNAL", "XOAUTH2", "NONE"];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Error { MissingType, MissingAuthenticationType, MissingConnectionSecurity, UnsupportedExportType }

impl std::fmt::Display for Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::MissingType => "Missing server type",
            Self::MissingAuthenticationType => "Missing 'authenticationType' value",
            Self::MissingConnectionSecurity => "Missing 'connectionSecurity' value",
            Self::UnsupportedExportType => "Unsupported server type",
        })
    }
}
impl std::error::Error for Error {}

/// No Debug implementation: this value can carry passwords and account identities.
#[derive(Clone, PartialEq, Eq)]
pub struct ValidatedServer {
    pub server_type: String,
    pub host: Option<String>,
    pub port: i32,
    pub connection_security: String,
    pub authentication_type: String,
    pub username: String,
    pub password: Option<String>,
    pub client_certificate_alias: Option<String>,
    pub extras: SettingsMap,
}

pub fn to_server_settings_type(export_type: &str) -> String { export_type.to_lowercase() }

pub fn from_server_settings_type(server_type: &str) -> Result<&'static str, Error> {
    match server_type { "imap" => Ok("IMAP"), "pop3" => Ok("POP3"), "smtp" => Ok("SMTP"), _ => Err(Error::UnsupportedExportType) }
}

/// Matches legacy validation defaults, including absent host and invalid port (-1).
/// This validates the backup schema, not readiness to connect to the server.
pub fn validate(content_version: i32, server: &Server) -> Result<ValidatedServer, Error> {
    if content_version < 1 { return Err(Error::MissingAuthenticationType); }
    let authentication_values = if content_version < 94 { AUTH_LEGACY }
        else if content_version < 95 { AUTH_94 } else { AUTH_CURRENT };
    let authentication_type = server.authentication_type.as_deref()
        .filter(|value| authentication_values.contains(value))
        .ok_or(Error::MissingAuthenticationType)?;
    let security_values = if content_version < 92 { SECURITY_LEGACY } else { SECURITY_CURRENT };
    let connection_security = server.connection_security.as_deref()
        .filter(|value| security_values.contains(value));
    let connection_security = if content_version < 92 {
        connection_security.unwrap_or("SSL_TLS_REQUIRED")
    } else { connection_security.ok_or(Error::MissingConnectionSecurity)? };
    let port = server.port.as_deref().and_then(|value| value.parse::<i32>().ok())
        .filter(|value| (1..=65535).contains(value)).unwrap_or(-1);
    Ok(ValidatedServer {
        server_type: to_server_settings_type(server.server_type.as_deref().ok_or(Error::MissingType)?),
        host: server.host.clone(), port, connection_security: connection_security.into(),
        authentication_type: authentication_type.into(), username: server.username.clone().unwrap_or_default(),
        password: server.password.clone(), client_certificate_alias: server.client_certificate_alias.clone(),
        extras: server.extras.clone().unwrap_or_default(),
    })
}

/// Ordered transforms apply only when crossing their content-version boundary.
/// A same-version or backwards request is unchanged, matching the source upgrader.
pub fn upgrade(target_version: i32, content_version: i32, server: &ValidatedServer) -> ValidatedServer {
    let mut result = server.clone();
    if content_version < 92 && target_version >= 92 {
        result.connection_security = match result.connection_security.as_str() {
            "NONE" => "NONE", "STARTTLS_OPTIONAL" | "STARTTLS_REQUIRED" => "STARTTLS_REQUIRED",
            _ => "SSL_TLS_REQUIRED",
        }.into();
    }
    if content_version < 94 && target_version >= 94 {
        let secure = matches!(result.connection_security.as_str(), "STARTTLS_REQUIRED" | "SSL_TLS_REQUIRED");
        match result.authentication_type.as_str() {
            "AUTOMATIC" => result.authentication_type = if secure { "PLAIN" } else { "CRAM_MD5" }.into(),
            "LOGIN" => result.authentication_type = "PLAIN".into(),
            _ => {},
        }
    }
    if content_version < 95 && target_version >= 95 && result.username.is_empty() {
        result.authentication_type = "NONE".into();
        result.password = None;
    }
    result
}

impl ValidatedServer {
    /// String-map view of non-null validated values. Null fields are omitted, never encoded as "null".
    pub fn settings_map(&self) -> SettingsMap {
        let mut result = SettingsMap::new();
        for (key, value) in [(HOST, self.host.as_deref()), (PASSWORD, self.password.as_deref()),
            (CLIENT_CERTIFICATE_ALIAS, self.client_certificate_alias.as_deref())] {
            if let Some(value) = value { result.insert(key.into(), value.into()); }
        }
        result.insert(PORT.into(), self.port.to_string());
        result.insert(CONNECTION_SECURITY.into(), self.connection_security.clone());
        result.insert(AUTHENTICATION_TYPE.into(), self.authentication_type.clone());
        result.insert(USERNAME.into(), self.username.clone());
        result
    }

    /// Export form; preserves credentials as supplied to validation or transformed by the upgrader.
    pub fn to_model(&self) -> Result<Server, Error> {
        Ok(Server {
            server_type: Some(from_server_settings_type(&self.server_type)?.into()),
            host: self.host.clone(), port: Some(self.port.to_string()),
            connection_security: Some(self.connection_security.clone()),
            authentication_type: Some(self.authentication_type.clone()), username: Some(self.username.clone()),
            password: self.password.clone(), client_certificate_alias: self.client_certificate_alias.clone(),
            extras: Some(self.extras.clone()),
        })
    }

    /// ImportedServerSettings excludes imported OAuth secrets at the runtime conversion boundary.
    /// Other credentials remain opaque. Validation/export alone never rewrites them.
    pub fn for_runtime(&self) -> Self {
        let mut result = self.clone();
        if result.authentication_type == "XOAUTH2" { result.password = Some(String::new()); }
        result
    }
}
