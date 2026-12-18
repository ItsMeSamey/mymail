//! Cross-field backup conversions. These operate on imported settings only, never on
//! a live database. Scalar schema upgrades must be interleaved at each version:
//! upgrade to `version - 1`, apply the combined conversion, then upgrade to `version`.
use crate::model::{Account, Contents, SettingsMap};

pub const VERSIONS: &[i32] = &[96, 98, 99, 100, 104];

#[derive(Clone, Copy, PartialEq, Eq)]
enum FolderClass { None, Inherited, First, Second }
fn class(settings: Option<&SettingsMap>, key: &str) -> FolderClass {
    match settings.and_then(|s| s.get(key)).map(String::as_str) {
        Some("INHERITED") => FolderClass::Inherited,
        Some("FIRST_CLASS") => FolderClass::First,
        Some("SECOND_CLASS") => FolderClass::Second,
        _ => FolderClass::None,
    }
}
fn effective_class(settings: Option<&SettingsMap>, keys: &[&str]) -> FolderClass {
    // A missing or malformed value is NO_CLASS, not INHERITED, and stops fallback.
    keys.iter().map(|key| class(settings, key)).find(|c| *c != FolderClass::Inherited).unwrap_or(FolderClass::None)
}
fn selected(mode: Option<&str>, class: FolderClass) -> bool {
    match mode {
        Some("ALL") => true,
        Some("FIRST_CLASS") => class == FolderClass::First,
        Some("FIRST_AND_SECOND_CLASS") => matches!(class, FolderClass::First | FolderClass::Second),
        Some("NOT_SECOND_CLASS") => class != FolderClass::Second,
        _ => false,
    }
}

/// Apply one registered version to an already validated account. Returns whether
/// the version was recognized, not whether any map values changed.
pub fn apply_account_version(account: &mut Account, version: i32) -> bool {
    let (mode_key, class_keys, output_key): (&str, &[&str], &str) = match version {
        96 => ("folderNotifyNewMailMode", &["notifyMode", "pushMode", "syncMode", "displayMode"], "notificationsEnabled"),
        98 => ("folderPushMode", &["pushMode", "syncMode", "displayMode"], "pushEnabled"),
        99 => ("folderSyncMode", &["syncMode", "displayMode"], "syncEnabled"),
        100 => ("folderDisplayMode", &["displayMode"], "visible"),
        104 => { upgrade_avatar(account); return true; }
        _ => return false,
    };
    let settings = account.settings.as_ref();
    let mode = settings.and_then(|s| s.get(mode_key)).map(String::as_str);
    if let Some(folders) = account.folders.as_mut() {
        for folder in folders {
            let ignored = version == 96 && folder.name.as_ref().is_some_and(|name| {
                ["trashFolderName", "draftsFolderName", "spamFolderName", "sentFolderName"].iter().any(|key| {
                    settings.and_then(|s| s.get(*key)).is_some_and(|candidate| {
                        !candidate.eq_ignore_ascii_case("INBOX") && candidate == name
                    })
                })
            });
            let enabled = !ignored && selected(mode, effective_class(folder.settings.as_ref(), class_keys));
            folder.settings.get_or_insert_with(SettingsMap::new).insert(output_key.to_owned(), enabled.to_string());
        }
    }
    true
}

fn upgrade_avatar(account: &mut Account) {
    let current = account.settings.as_ref().and_then(|s| s.get("avatarMonogram"));
    if current.is_some_and(|value| value != "XX") { return; }
    let name = account.name.as_deref().filter(|value| !value.is_empty());
    let email = account.identities.as_ref().and_then(|list| list.first()).and_then(|identity| identity.email.as_deref()).filter(|value| !value.is_empty());
    let monogram = match name.or(email) {
        Some(value) => {
            // Kotlin String.take(2) counts UTF-16 code units, not Unicode scalars.
            // An isolated surrogate cannot be held by Rust String; replacement is
            // the valid UTF-8 representation at that boundary.
            let units: Vec<_> = value.chars().filter(|c| *c != ' ').collect::<String>().encode_utf16().take(2).collect();
            String::from_utf16_lossy(&units).to_uppercase()
        }
        None => "XX".to_owned(),
    };
    if current != Some(&monogram) {
        account.settings.get_or_insert_with(SettingsMap::new).insert("avatarMonogram".to_owned(), monogram);
    }
}

/// Apply a single conversion to each account. The caller retains content_version
/// until *all* scalar/global/server/folder upgrades have also succeeded.
pub fn apply_version(contents: &mut Contents, version: i32) -> bool {
    if !VERSIONS.contains(&version) { return false; }
    for account in &mut contents.accounts { apply_account_version(account, version); }
    true
}

/// Combined-only convenience for maps whose legacy source fields remain present.
/// Does not advance content_version or perform any unrelated schema migrations.
pub fn upgrade(contents: &mut Contents, target_version: i32) {
    let source_version = contents.content_version;
    for &version in VERSIONS {
        if version > source_version && version <= target_version { apply_version(contents, version); }
    }
}

/// Interleave the combined conversions with the caller's scalar conversions in
/// the same order as AccountSettingsUpgrader. Errors stop before later versions.
/// This deliberately does not promise rollback; use a clone if atomic admission
/// is required, then replace the original only after successful completion.
pub fn upgrade_account_with<E>(
    account: &mut Account,
    source_version: i32,
    target_version: i32,
    mut scalar_upgrade: impl FnMut(&mut Account, i32, i32) -> Result<(), E>,
) -> Result<(), E> {
    if source_version >= target_version { return Ok(()); }
    let mut current = source_version;
    for &version in VERSIONS {
        if version <= source_version || version > target_version { continue; }
        scalar_upgrade(account, current, version - 1)?;
        apply_account_version(account, version);
        scalar_upgrade(account, version - 1, version)?;
        current = version;
    }
    scalar_upgrade(account, current, target_version)
}
