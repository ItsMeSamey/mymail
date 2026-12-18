//! Folder backup validation/upgrades and pending legacy preference writes.
use crate::model::{Folder, SettingsMap};

#[derive(Clone, PartialEq, Eq)]
pub struct ValidatedFolder { pub name: String, pub settings: SettingsMap }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FolderError { MissingName, MissingSettings }

struct Definition { key: &'static str, introduced: i32, removed: Option<i32>, default: &'static str, folder_class: bool }
const DEFINITIONS: &[Definition] = &[
    Definition { key: "displayMode", introduced: 1, removed: Some(100), default: "NO_CLASS", folder_class: true },
    Definition { key: "notifyMode", introduced: 34, removed: Some(96), default: "INHERITED", folder_class: true },
    Definition { key: "syncMode", introduced: 1, removed: Some(99), default: "INHERITED", folder_class: true },
    Definition { key: "pushMode", introduced: 1, removed: Some(98), default: "INHERITED", folder_class: true },
    Definition { key: "inTopGroup", introduced: 1, removed: None, default: "false", folder_class: false },
    Definition { key: "integrate", introduced: 1, removed: Some(113), default: "false", folder_class: false },
    Definition { key: "notificationsEnabled", introduced: 96, removed: None, default: "false", folder_class: false },
    Definition { key: "pushEnabled", introduced: 98, removed: None, default: "false", folder_class: false },
    Definition { key: "syncEnabled", introduced: 99, removed: None, default: "false", folder_class: false },
    Definition { key: "visible", introduced: 100, removed: None, default: "true", folder_class: false },
];
pub fn validate(version: i32, folder: &Folder) -> Result<ValidatedFolder, FolderError> {
    let name = folder.name.clone().ok_or(FolderError::MissingName)?;
    let settings = folder.settings.as_ref().ok_or(FolderError::MissingSettings)?;
    Ok(ValidatedFolder { name, settings: validate_settings(version, settings, true) })
}
pub fn validate_settings(version: i32, imported: &SettingsMap, defaults: bool) -> SettingsMap {
    let mut output = SettingsMap::new();
    for definition in DEFINITIONS {
        if version < definition.introduced || definition.removed.is_some_and(|v| version >= v) { continue; }
        let valid = imported.get(definition.key).filter(|value| if definition.folder_class {
            matches!(value.as_str(), "NO_CLASS" | "INHERITED" | "FIRST_CLASS" | "SECOND_CLASS")
        } else { matches!(value.as_str(), "true" | "false") });
        if let Some(value) = valid { output.insert(definition.key.into(), value.clone()); }
        else if defaults {
            let default = if definition.key == "pushMode" && version >= 66 { "SECOND_CLASS" } else { definition.default };
            output.insert(definition.key.into(), default.into());
        }
    }
    output
}
/// Account-dependent folder-class migrations are the combined upgrader's responsibility.
/// This is precisely the folder-specific generic upgrade (its custom upgrader map is empty).
pub fn upgrade(content_version: i32, target_version: i32, settings: &mut SettingsMap) {
    if target_version <= content_version { return; }
    for definition in DEFINITIONS {
        if definition.introduced > content_version && definition.introduced <= target_version {
            settings.entry(definition.key.into()).or_insert_with(|| definition.default.into());
        }
        if definition.removed.is_some_and(|v| v > content_version && v <= target_version) { settings.remove(definition.key); }
    }
}
/// Latest schema conversion drops removed keys, matching FolderSettingsDescriptions.convert.
pub fn pending_settings(account_id: &str, folders: &[ValidatedFolder]) -> SettingsMap {
    let mut output = SettingsMap::new();
    for folder in folders {
        for definition in DEFINITIONS.iter().filter(|definition| definition.removed.is_none()) {
            if let Some(value) = folder.settings.get(definition.key) {
                output.insert(format!("{account_id}.{}.{}", folder.name, definition.key), value.clone());
            }
        }
    }
    output
}
/// The provider omits folders whose five current flags all equal current defaults.
pub fn contains_only_defaults(settings: &SettingsMap) -> bool {
    DEFINITIONS.iter().filter(|definition| definition.removed.is_none()).all(|definition| {
        settings.get(definition.key).map(String::as_str).unwrap_or(definition.default) == definition.default
    })
}
