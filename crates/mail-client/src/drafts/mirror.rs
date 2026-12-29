//! Durable one-way mirror. The editor always opens the independent local copy.
//! Never mirror pre-existing local-only records or uncertain submission backups.
use super::*;
use crate::{cache::Cache, engine::submission};
use mail_backend::pimalaya::live::{provider_drafts::Folder, Account};
use serde::{Deserialize, Serialize};

const PENDING: &str = "Provider draft pending";

#[derive(Serialize, Deserialize)]
struct Copy {
    token: String,
    uid: Option<u32>,
    minimum: u32,
    hash: String,
}

#[derive(Serialize, Deserialize)]
struct Journal {
    owner: Value,
    id: String,
    folder: String,
    epoch: u32,
    current: Option<Copy>,
    replacing: Option<Copy>,
    deleted: bool,
}

fn path(dir: &Path, key: &str) -> PathBuf {
    dir.join(format!("{key}.mirror"))
}

impl Journal {
    fn load(dir: &Path, owner: &Value, key: &str) -> Result<Option<Self>, &'static str> {
        let path = path(dir, key);
        match path.symlink_metadata() {
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Ok(m) if m.is_file() && m.len() <= MAX_HEADER as u64 => (),
            _ => return Err(INVALID),
        }
        let journal: Self = serde_json::from_slice(&fs::read(path).map_err(|_| UNAVAILABLE)?)
            .map_err(|_| INVALID)?;
        if journal.owner != *owner || journal.id != key || journal.epoch == 0 {
            return Err(INVALID);
        }
        for copy in journal.current.iter().chain(&journal.replacing) {
            id(&json!(copy.token))?;
            id(&json!(copy.hash))?;
            if copy.minimum == 0 || copy.uid.is_some_and(|uid| uid < copy.minimum) {
                return Err(INVALID);
            }
        }
        Ok(Some(journal))
    }

    fn save(&self, dir: &Path) -> Result<(), &'static str> {
        write(
            dir,
            &path(dir, &self.id),
            &serde_json::to_value(self).map_err(|_| INVALID)?,
            &[],
        )
    }

    fn retire(&self, remote: &mut Folder<'_>) -> Result<(), &'static str> {
        if let Some(old) = &self.current {
            let uid = old.uid.ok_or(INVALID)?;
            match remote.find(&old.token)? {
                Some(found) if found == uid => remote.remove(uid)?,
                Some(_) => return Err(PENDING),
                None => (), // Removed elsewhere, or the expunge reply was lost.
            }
        }
        Ok(())
    }

    fn finish(&mut self, dir: &Path, remote: &mut Folder<'_>) -> Result<(), &'static str> {
        let Some(next) = self.replacing.as_mut() else {
            return Ok(());
        };
        if next.uid.is_none() {
            // APPEND may have committed even if the connection died. Never
            // retry blindly if UIDs were allocated since the last SELECT.
            match remote.find(&next.token)? {
                Some(uid) if uid >= next.minimum && digest(&remote.original(uid)?) == next.hash => {
                    next.uid = Some(uid)
                }
                None if remote.next == next.minimum => {
                    self.replacing = None;
                    return self.save(dir);
                }
                _ => return Err(PENDING),
            }
            self.save(dir)?;
        } else if self.current.is_some() && remote.find(&next.token)? != next.uid {
            // A previous process may have crashed after persisting APPENDUID.
            // Never retire its predecessor if the replacement has gone away.
            return Err(PENDING);
        }
        self.retire(remote)?;
        self.current = self.replacing.take();
        self.save(dir)
    }
}

// Commit deletion intent before unlink. If unlink fails or the process exits
// in between, the still-present .draft file always takes precedence.
pub(super) fn mark_deleted(dir: &Path, owner: &Value, key: &str) -> Result<(), &'static str> {
    if let Some(mut state) = Journal::load(dir, owner, key)? {
        state.deleted = true;
        state.save(dir)?;
    }
    Ok(())
}

fn revision_token(key: &str, meta: &Value) -> String {
    digest(format!("draft-v1:{key}:{}:{}", meta["revision"], meta["sha256"]).as_bytes())
}

