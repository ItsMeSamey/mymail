//! Public export projection. Unlike the lossless XML writer, this boundary only
//! emits current application settings; unknown storage keys never enter backups.
use crate::{account, folder, global, identity, model::{Account, Contents, Folder, Identity, Server, SettingsMap}, CONTENT_VERSION};
use std::collections::BTreeSet;

/// A host snapshot, not a parsed backup. Every settings map uses storage values.
/// The host resolves live special-folder IDs to names and supplies ordered
/// identities, current folder flags, and already-read avatar bytes (base64).
/// No filesystem, profile, channel, or database work occurs in this module.
pub struct ExportSnapshot<'a> {
    pub global_storage: &'a SettingsMap,
    pub accounts: &'a [Account],
}
#[derive(Clone, Copy)]
pub struct ExportOptions<'a> {
    pub include_globals: bool,
    pub account_uuids: &'a BTreeSet<String>,
    /// Public document-picker exports pass false. This never admits OAuth/MCP tokens.
    pub include_passwords: bool,
    pub is_debug_build: bool,
}

/// Project a storage snapshot into the current pretty-string XML model.
/// The address predicate is the existing mail-address validator, not a regex.
pub fn project_export(snapshot: ExportSnapshot<'_>, options: ExportOptions<'_>, valid_address: impl Fn(&str) -> bool) -> Contents {
    Contents {
        content_version: CONTENT_VERSION,
        global_settings: options.include_globals.then(|| global::export(snapshot.global_storage, options.is_debug_build)),
        accounts: snapshot.accounts.iter().filter(|a| options.account_uuids.contains(&a.uuid))
            .map(|a| project_account(a, options.include_passwords, &valid_address)).collect(),
    }
}
fn project_account(source: &Account, include_passwords: bool, valid_address: &impl Fn(&str) -> bool) -> Account {
    let empty = SettingsMap::new();
    // Account projection validates stored values and performs asymmetric
    // pseudo-enum conversion. Do not parse its pretty output again: an empty
    // pseudo-enum value is intentionally emitted for an unmapped stored integer.
    let settings = account::to_backup(CONTENT_VERSION, source.settings.as_ref().unwrap_or(&empty));
    let avatar_image = (settings.get("avatarType").is_some_and(|v| v == "IMAGE"))
        .then(|| source.avatar_image.clone()).flatten();
    Account {
        uuid: source.uuid.clone(), name: source.name.clone(),
        incoming: source.incoming.as_ref().map(|s| project_server(s, include_passwords)),
        outgoing: source.outgoing.as_ref().map(|s| project_server(s, include_passwords)),
        settings: Some(settings), avatar_image,
        identities: source.identities.as_ref().map(|identities| identities.iter().map(|i| Identity {
            name: i.name.clone(), email: i.email.clone(), description: i.description.clone(),
            settings: Some(identity::validate_settings(CONTENT_VERSION, i.settings.as_ref().unwrap_or(&empty), false, valid_address)),
        }).collect()),
        folders: source.folders.as_ref().map(|folders| folders.iter().filter_map(|f| {
            let name = f.name.as_ref()?;
            let settings = folder::validate_settings(CONTENT_VERSION, f.settings.as_ref().unwrap_or(&empty), false);
            (!folder::contains_only_defaults(&settings)).then(|| Folder { name: Some(name.clone()), settings: Some(settings) })
        }).collect()),
    }
}

// Protocol configuration only. OAuth client IDs/redirects are public protocol
// identity settings, not access/refresh tokens or authenticated MCP credentials.
const SERVER_EXTRAS: &[&str] = &[
    "autoDetectNamespace", "pathPrefix", "sendClientInfo", "useCompression",
    "clientIdPresetKey", "clientIdCustomName", "clientIdCustomVersion",
    "clientIdOauthClientId", "clientIdOauthRedirectUri",
];
fn project_server(source: &Server, include_passwords: bool) -> Server {
    Server {
        server_type: source.server_type.as_ref().map(|s| s.to_ascii_uppercase()),
        host: source.host.clone(), port: source.port.clone().filter(|p| p != "-1"),
        connection_security: source.connection_security.clone(), authentication_type: source.authentication_type.clone(),
        username: source.username.clone(), client_certificate_alias: source.client_certificate_alias.clone(),
        password: source.password.clone().filter(|p| include_passwords && source.authentication_type.as_deref() != Some("XOAUTH2") && !p.is_empty()),
        extras: source.extras.as_ref().map(|extras| extras.iter().filter(|(k, _)| SERVER_EXTRAS.contains(&k.as_str()))
            .map(|(k,v)| (k.clone(),v.clone())).collect()),
    }
}
