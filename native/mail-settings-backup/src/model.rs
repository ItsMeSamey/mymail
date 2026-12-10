//! Lossless settings-file data model. Optional collections preserve absent versus empty.
//! Deliberately omits `Debug`: maps and server fields can contain credentials.
use std::collections::BTreeMap;

pub type SettingsMap = BTreeMap<String, String>;

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Contents {
    pub content_version: i32,
    pub global_settings: Option<SettingsMap>,
    pub accounts: Vec<Account>,
}

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Account {
    pub uuid: String,
    pub name: Option<String>,
    pub incoming: Option<Server>,
    pub outgoing: Option<Server>,
    pub settings: Option<SettingsMap>,
    pub identities: Option<Vec<Identity>>,
    pub folders: Option<Vec<Folder>>,
    pub avatar_image: Option<String>,
}

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Server {
    pub server_type: Option<String>,
    pub host: Option<String>,
    pub port: Option<String>,
    pub connection_security: Option<String>,
    pub authentication_type: Option<String>,
    pub username: Option<String>,
    pub password: Option<String>,
    pub client_certificate_alias: Option<String>,
    pub extras: Option<SettingsMap>,
}

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Identity {
    pub name: Option<String>,
    pub email: Option<String>,
    pub description: Option<String>,
    pub settings: Option<SettingsMap>,
}

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Folder {
    pub name: Option<String>,
    pub settings: Option<SettingsMap>,
}

/// Java UUID.fromString-compatible boundary normalization. XML preserves its raw
/// spelling; publication identity must compare canonical UUID bits.
pub fn canonical_account_id(value:&str)->Option<String>{
 if value.len()>36{return None}
 let mut parts=value.split('-');let mut groups=[0u64;5];
 for item in &mut groups{
  let raw=parts.next()?;let raw=raw.strip_prefix('+').unwrap_or(raw);
  if raw.is_empty()||!raw.bytes().all(|b|b.is_ascii_hexdigit()){return None}
  *item=u64::from_str_radix(raw,16).ok()?;
  if *item>i64::MAX as u64{return None}
 }
 if parts.next().is_some(){return None}
 Some(format!("{:08x}-{:04x}-{:04x}-{:04x}-{:012x}",groups[0]&0xffffffff,groups[1]&0xffff,groups[2]&0xffff,groups[3]&0xffff,groups[4]&0xffffffffffff))
}
