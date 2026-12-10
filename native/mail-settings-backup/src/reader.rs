//! Compatible `.k9s` XML decoding. Values remain opaque; errors never retain input.
use crate::model::{Account, Contents, Folder, Identity, Server, SettingsMap};
use roxmltree::{Document, Node};
use std::collections::BTreeSet;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ReadError {
    InvalidXml,
    MissingRoot,
    MissingFormat,
    InvalidFormat,
    UnsupportedFormat,
    MissingVersion,
    InvalidVersion,
    MissingSettingKey,
}
impl std::fmt::Display for ReadError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::InvalidXml => "Invalid settings XML",
            Self::MissingRoot => "Missing settings root",
            Self::MissingFormat => "Missing settings format",
            Self::InvalidFormat => "Invalid settings format",
            Self::UnsupportedFormat => "Unsupported settings format",
            Self::MissingVersion => "Missing settings version",
            Self::InvalidVersion => "Invalid settings version",
            Self::MissingSettingKey => "Missing setting key",
        })
    }
}
impl std::error::Error for ReadError {}

pub fn parse(xml: &str) -> Result<Contents, ReadError> {
    // Default parsing rejects DTDs; no external entity or filesystem access is used.
    let document = Document::parse(xml).map_err(|_| ReadError::InvalidXml)?;
    let root = document.root_element();
    if root.tag_name().name() != "k9settings" { return Err(ReadError::MissingRoot); }
    let format = root.attribute("format").ok_or(ReadError::MissingFormat)?
        .parse::<i32>().map_err(|_| ReadError::InvalidFormat)?;
    if format != 1 { return Err(ReadError::UnsupportedFormat); }
    let content_version = root.attribute("version").ok_or(ReadError::MissingVersion)?
        .parse::<i32>().map_err(|_| ReadError::InvalidVersion)?;
    if content_version <= 0 { return Err(ReadError::InvalidVersion); }
    let mut result = Contents { content_version, ..Contents::default() };
    let mut accounts_seen = false;
    for child in root.children().filter(Node::is_element) {
        match child.tag_name().name() {
            "global" if result.global_settings.is_none() => {
                result.global_settings = settings(child)?;
            }
            "accounts" if !accounts_seen => {
                accounts_seen = true;
                let mut uuids = BTreeSet::new();
                for node in child.children().filter(|node| node.is_element() && node.tag_name().name() == "account") {
                    if let Some(account) = account(node)? {
                        if uuids.insert(account.uuid.clone()) { result.accounts.push(account); }
                    }
                }
            }
            _ => {},
        }
    }
    Ok(result)
}

fn settings(node: Node<'_, '_>) -> Result<Option<SettingsMap>, ReadError> {
    let mut values = SettingsMap::new();
    for child in node.children().filter(|child| child.is_element() && child.tag_name().name() == "value") {
        let key = child.attribute("key").ok_or(ReadError::MissingSettingKey)?;
        values.entry(key.to_owned()).or_insert_with(|| text(child));
    }
    Ok((!values.is_empty()).then_some(values))
}

// UUID.fromString accepts shortened hex groups; retain the original spelling, as
// account duplicate comparison and round trips use the stored string, not UUID bits.
fn valid_uuid(value:&str)->bool { crate::model::canonical_account_id(value).is_some() }

fn account(node: Node<'_, '_>) -> Result<Option<Account>, ReadError> {
    let Some(uuid) = node.attribute("uuid").filter(|uuid| valid_uuid(uuid)) else { return Ok(None); };
    let mut account = Account { uuid: uuid.to_owned(), ..Account::default() };
    for child in node.children().filter(Node::is_element) {
        match child.tag_name().name() {
            "name" => account.name = Some(text(child)),
            "incoming-server" => account.incoming = Some(server(child)?),
            "outgoing-server" => account.outgoing = Some(server(child)?),
            "settings" => account.settings = settings(child)?,
            "identities" => {
                account.identities = Some(child.children()
                    .filter(|node| node.is_element() && node.tag_name().name() == "identity")
                    .map(identity).collect::<Result<Vec<_>, _>>()?);
            }
            "folders" => {
                let mut folders = Vec::new();
                for folder in child.children().filter(|node| node.is_element() && node.tag_name().name() == "folder") {
                    if let Some(name) = folder.attribute("name") {
                        folders.push(Folder { name: Some(name.to_owned()), settings: settings(folder)? });
                    }
                }
                account.folders = Some(folders);
            }
            "avatar-image" => account.avatar_image = Some(text(child)),
            _ => {},
        }
    }
    if account.name.is_none() { account.name = Some(account.uuid.clone()); }
    Ok(Some(account))
}

fn server(node: Node<'_, '_>) -> Result<Server, ReadError> {
    let mut result = Server { server_type: node.attribute("type").map(str::to_owned), ..Server::default() };
    for child in node.children().filter(Node::is_element) {
        match child.tag_name().name() {
            "host" => result.host = Some(text(child)),
            "port" => result.port = Some(text(child)),
            "connection-security" => result.connection_security = Some(text(child)),
            "authentication-type" => result.authentication_type = Some(text(child)),
            "username" => result.username = Some(text(child)),
            "password" => result.password = Some(text(child)),
            "client-cert-alias" => result.client_certificate_alias = Some(text(child)),
            "extra" => result.extras = settings(child)?,
            _ => {},
        }
    }
    Ok(result)
}

fn identity(node: Node<'_, '_>) -> Result<Identity, ReadError> {
    let mut result = Identity::default();
    for child in node.children().filter(Node::is_element) {
        match child.tag_name().name() {
            "name" => result.name = Some(text(child)),
            "email" => result.email = Some(text(child)),
            "description" => result.description = Some(text(child)),
            "settings" => result.settings = settings(child)?,
            _ => {},
        }
    }
    Ok(result)
}

fn text(node: Node<'_, '_>) -> String {
    // Only the leading text belongs to a scalar, never text inside unknown tags.
    node.children().find(|child| !child.is_comment() && !child.is_pi())
        .filter(Node::is_text).and_then(|child| child.text()).unwrap_or("").to_owned()
}
