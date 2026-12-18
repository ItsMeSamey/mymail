//! Pure transaction plans, never database/profile/service execution. Validated
//! inputs must already contain current-schema wire values and fixed account policy.
//! Plans are not success receipts: existing-account privacy must be materialized
//! before writes; globals merge by key; account and deferred folders publish atomically.
use std::collections::{BTreeMap, BTreeSet};
use crate::model::{Account, Contents, Server, SettingsMap};
#[derive(Clone, PartialEq, Eq)]
pub struct AccountDescription { pub name: String, pub uuid: String }
#[derive(Clone, Default, PartialEq, Eq)]
pub struct Selection { pub globals: bool, pub account_uuids: BTreeSet<String> }
#[derive(Clone, PartialEq, Eq)]
pub struct Discovery { pub globals: bool, pub accounts: Vec<AccountDescription> }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PlanError { EmptyBackup, MissingAccountName, MissingValidatedAccount, InvalidAccount, FreshIdUnavailable }
pub fn discover(contents: &Contents) -> Result<Discovery, PlanError> {
    if contents.global_settings.is_none() && contents.accounts.is_empty() { return Err(PlanError::EmptyBackup); }
    Ok(Discovery { globals: contents.global_settings.is_some(), accounts: contents.accounts.iter().map(description).collect::<Result<_, _>>()? })
}
fn description(account: &Account) -> Result<AccountDescription, PlanError> {
    let name = account.name.as_ref().filter(|s| !s.is_empty()).cloned()
        .or_else(|| account.identities.as_ref()?.first()?.email.clone()).ok_or(PlanError::MissingAccountName)?;
    Ok(AccountDescription { name, uuid: account.uuid.clone() })
}
pub fn select(contents: &Contents, selection: &Selection) -> Contents {
    Contents { content_version: contents.content_version,
        global_settings: contents.global_settings.clone().filter(|_| selection.globals),
        accounts: contents.accounts.iter().filter(|a| selection.account_uuids.contains(&a.uuid)).cloned().collect() }
}
#[derive(Clone, PartialEq, Eq)]
pub struct ImportedPrivacy { pub hide_user_agent: bool, pub hide_time_zone: bool, pub client_id_preset: String }
impl ImportedPrivacy {
    pub fn from_backup(globals: Option<&SettingsMap>) -> Self {
        let get = |key: &str| globals.and_then(|map| map.get(key)).map(String::as_str);
        Self { hide_user_agent: get("hideUserAgent") == Some("true"), hide_time_zone: get("hideTimeZone") == Some("true"),
            client_id_preset: get("client_id_preset_key").unwrap_or("thunderbird_mobile").to_owned() }
    }
    pub fn apply(&self, account: &mut Account, raw_settings: Option<&SettingsMap>) {
        let settings = account.settings.get_or_insert_with(BTreeMap::new);
        for (key, default) in [("hideUserAgent", self.hide_user_agent), ("hideTimeZone", self.hide_time_zone)] {
            let value = raw_settings.and_then(|map| map.get(key)).map_or(default, |value| value == "true");
            settings.insert(key.into(), value.to_string());
        }
        if let Some(incoming) = account.incoming.as_mut() {
            let extras = incoming.extras.get_or_insert_with(BTreeMap::new);
            if extras.get("clientIdPresetKey").is_none_or(|key| key.trim().is_empty() || key == "default") {
                let concrete = if self.client_id_preset == "thunderbird_desktop" { "thunderbird_desktop" } else { "thunderbird_mobile" };
                extras.insert("clientIdPresetKey".into(), concrete.into());
            }
        }
    }
}
#[derive(Clone, PartialEq, Eq)]
pub struct AuthorizationNeeds {
    pub authorization: bool, pub incoming_password: bool, pub outgoing_password: bool,
    pub incoming_host: String, pub outgoing_host: String,
}
fn authorization(account: &Account) -> Result<AuthorizationNeeds, PlanError> {
    let incoming = account.incoming.as_ref().ok_or(PlanError::InvalidAccount)?;
    let outgoing = account.outgoing.as_ref().ok_or(PlanError::InvalidAccount)?;
    let needs_password = |server: &Server| -> Result<bool, PlanError> {
        let auth = server.authentication_type.as_deref().ok_or(PlanError::InvalidAccount)?;
        Ok(auth != "EXTERNAL" && auth != "XOAUTH2" && server.password.as_deref().is_none_or(str::is_empty))
    };
    Ok(AuthorizationNeeds {
        authorization: incoming.authentication_type.as_deref() == Some("XOAUTH2") || outgoing.authentication_type.as_deref() == Some("XOAUTH2"),
        incoming_password: needs_password(incoming)?,
        outgoing_password: needs_password(outgoing)? && outgoing.username.as_deref().is_some_and(|s| !s.is_empty()),
        incoming_host: incoming.host.clone().ok_or(PlanError::InvalidAccount)?, outgoing_host: outgoing.host.clone().ok_or(PlanError::InvalidAccount)?,
    })
}
/// Deliberately not Debug: the account includes mail authentication secrets.
#[derive(Clone, PartialEq, Eq)]
pub struct AccountPublication {
    pub original: AccountDescription, pub published: AccountDescription, pub account: Account,
    pub pending_folder_settings: SettingsMap, pub authorization: AuthorizationNeeds,
    pub notification_channel_version: i32, pub assign_account_number: bool,
    pub prepare_local_folders: bool, pub finished_setup: bool,
}
#[derive(Clone, PartialEq, Eq)]
pub struct AccountFailure { pub uuid: String, pub reason: PlanError }
#[derive(Clone, PartialEq, Eq)]
pub struct ImportPlan {
    pub requires_existing_privacy_preparation: bool,
    /// Revalidate this snapshot and target-ID absence under the publication lock.
    pub expected_published_accounts: Vec<AccountDescription>,
    /// Current storage keys. Merge only these keys, preserving omitted preferences.
    pub global_writes: Option<SettingsMap>,
    pub globals_requested_but_missing: bool, pub globals_validation_failed: bool,
    pub missing_selected_accounts: Vec<String>, pub accounts: Vec<AccountPublication>, pub failures: Vec<AccountFailure>,
}
/// Caller supplies UUID-owner generated fresh IDs. Each account can fail independently.
/// Source globals supply privacy even when the user did not select global import.
#[allow(clippy::too_many_arguments)]
pub fn plan_import(raw: &Contents, validated: &Contents, selection: &Selection,
    validated_global_writes: Option<SettingsMap>, existing: &[AccountDescription],
    fresh_ids: &[String], channel_epoch_seconds: i64) -> Result<ImportPlan, PlanError> {
    let privacy = ImportedPrivacy::from_backup(raw.global_settings.as_ref());
    let mut ids: BTreeSet<String> = existing.iter().map(|a| crate::model::canonical_account_id(&a.uuid).ok_or(PlanError::InvalidAccount)).collect::<Result<_,_>>()?;
    let mut names: BTreeSet<String> = existing.iter().map(|a| a.name.clone()).collect();
    let mut fresh = fresh_ids.iter();
    let mut global_writes = validated_global_writes.filter(|_| selection.globals && raw.global_settings.is_some());
    if let Some(map) = global_writes.as_mut() { strip_connections(map); }
    let mut plan = ImportPlan {
        requires_existing_privacy_preparation: true, expected_published_accounts: existing.to_vec(),
        globals_requested_but_missing: selection.globals && raw.global_settings.is_none(),
        globals_validation_failed: selection.globals && raw.global_settings.is_some() && global_writes.is_none(),
        global_writes, missing_selected_accounts: selection.account_uuids.iter().filter(|id| !raw.accounts.iter().any(|a| &a.uuid == *id)).cloned().collect(),
        accounts: Vec::new(), failures: Vec::new(),
    };
    for source in raw.accounts.iter().filter(|a| selection.account_uuids.contains(&a.uuid)) {
        let result = (|| {
            let mut original = description(source)?;
            original.uuid=crate::model::canonical_account_id(&original.uuid).ok_or(PlanError::InvalidAccount)?;
            let mut account = validated.accounts.iter().find(|a| a.uuid == source.uuid).cloned().ok_or(PlanError::MissingValidatedAccount)?;
            if account.identities.as_ref().is_none_or(Vec::is_empty) { return Err(PlanError::InvalidAccount); }
            privacy.apply(&mut account, source.settings.as_ref()); sanitize_account(&mut account);
            let authorization = authorization(&account)?;
            let id = if ids.contains(&original.uuid) {
                fresh.by_ref().filter_map(|id|crate::model::canonical_account_id(id)).find(|id| !ids.contains(id)).ok_or(PlanError::FreshIdUnavailable)?
            } else { original.uuid.clone() };
            if id.is_empty() { return Err(PlanError::InvalidAccount); }
            let mut name = original.name.clone();
            if names.contains(&name) { for index in 1..=names.len() + 1 {
                let candidate = format!("{} ({index})", original.name);
                if !names.contains(&candidate) { name = candidate; break; }
            } }
            account.uuid = id.clone(); account.name = Some(name.clone());
            let mut pending = SettingsMap::new();
            for folder in account.folders.as_deref().unwrap_or_default() {
                let folder_name = folder.name.as_deref().ok_or(PlanError::InvalidAccount)?;
                for (key, value) in folder.settings.iter().flat_map(|map| map.iter()) { pending.insert(format!("{id}.{folder_name}.{key}"), value.clone()); }
            }
            ids.insert(id.clone()); names.insert(name.clone());
            Ok(AccountPublication { original, published: AccountDescription { name, uuid: id }, account,
                pending_folder_settings: pending, authorization, notification_channel_version: channel_epoch_seconds as i32,
                assign_account_number: true, prepare_local_folders: true, finished_setup: true })
        })();
        match result { Ok(account) => plan.accounts.push(account), Err(reason) => plan.failures.push(AccountFailure { uuid: source.uuid.clone(), reason }) }
    }
    Ok(plan)
}
fn is_connection_key(key: &str) -> bool { key.split(['.', '/', ':']).any(|part| part.to_ascii_lowercase().starts_with("mcp")) }
fn strip_connections(map: &mut SettingsMap) { map.retain(|key, _| !is_connection_key(key)); }
fn sanitize_account(account: &mut Account) {
    if let Some(map) = account.settings.as_mut() { strip_connections(map); }
    for server in [&mut account.incoming, &mut account.outgoing].into_iter().flatten() {
        if let Some(map) = server.extras.as_mut() { strip_connections(map); }
        // ImportedServerSettings deliberately does not restore OAuth secrets.
        if server.authentication_type.as_deref() == Some("XOAUTH2") { server.password = Some(String::new()); }
    }
    for identity in account.identities.iter_mut().flatten() { if let Some(map) = identity.settings.as_mut() { strip_connections(map); } }
    for folder in account.folders.iter_mut().flatten() { if let Some(map) = folder.settings.as_mut() { strip_connections(map); } }
}
/// Uses validated export projections. UI exports must pass include_passwords=false.
/// Refreshing OS notification settings is best-effort adapter work before projection.
pub fn plan_export(validated: &Contents, selection: &Selection, include_passwords: bool) -> Contents {
    let mut output = select(validated, selection);
    if let Some(map) = output.global_settings.as_mut() { strip_connections(map); }
    for account in &mut output.accounts {
        sanitize_account(account);
        if !include_passwords { for server in [&mut account.incoming, &mut account.outgoing].into_iter().flatten() { server.password = None; } }
    }
    output
}
/// Unknown publication status must never trigger potentially destructive avatar cleanup.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AvatarPublication { Published, NotPublished, Unknown }
pub const fn may_discard_staged_avatar(state: AvatarPublication) -> bool { matches!(state, AvatarPublication::NotPublished) }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PublicationState { Prepared, Committed, Failed, Unknown }
/// Service failures after commit must not roll back the published account.
pub const fn may_activate_services(state: PublicationState) -> bool { matches!(state, PublicationState::Committed) }