// Only identify a confirmed copy. A damaged or incomplete journal must
// never prevent opening the local editor snapshot.
pub(super) fn describe(dir: &Path, owner: &Value, key: &str, meta: &Value, item: &mut Value) {
    item["providerSynced"] = json!(false);
    if meta["mirror"] != true { return; }
    let Ok(Some(state)) = Journal::load(dir, owner, key) else { return };
    if state.deleted || state.folder.is_empty() { return; }
    let Some(current) = state.current else { return };
    let Some(uid) = current.uid else { return };
    item["providerFolder"] = json!(state.folder);
    item["providerKey"] = json!(format!("imap:{}:{uid}", state.epoch));
    item["providerSynced"] = json!(state.replacing.is_none() && current.token == revision_token(key, meta));
}

fn process(
    dir: &Path,
    owner: &Value,
    key: &str,
    account: &mut Account,
) -> Result<(), &'static str> {
    let state = Journal::load(dir, owner, key)?;
    let local = file_path(dir, key);
    let mut upload = None;
    if local.try_exists().map_err(|_| UNAVAILABLE)? {
        let mut rec = record(&local, owner, key)?;
        if rec.meta["uncertain"] != false || rec.meta["mirror"] != true {
            return Ok(());
        }
        let token = revision_token(key, &rec.meta);
        if state.as_ref().is_some_and(|s| {
            s.replacing.is_none() && s.current.as_ref().is_some_and(|c| c.token == token)
        }) {
            return Ok(());
        }
        let fields: Value = serde_json::from_slice(&payload(&mut rec)?).map_err(|_| INVALID)?;
        let raw = submission::draft_mime(owner[1].as_str().ok_or(INVALID)?, &fields, &token)?;
        upload = Some((token, raw));
    } else if !state.as_ref().is_some_and(|s| s.deleted) {
        return Ok(());
    }
    account.with_drafts(|remote| {
        let mut state = state.unwrap_or_else(|| Journal {
            owner: owner.clone(),
            id: key.to_owned(),
            folder: remote.name.to_owned(),
            epoch: remote.epoch,
            current: None,
            replacing: None,
            deleted: false,
        });
        if state.epoch != remote.epoch || state.folder != remote.name {
            return Err(PENDING);
        }
        state.finish(dir, remote)?;
        let Some((token, raw)) = upload else {
            state.retire(remote)?;
            fs::remove_file(path(dir, key)).map_err(|_| UNAVAILABLE)?;
            return sync_directory(dir).map_err(|_| UNAVAILABLE);
        };
        if state.current.as_ref().is_some_and(|c| c.token == token) {
            return Ok(());
        }
        // Editing in another client replaces the UID, often preserving the
        // original Message-ID. Stop before APPEND on a provider conflict.
        if let Some(old) = &state.current {
            if old.uid.is_none() || remote.find(&old.token)? != old.uid {
                return Err(PENDING);
            }
        }
        if remote.find(&token)?.is_some() {
            return Err(PENDING);
        }
        state.deleted = false;
        state.replacing = Some(Copy {
            token,
            hash: digest(&raw),
            uid: None,
            minimum: remote.next,
        });
        state.save(dir)?;
        let uid = remote.append(raw)?;
        state.replacing.as_mut().ok_or(INVALID)?.uid = Some(uid);
        state.save(dir)?;
        state.finish(dir, remote)
    })
}

pub(crate) fn sync(
    cache: &Cache,
    account: &mut Account,
    request: &Value,
) -> Result<(), &'static str> {
    let (anchor, root, owner) = cache.draft_context(request)?;
    let Some(dir) = directory(&anchor, &root, owner, false)? else {
        return Ok(());
    };
    let _lock = lock(&dir)?;
    if let Some(key) = request.get("draftId") {
        return process(&dir, owner, id(key)?, account);
    }
    let mut keys = std::collections::BTreeSet::new();
    for entry in fs::read_dir(&dir).map_err(|_| UNAVAILABLE)? {
        let path = entry.map_err(|_| UNAVAILABLE)?.path();
        if matches!(
            path.extension().and_then(|v| v.to_str()),
            Some("draft" | "mirror")
        ) {
            let key = path.file_stem().and_then(|v| v.to_str()).ok_or(INVALID)?;
            id(&json!(key))?;
            keys.insert(key.to_owned());
        }
    }
    let mut result = Ok(());
    for key in keys {
        if let Err(e) = process(&dir, owner, &key, account) {
            result = Err(e);
        }
        if !account.selection_valid() {
            return Err(PENDING);
        }
    }
    result
}

pub(crate) fn refresh(cache: &Cache, account: &mut Account, view: &mut Value) {
    if let Some(owner) = cache.draft_owner() {
        if sync(cache, account, &json!({"owner":owner})).is_err() {
            view["draftSyncPending"] = json!(true);
        }
    }
}

#[cfg(test)]
mod tests;
