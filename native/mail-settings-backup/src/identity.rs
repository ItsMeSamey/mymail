//! Identity backup validation and pure account-profile write mapping.
use crate::model::{Identity, SettingsMap};

#[derive(Clone, PartialEq, Eq)]
pub struct ValidatedIdentity {
    pub name: String,
    pub email: String,
    pub description: Option<String>,
    /// Absent signature/replyTo denotes the nullable storage value, not an empty string.
    pub settings: SettingsMap,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum IdentityError { InvalidEmail }

pub fn validate(version: i32, identity: &Identity, is_valid_address: impl Fn(&str) -> bool) -> Result<ValidatedIdentity, IdentityError> {
    let email = identity.email.as_deref().filter(|email| is_valid_address(email)).ok_or(IdentityError::InvalidEmail)?;
    Ok(ValidatedIdentity {
        name: identity.name.clone().unwrap_or_default(), email: email.into(), description: identity.description.clone(),
        settings: validate_settings(version, identity.settings.as_ref().unwrap_or(&SettingsMap::new()), true, is_valid_address),
    })
}

pub fn validate_settings(version: i32, imported: &SettingsMap, defaults: bool, is_valid_address: impl Fn(&str) -> bool) -> SettingsMap {
    let mut output = SettingsMap::new();
    if version < 1 { return output; }
    if let Some(value) = imported.get("signature") { output.insert("signature".into(), value.clone()); }
    if let Some(value) = imported.get("replyTo").filter(|value| !value.is_empty() && is_valid_address(value)) { output.insert("replyTo".into(), value.clone()); }
    boolean(&mut output, imported, "signatureUse", version < 68, defaults);
    if version >= 111 { boolean(&mut output, imported, "signatureIsHtml", false, defaults); }
    output
}
fn boolean(output: &mut SettingsMap, imported: &SettingsMap, key: &str, default: bool, defaults: bool) {
    match imported.get(key).filter(|value| matches!(value.as_str(), "true" | "false")) {
        Some(value) => { output.insert(key.into(), value.clone()); }
        None if defaults => { output.insert(key.into(), default.to_string()); }
        None => {}
    }
}
/// Version 68 changes the default only; existing signatureUse remains untouched.
pub fn upgrade(content_version: i32, target_version: i32, settings: &mut SettingsMap) {
    if content_version < 1 && target_version >= 1 { settings.entry("signatureUse".into()).or_insert_with(|| "true".into()); }
    if content_version < 111 && target_version >= 111 { settings.entry("signatureIsHtml".into()).or_insert_with(|| "false".into()); }
}

/// Fields consumed by the account writer, without profile/database side effects.
#[derive(Clone, PartialEq, Eq)]
pub struct IdentityWrite {
    pub name: String, pub email: String, pub description: Option<String>,
    pub signature: Option<String>, pub signature_use: bool, pub signature_is_html: bool, pub reply_to: Option<String>,
}
impl ValidatedIdentity {
    pub fn write_model(&self) -> IdentityWrite {
        IdentityWrite { name: self.name.clone(), email: self.email.clone(), description: self.description.clone(),
            signature: self.settings.get("signature").cloned(), signature_use: self.settings.get("signatureUse").is_some_and(|v| v == "true"),
            signature_is_html: self.settings.get("signatureIsHtml").is_some_and(|v| v == "true"), reply_to: self.settings.get("replyTo").cloned() }
    }
}
