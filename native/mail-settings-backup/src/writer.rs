//! UTF-8 `.k9s` container serialization, compatible with SettingsExporter.
//! This layer serializes the supplied model without selecting accounts, reading
//! storage, converting values, or deciding whether credentials may be exported.
//! The export owner must remove secrets before calling it for a public export.
use crate::model::{Account, Contents, Server, SettingsMap};

pub const FILE_EXTENSION: &str = "k9s";
pub const FILE_FORMAT_VERSION: i32 = 1;

/// Intentionally contains no input text, keys, addresses, or credentials.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WriteError {
    InvalidXmlCharacter,
}

impl std::fmt::Display for WriteError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("settings contain a character forbidden in XML 1.0")
    }
}
impl std::error::Error for WriteError {}

/// Produces a complete document or an error; never exposes a partial document.
/// Unknown map keys and optional empty containers are preserved where the wire
/// format has a container (folder settings are direct children, so absent and
/// empty both produce no children). Map ordering is deterministic; account,
/// identity, and folder ordering is the caller's ordering.
pub fn serialize(contents: &Contents) -> Result<String, WriteError> {
    let mut out = Writer(String::from("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"));
    out.0.push_str("<k9settings version=\"");
    out.0.push_str(&contents.content_version.to_string());
    out.0.push_str("\" format=\"");
    out.0.push_str(&FILE_FORMAT_VERSION.to_string());
    out.0.push_str("\">");
    out.optional_map("global", contents.global_settings.as_ref())?;
    out.start("accounts");
    for account in &contents.accounts { out.account(account)?; }
    out.end("accounts");
    out.end("k9settings");
    Ok(out.0)
}

struct Writer(String);
impl Writer {
    fn start(&mut self, tag: &str) { self.0.push('<'); self.0.push_str(tag); self.0.push('>'); }
    fn end(&mut self, tag: &str) { self.0.push_str("</"); self.0.push_str(tag); self.0.push('>'); }
    fn attribute(&mut self, key: &str, value: &str) -> Result<(), WriteError> {
        self.0.push(' ');
        self.0.push_str(key);
        self.0.push_str("=\"");
        self.escape(value, true)?;
        self.0.push('"');
        Ok(())
    }
    fn escape(&mut self, value: &str, attribute: bool) -> Result<(), WriteError> {
        for ch in value.chars() {
            match ch {
                '&' => self.0.push_str("&amp;"),
                '<' => self.0.push_str("&lt;"),
                '>' => self.0.push_str("&gt;"),
                '"' if attribute => self.0.push_str("&quot;"),
                // References avoid XML line-ending and attribute-space normalization.
                '\r' => self.0.push_str("&#13;"),
                '\n' if attribute => self.0.push_str("&#10;"),
                '\t' if attribute => self.0.push_str("&#9;"),
                '\t' | '\n' | '\u{20}'..='\u{d7ff}' |
                '\u{e000}'..='\u{fffd}' | '\u{10000}'..='\u{10ffff}' => self.0.push(ch),
                _ => return Err(WriteError::InvalidXmlCharacter),
            }
        }
        Ok(())
    }
    fn element(&mut self, tag: &str, value: Option<&str>) -> Result<(), WriteError> {
        if let Some(value) = value {
            self.start(tag);
            self.escape(value, false)?;
            self.end(tag);
        }
        Ok(())
    }
    fn map(&mut self, settings: &SettingsMap) -> Result<(), WriteError> {
        for (key, value) in settings {
            self.0.push_str("<value");
            self.attribute("key", key)?;
            self.0.push('>');
            self.escape(value, false)?;
            self.end("value");
        }
        Ok(())
    }
    fn optional_map(&mut self, tag: &str, settings: Option<&SettingsMap>) -> Result<(), WriteError> {
        if let Some(settings) = settings {
            self.start(tag);
            self.map(settings)?;
            self.end(tag);
        }
        Ok(())
    }
    fn server(&mut self, tag: &str, server: Option<&Server>) -> Result<(), WriteError> {
        if let Some(server) = server {
            self.0.push('<'); self.0.push_str(tag);
            if let Some(value) = &server.server_type { self.attribute("type", value)?; }
            self.0.push('>');
            self.element("host", server.host.as_deref())?;
            self.element("port", server.port.as_deref())?;
            self.element("connection-security", server.connection_security.as_deref())?;
            self.element("authentication-type", server.authentication_type.as_deref())?;
            self.element("username", server.username.as_deref())?;
            self.element("client-cert-alias", server.client_certificate_alias.as_deref())?;
            self.element("password", server.password.as_deref())?;
            self.optional_map("extra", server.extras.as_ref())?;
            self.end(tag);
        }
        Ok(())
    }
    fn account(&mut self, account: &Account) -> Result<(), WriteError> {
        self.0.push_str("<account");
        self.attribute("uuid", &account.uuid)?;
        self.0.push('>');
        self.element("name", account.name.as_deref())?;
        self.server("incoming-server", account.incoming.as_ref())?;
        self.server("outgoing-server", account.outgoing.as_ref())?;
        self.optional_map("settings", account.settings.as_ref())?;
        self.element("avatar-image", account.avatar_image.as_deref())?;
        if let Some(identities) = &account.identities {
            self.start("identities");
            for identity in identities {
                self.start("identity");
                self.element("name", identity.name.as_deref())?;
                self.element("email", identity.email.as_deref())?;
                self.element("description", identity.description.as_deref())?;
                self.optional_map("settings", identity.settings.as_ref())?;
                self.end("identity");
            }
            self.end("identities");
        }
        if let Some(folders) = &account.folders {
            self.start("folders");
            for folder in folders {
                self.0.push_str("<folder");
                if let Some(name) = &folder.name { self.attribute("name", name)?; }
                self.0.push('>');
                // Folder values are direct children, unlike identity/account settings.
                if let Some(settings) = &folder.settings { self.map(settings)?; }
                self.end("folder");
            }
            self.end("folders");
        }
        self.end("account");
        Ok(())
    }
}
