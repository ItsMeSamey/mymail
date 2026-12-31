//! Private per-account snapshots. Never serialize requests, credentials or transport state.
#[cfg(test)]
mod imap_offline_test;
mod previews;
use mail_backend::{
    mail_file::{Letter, MAX_BYTES},
    pimalaya::live::{Account, HistoryRevision},
};
use serde_json::{json, Value};
use std::{
    fs::{self, OpenOptions},
    hash::{DefaultHasher, Hash, Hasher},
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

const LIMIT: usize = 4 * 1024 * 1024;
const MISS: &str = "Not cached. Refresh to reconnect.";
const STALE: &str = "Mailbox changed. Refresh before trying again.";

fn key(value: impl Hash) -> String {
    let mut h = DefaultHasher::new();
    value.hash(&mut h);
    format!("{:016x}", h.finish())
}

#[cfg(unix)]
fn effective_uid() -> u32 {
    // SAFETY: geteuid takes no arguments, accesses no pointers and has no
    // side effects. Do not infer ownership from a mutable environment variable.
    unsafe { libc::geteuid() as u32 }
}

#[cfg(unix)]
fn directory_needs_mode_repair(meta: &fs::Metadata, uid: u32) -> io::Result<bool> {
    use std::os::unix::fs::{MetadataExt, PermissionsExt};
    // The old unconditional chmod also required ownership. Skipping it for
    // an already-0700 directory must not turn a foreign directory into an
    // admitted cache root merely because its permission bits look private.
    if meta.uid() != uid {
        return Err(io::ErrorKind::PermissionDenied.into());
    }
    Ok(meta.permissions().mode() & 0o7777 != 0o700)
}

#[cfg(unix)]
fn private_snapshot_metadata(meta: &fs::Metadata, uid: u32) -> bool {
    use std::os::unix::fs::{MetadataExt, PermissionsExt};
    meta.is_file() && meta.uid() == uid && meta.permissions().mode() & 0o7777 == 0o600
}

// A previously checked path may have become a FIFO or a symbolic link
// before open. A cache comparison must not block or follow that replacement.
fn open_snapshot(path: &Path) -> io::Result<fs::File> {
    let mut opts = OpenOptions::new();
    opts.read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_NOCTTY);
    }
    opts.open(path)
}

pub(crate) fn private_dir(path: &Path) -> io::Result<()> {
    let meta = match path.symlink_metadata() {
        Ok(meta) => meta,
        Err(e) if e.kind() == io::ErrorKind::NotFound => {
            let mut dir = fs::DirBuilder::new();
            #[cfg(unix)]
            {
                use std::os::unix::fs::DirBuilderExt;
                dir.mode(0o700);
            }
            dir.recursive(true).create(path)?;
            path.symlink_metadata()?
        }
        Err(e) => return Err(e),
    };
    if !meta.is_dir() {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::{MetadataExt, PermissionsExt};
        let uid = effective_uid();
        // chmod can dirty inode metadata even when the mode already agrees.
        if directory_needs_mode_repair(&meta, uid)? {
            fs::set_permissions(path, fs::Permissions::from_mode(0o700))?;
            let repaired = path.symlink_metadata()?;
            if !repaired.is_dir() || repaired.dev() != meta.dev() || repaired.ino() != meta.ino()
                || directory_needs_mode_repair(&repaired, uid)? {
                return Err(io::ErrorKind::InvalidInput.into());
            }
        }
    }
    Ok(())
}

pub(crate) fn write(path: &Path, bytes: &[u8]) -> io::Result<()> {
    write_limited(path, bytes, LIMIT)
}
fn write_limited(path: &Path, bytes: &[u8], limit: usize) -> io::Result<()> {
    if bytes.len() > limit {
        return Err(io::ErrorKind::InvalidData.into());
    }
    let tmp = path.with_extension(format!("tmp-{}", std::process::id()));
    let mut opts = OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    let mut f = opts.create_new(true).write(true).open(&tmp)?;
    let result = f.write_all(bytes).and_then(|_| {
        drop(f);
        fs::rename(&tmp, path)
    });
    if result.is_err() {
        let _ = fs::remove_file(tmp);
    }
    result
}

// Compare only the small JSON snapshots, not large cached messages. Never
// trust a stale in-memory receipt: the cache may have been cleared or an
// entry independently replaced while this account remains live. A failed
// proof falls back to the same atomic replacement as before. The stack
// scratch keeps equal snapshots from needing another page-sized allocation.
fn matches_snapshot(path: &Path, bytes: &[u8]) -> bool {
    if bytes.len() > LIMIT {
        return false;
    }
    let Ok(before) = path.symlink_metadata() else { return false; };
    if !before.is_file() || before.len() != bytes.len() as u64 {
        return false;
    }
    #[cfg(unix)]
    use std::os::unix::fs::MetadataExt;
    #[cfg(unix)]
    let uid = effective_uid();
    #[cfg(unix)]
    if !private_snapshot_metadata(&before, uid) {
        return false;
    }
    let Ok(modified) = before.modified() else { return false; };
    let Ok(mut file) = open_snapshot(path) else { return false; };
    let Ok(opened) = file.metadata() else { return false; };
    if !opened.is_file() || opened.len() != before.len() || opened.modified().ok() != Some(modified) {
        return false;
    }
    #[cfg(unix)]
    if opened.dev() != before.dev() || opened.ino() != before.ino()
        || opened.ctime() != before.ctime() || opened.ctime_nsec() != before.ctime_nsec()
        || !private_snapshot_metadata(&opened, uid) {
        return false;
    }
    let mut scratch = [0u8; 8192];
    for chunk in bytes.chunks(scratch.len()) {
        if file.read_exact(&mut scratch[..chunk.len()]).is_err() || scratch[..chunk.len()] != *chunk {
            return false;
        }
    }
    if file.read(&mut scratch[..1]).ok() != Some(0) {
        return false;
    }
    // A changed/replaced path is not an equality proof, even if the opened
    // old inode still contains the requested bytes.
    let Ok(after) = path.symlink_metadata() else { return false; };
    if !after.is_file() || after.len() != before.len() || after.modified().ok() != Some(modified) {
        return false;
    }
    #[cfg(unix)]
    if after.dev() != before.dev() || after.ino() != before.ino()
        || after.ctime() != before.ctime() || after.ctime_nsec() != before.ctime_nsec()
        || !private_snapshot_metadata(&after, uid) {
        return false;
    }
    true
}

pub(crate) fn read(path: &Path) -> Option<Vec<u8>> {
    read_limited(path, LIMIT)
}
// Exchange can advertise the size before MIME conversion. Keep that size in
// the immutable envelope key, and record the confirmed end of BODY[] separately.
fn valid_length(path: &Path, advertised: u64, actual: u64) -> bool {
    actual == advertised || (actual > 0 && actual < advertised && advertised <= MAX_BYTES as u64 &&
        read_limited(&path.with_extension("length"), 8).as_deref() == Some(&actual.to_le_bytes()))
}

fn save_body(path: &Path, raw: &[u8], advertised: u64) -> io::Result<()> {
    write_limited(path, raw, MAX_BYTES)?;
    let marker = path.with_extension("length");
    if raw.len() as u64 == advertised {
        let _ = fs::remove_file(marker);
        Ok(())
    } else {
        write(&marker, &(raw.len() as u64).to_le_bytes())
    }
}

fn complete_file(path: &Path, size: u64) -> bool {
    path.symlink_metadata().is_ok_and(|m| m.is_file() && valid_length(path, size, m.len()))
}
pub(crate) fn read_limited(path: &Path, limit: usize) -> Option<Vec<u8>> {
    let meta = path.symlink_metadata().ok()?;
    if !meta.is_file() || meta.len() > limit as u64 {
        return None;
    }
    fs::read(path).ok()
}
fn json_file(path: &Path) -> Option<Value> {
    serde_json::from_slice(&read(path)?).ok()
}

pub fn identity(host: &str, user: &str) -> Value {
    json!([host.trim().to_ascii_lowercase(), user.trim()])
}
fn document_key(owner:&Value,folder:&str,uid:&str,mid:&Option<String>,size:u64,epoch:Option<u32>)->String{
    match epoch{
        Some(epoch)=>key(("imap-uidvalidity-v1",owner,folder,epoch,uid,mid,size)),
        // Preserve legacy local Maildir cache identity exactly.
        None=>key((owner,folder,uid,mid,size)),
    }
}
pub(super) fn account(id: &Value) -> Option<Value> {
    let (host, user) = (id["host"].as_str()?, id["user"].as_str()?);
    (!host.trim().is_empty() && !user.trim().is_empty()).then(|| identity(host, user))
}

fn same_envelope(saved: &Value, size: u64, mid: Option<&str>) -> bool {
    saved["bytes"] == size && matches!(saved.get("mid"), Some(Value::Null | Value::String(_))) &&
        saved["mid"].as_str().filter(|id| !id.is_empty()) == mid.filter(|id| !id.is_empty())
}

fn page_number(page: &Value, action: &str) -> u32 {
    let page = page["number"].as_u64().unwrap_or(1) as u32;
    match action {
        "older" => page.saturating_add(1),
        "newer" => page.saturating_sub(1).max(1),
        "folder" => 1,
        _ => page,
    }
}
fn page_file(dir: &Path, folder: &str, number: u32) -> PathBuf {
    dir.join(format!("p{}", key((folder, number))))
}

// Retain the originals referenced by the retained lists. Only orphaned
// originals compete for the spare cache budget.
fn trim(dir: &Path, current_page: &Path) -> io::Result<()> {
    const PAGES: usize = 24;
    const BODIES: usize = 256;
    const BYTES: u64 = 96 * 1024 * 1024;
    let mut pages = Vec::new();
    let mut bodies = Vec::new();
    let mut total = 0u64;
    for entry in fs::read_dir(dir)?.flatten() {
        let name = entry.file_name();
        let name = name.to_string_lossy();
        let hash = name.strip_prefix('p').unwrap_or(&name);
        if hash.len() != 16 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) {
            continue;
        }
        let Ok(meta) = entry.metadata() else { continue };
        let path = entry.path();
        if name.starts_with('p') {
            // A no-op save can leave the active page with an old mtime.
            pages.push((path == current_page, meta.modified().ok(), path));
        } else {
            total = total.saturating_add(meta.len());
            bodies.push((meta.modified().ok(), path, meta.len()));
        }
    }
    if pages.len() > PAGES {
        pages.sort_unstable();
        for (_, _, path) in pages.drain(..pages.len() - PAGES) {
            let _ = fs::remove_file(path);
        }
    }
    // If all originals fit, the orphan subset fits without reading any pages.
    if bodies.len() <= BODIES && total <= BYTES {
        return Ok(());
    }
    #[derive(serde::Deserialize)]
    struct Page { rows: Vec<Row> }
    #[derive(serde::Deserialize)]
    struct Row { doc: String }
    let mut pinned = std::collections::HashSet::new();
    for (_, _, path) in pages {
        let Some(bytes) = read(&path) else { continue };
        if let Ok(page) = serde_json::from_slice::<Page>(&bytes) {
            pinned.extend(page.rows.into_iter().map(|row| row.doc));
        } else if let Ok(page) = serde_json::from_slice::<Value>(&bytes) {
            // Mixed legacy rows still pin every valid original.
            if let Some(rows) = page["rows"].as_array() {
                pinned.extend(rows.iter().filter_map(|row| row["doc"].as_str().map(str::to_owned)));
            }
        }
    }
    bodies.retain(|(_, path, _)| {
        !path.file_name().and_then(|n| n.to_str()).is_some_and(|n| pinned.contains(n))
    });
    bodies.sort_unstable();
    let mut bytes = 0u64;
    for (n, (_, path, size)) in bodies.into_iter().rev().enumerate() {
        bytes = bytes.saturating_add(size);
        if n >= BODIES || bytes > BYTES {
            let _ = fs::remove_file(path.with_extension("length"));
            let _ = fs::remove_file(path);
        }
    }
    Ok(())
}

fn cache_root(request: &Value) -> Result<PathBuf, &'static str> {
    let path = Path::new(request["path"].as_str().ok_or("Missing cache location")?);
    if !path.is_absolute() {
        return Err("Invalid cache location");
    }
    Ok(path.join("bettermail-v1"))
}

fn pending_transfer(dir: &Path, folder: &str) -> PathBuf {
    dir.join(format!("pending-{}", key(folder)))
}

fn folder_state(dir: &Path, folder: &str) -> PathBuf {
    dir.join(format!("s{}", key(folder)))
}

// Never join windows across a deletion, delivery, or UIDVALIDITY change.
// Legacy pages have neither a state file nor a revision.
fn stored_page(dir: &Path, owner: &Value, folder: &str, number: u32) -> Option<Value> {
    let revision = json_file(&folder_state(dir, folder));
    let page = json_file(&page_file(dir, folder, number))?;
    let old = page["folder"].as_u64()? as usize;
    if page["owner"] != *owner || page["number"] != number ||
        page["folders"][old]["key"] != folder || !page["rows"].is_array() ||
        page.get("revision") != revision.as_ref() {
        return None;
    }
    Some(page)
}

fn history_receipt(dir: &Path, folder: &str) -> PathBuf {
    dir.join(format!("history-complete-{}", key(folder)))
}

fn history_revision_json(revision: HistoryRevision) -> Value {
    json!([revision.epoch, revision.total, revision.next, revision.modseq])
}

fn base_history_revision_json(revision: HistoryRevision) -> Value {
    json!([revision.epoch,revision.total,revision.next])
}

fn parse_history_revision(value: &Value) -> Option<HistoryRevision> {
    let values=value.as_array().filter(|a|a.len()==4)?;
    let epoch=u32::try_from(values[0].as_u64()?).ok()?;
    let total=u32::try_from(values[1].as_u64()?).ok()?;
    let next=u32::try_from(values[2].as_u64()?).ok()?;
    let modseq=values[3].as_u64()?;
    (epoch>0&&next>0&&modseq>0).then_some(HistoryRevision{epoch,total,next,modseq})
}

// Metadata-only repair fence: never trust a receipt after account cache
// deletion, an incomplete original, a missing page or a different revision.
// Each stored page is bounded to the existing 50-row window.
fn complete_history_cache(dir: &Path, owner: &Value, folder: &str, revision: HistoryRevision) -> bool {
    // Ignore display fields, previews and folder annotations. Revalidating a
    // receipt needs only the selected folder and immutable original identities.
    #[derive(serde::Deserialize)]
    struct Row { key: String, bytes: u64, mid: Value, doc: String }
    #[derive(serde::Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct Page {
        owner: Value, folder: usize, folders: Vec<Value>, number: u32,
        uid_validity: u32, revision: Value, history_revision: Value, rows: Vec<Row>,
    }
    let expected = history_revision_json(revision);
    let base = base_history_revision_json(revision);
    let state = folder_state(dir, folder);
    if json_file(&state).as_ref() != Some(&base) || pending_transfer(dir, folder).exists() { return false; }
    let mut previous = revision.next;
    let prefix = format!("imap:{}:", revision.epoch);
    let mut count = 0u32;
    for number in 1..=revision.pages() {
        let Some(bytes) = read(&page_file(dir, folder, number)) else { return false };
        if bytes.first() != Some(&b'{') { return false; }
        let Ok(page) = serde_json::from_slice::<Page>(&bytes) else { return false };
        if page.owner != *owner || page.number != number || page.revision != base ||
            page.folders.get(page.folder).is_none_or(|f| f["key"] != folder) ||
            page.uid_validity != revision.epoch || page.history_revision != expected ||
            page.rows.len() != revision.total.saturating_sub(count).min(50) as usize {
            return false;
        }
        for row in page.rows {
            let Some(id) = row.key.strip_prefix(&prefix) else { return false };
            let Some(uid) = id.parse::<u32>().ok().filter(|v| *v > 0 && *v < previous) else { return false };
            if id.starts_with('0') || id.starts_with('+') { return false; }
            let mid = match row.mid {
                Value::String(id) => Some(id),
                Value::Null => None,
                _ => return false,
            };
            let doc = document_key(owner, folder, id, &mid, row.bytes, Some(revision.epoch));
            if row.doc != doc || (row.bytes > 0 && !complete_file(&dir.join(doc), row.bytes)) { return false; }
            previous = uid;
            count += 1;
        }
    }
    count==revision.total && json_file(&state).as_ref()==Some(&base) &&
        !pending_transfer(dir,folder).exists()
}

struct HistoryScan {
    folder: String,
    revision: HistoryRevision,
    next: u32,
}

// Swipe previews use only existing, revision-bound IMAP files. Never bind a
// client, repair permissions, install reader handles or flush pending flags.
pub(super) fn peek(request: &Value) -> Result<Value, &'static str> {
    let owner = account(&request["owner"]).ok_or(STALE)?;
    let folder = request["folderKey"].as_str().filter(|s| !s.is_empty()).ok_or(STALE)?;
    let root = cache_root(request)?;
    let dir = root.join(key(&owner));
    for path in [&root, &dir] {
        let meta = path.symlink_metadata().map_err(|_| MISS)?;
        if !meta.is_dir() { return Err(MISS); }
        #[cfg(unix)]
        if directory_needs_mode_repair(&meta, effective_uid()).unwrap_or(true) { return Err(MISS); }
    }
    // Confirm folder membership without materializing a second page of messages
    // or deriving unified folder labels. Swipe never falls back to another page.
    #[derive(serde::Deserialize)]
    struct Directory {
        owner: Value,
        folders: Vec<Value>,
        #[serde(rename = "rows")]
        _rows: Vec<serde::de::IgnoredAny>,
    }
    let number = request["number"].as_u64().and_then(|n| u32::try_from(n).ok())
        .filter(|n| *n > 0).ok_or(STALE)?;
    {
        let latest: Directory = serde_json::from_slice(&read(&dir.join("page")).ok_or(MISS)?)
            .map_err(|_| MISS)?;
        if latest.owner != owner || !latest.folders.iter().any(|f| f["key"] == folder) {
            return Err(MISS);
        }
    }
    let page = stored_page(&dir, &owner, folder, number).ok_or(MISS)?;
    let epoch = page["uidValidity"].as_u64().and_then(|v| u32::try_from(v).ok()).ok_or(STALE)?;
    if epoch == 0 || page["revision"][0] != epoch || page["number"] != request["number"] ||
        pending_transfer(&dir, folder).exists() {
        return Err(STALE);
    }
    let uid = request["key"].as_str().and_then(|s| s.strip_prefix(&format!("imap:{epoch}:")))
        .filter(|s| s.parse::<u32>().is_ok_and(|n| n > 0)).ok_or(STALE)?;
    let mut rows = page["rows"].as_array().ok_or(STALE)?.iter().filter(|r| r["key"] == request["key"]);
    let row = rows.next().ok_or(MISS)?;
    let mid = row["mid"].as_str().map(str::to_owned);
    let bytes = row["bytes"].as_u64().ok_or(STALE)?;
    if rows.next().is_some() || row["doc"] != document_key(&owner, folder, uid, &mid, bytes, Some(epoch)) {
        return Err(STALE);
    }
    let (letter, _) = Cache::read_original(&dir, row, true)?;
    if pending_transfer(&dir, folder).exists() ||
        json_file(&folder_state(&dir, folder)).as_ref() != page.get("revision") {
        return Err(STALE);
    }
    Ok(json!({"owner":{"host":owner[0],"user":owner[1]},"folderKey":folder,"key":row["key"],
        "number":page["number"],"body":letter.text.chars().take(16384).collect::<String>()}))
}

// A UID can move between pages. Reclaim only a retired namespace or a
// UID proved absent inside this freshly selected, complete sequence window.
fn retire_originals(dir: &Path, owner: &Value, account: &Account, old: &Value) {
    let Some(epoch) = old["uidValidity"].as_u64().and_then(|n| u32::try_from(n).ok()) else { return };
    let Some(rows) = old["rows"].as_array() else { return };
    let folder = &account.folders[account.folder].id;
    let prefix = format!("imap:{epoch}:");
    let low = if account.older() { account.rows.last().and_then(|r| r.id.parse().ok()).unwrap_or(u32::MAX) } else { 0 };
    let high = if account.newer() { account.rows.first().and_then(|r| r.id.parse().ok()).unwrap_or(0) } else { u32::MAX };
    for row in rows {
        let Some(uid) = row["key"].as_str().and_then(|s| s.strip_prefix(&prefix)) else { continue };
        let Some(size) = row["bytes"].as_u64() else { continue };
        if account.uid_validity() == Some(epoch) && (!uid.parse::<u32>().is_ok_and(|id| (low..=high).contains(&id))
            || account.rows.iter().any(|r| r.id == uid)) { continue; }
        let mid = row["mid"].as_str().map(str::to_owned);
        let doc = document_key(owner, folder, uid, &mid, size, Some(epoch));
        if row["doc"] == doc {
            let path = dir.join(doc);
            let _ = fs::remove_file(path.with_extension("length"));
            let _ = fs::remove_file(path);
        }
    }
}

mod unified;
pub(crate) use unified::label_folders;
use unified::snapshot;
pub use unified::unified;

// The only writer holds this descriptor across history turns. Never resume
// from an arbitrary .part file left on disk after a crash or account change.
struct PartialBody {
    path: PathBuf,
    target: PathBuf,
    file: fs::File,
    offset: u64,
}

impl Drop for PartialBody {
    fn drop(&mut self) { let _ = fs::remove_file(&self.path); }
}

impl PartialBody {
    fn create(target: PathBuf) -> io::Result<Self> {
        use ring::rand::{SecureRandom, SystemRandom};
        let mut nonce = [0; 16];
        SystemRandom::new().fill(&mut nonce).map_err(|_| io::ErrorKind::Other)?;
        let path = target.with_extension(format!("{:032x}.part", u128::from_le_bytes(nonce)));
        let mut options = OpenOptions::new();
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let file = options.write(true).create_new(true).open(&path)?;
        Ok(Self { path, target, file, offset: 0 })
    }

    fn publish(self) -> io::Result<()> {
        let disk = self.path.symlink_metadata()?;
        if !disk.is_file() || disk.len() != self.offset { return Err(io::ErrorKind::InvalidData.into()); }
        #[cfg(unix)]
        {
            use std::os::unix::fs::MetadataExt;
            let file = self.file.metadata()?;
            if file.dev() != disk.dev() || file.ino() != disk.ino() { return Err(io::ErrorKind::InvalidData.into()); }
        }
        fs::rename(&self.path, &self.target)
    }
}

// Only inert text and headers from the prefix. Never expose a truncated
// original, a partial attachment, or reply actions based on a fragment.
fn large_preview(path: &Path, size: u64, mid: Option<&str>) -> Option<Letter> {
    let file = open_snapshot(path).ok()?;
    let meta = file.metadata().ok()?;
    if !meta.is_file() || meta.len() != size { return None; }
    let mut prefix = Vec::new();
    file.take(256 * 1024).read_to_end(&mut prefix).ok()?;
    mail_backend::mail_file::headers_projection(&prefix)?;
    let mut letter = mail_backend::mail_file::read(&prefix)?;
    if mid.is_some_and(|id| id != letter.message_id) { return None; }
    letter.attachments.clear();
    letter.blocks = Default::default();
    letter.reply_address = None;
    letter.responsive = false;
    letter.text = format!("Preview only. The original exceeds 32 MiB.\n\n{}", letter.text);
    Some(letter)
}

#[derive(Default)]
pub struct Cache {
    partial: Option<PartialBody>,
    history_scan: Option<HistoryScan>,
    root: Option<PathBuf>,
    draft_root: Option<PathBuf>,
    draft_anchor: Option<PathBuf>,
    id: Value,
    dir: Option<PathBuf>,
    pub page: Option<Value>,
}

impl Cache {
    // The parked connection becomes the sole writer of the in-progress range.
    pub(super) fn parked(&mut self) -> Self {
        Self {
            partial: self.partial.take(),
            history_scan: self.history_scan.take(),
            root: self.root.clone(), draft_root: self.draft_root.clone(), draft_anchor: self.draft_anchor.clone(),
            id: self.id.clone(), dir: self.dir.clone(), page: self.page.clone(),
        }
    }

    pub(super) fn same_root(&self, other: &Self) -> bool {
        self.root.is_some() && self.root == other.root && self.draft_root == other.draft_root
    }

    #[cfg(not(target_os = "android"))]
    pub(crate) fn cached_accounts(&self) -> Vec<Value> {
        let mut owners = Vec::new();
        if let Some(entries) = self.root.as_ref().and_then(|root| fs::read_dir(root).ok()) {
            for entry in entries.flatten() {
                if !entry.file_type().is_ok_and(|ty| ty.is_dir()) { continue; }
                let Some(mut page) = json_file(&entry.path().join("page")) else { continue };
                let owner = page["owner"].take();
                if owner[0].is_string() && owner[1].is_string() && owner[0] != "maildir"
                    && entry.file_name() == std::ffi::OsStr::new(&key(&owner)) {
                    owners.push(owner);
                }
            }
        }
        owners.sort_by_key(Value::to_string);
        owners
    }

    #[cfg(not(target_os = "android"))]
    pub(crate) fn login_location(&self) -> Option<(PathBuf, &Value)> {
        let path = self.draft_root.as_ref()?.with_file_name("logins-v1");
        super::drafts::validate_chain(self.draft_anchor.as_ref()?, &path).ok()?;
        Some((path, &self.id))
    }

    pub(crate) fn mailbox_address(&self) -> &str {
        self.id.get(1).and_then(Value::as_str).unwrap_or_default()
    }

    /// Internal owner check for the provider identity actor. No record,
    /// credential or filesystem path is returned; no cache read or write.
    pub(crate) fn admits_provider_account(&self, host:&str,user:&str)->bool{
        self.dir.is_some() && self.id==identity(host,user)
    }

    /// Exact current account and the separate app-configured durable data
    /// root. Never place irreversible enrollment tombstones in the evictable
    /// CacheLocation or an account directory removed by forget-cache.
    /// Read-only; the real control store pins the root before any transaction.
    #[cfg(unix)]
    pub(crate) fn control_data_root(&self,host:&str,user:&str)->Option<(&Path,&Path)>{
        if !self.admits_provider_account(host,user){return None;}
        let cache=self.root.as_deref()?;
        let anchor=self.draft_anchor.as_deref()?;
        let drafts=self.draft_root.as_deref()?;
        if drafts.file_name()?.to_str()!=Some("bettermail-drafts-v1"){return None;}
        let data=drafts.parent()?;
        if !data.starts_with(anchor)||data.starts_with(cache){return None;}
        super::drafts::validate_chain(anchor,&data.join(crate::centeral_records::OWNED_CONTROL_DIR)).ok()?;
        Some((anchor,data))
    }

    pub(crate) fn draft_owner(&self)->Option<Value>{
        if self.draft_root.is_none() || self.draft_anchor.is_none(){return None;}
        Some(json!({"host":self.id.get(0)?.as_str()?,"user":self.id.get(1)?.as_str()?}))
    }

    // Drafts are deliberate local user data, not evictable mailbox cache.
    // The caller must prove the exact currently admitted owner, never a
    // credential record or arbitrary filesystem location.
    pub(crate) fn draft_context(&self, request: &Value) -> Result<(PathBuf, PathBuf, &Value), &'static str> {
        if self.id.is_null() || account(&request["owner"]).as_ref() != Some(&self.id) {
            return Err("Draft account changed. Reopen the account.");
        }
        if request.get("dataPath").is_some() || request.get("dataAnchor").is_some() || request["path"].as_str().is_some_and(|path| !path.is_empty()) {
            return Err("Draft storage is configured by the application");
        }
        Ok((self.draft_anchor.clone().ok_or("Local drafts unavailable")?, self.draft_root.clone().ok_or("Local drafts unavailable")?, &self.id))
    }

    pub fn close(&mut self) {
        self.partial = None;
        self.history_scan = None;
        self.id = Value::Null;
        self.page = None;
        self.dir = None;
    }

    pub fn bind(&mut self, id: Value) {
        self.close();
        self.id = id;
        if let Some(root) = &self.root {
            let dir = root.join(key(&self.id));
            if private_dir(&dir).is_ok() {
                self.dir = Some(dir);
            }
        }
    }

    pub fn open(&mut self, request: &Value) -> Result<Value, &'static str> {
        let root = cache_root(request)?;
        // Only the initial cache configuration establishes a durable data
        // location. Subsequent account opens may repeat but cannot retarget it.
        // The Qt caller supplies AppDataLocation, not CacheLocation; Android
        // supplies filesDir and uses a separate cache subdirectory.
        let configured = match (request.get("dataAnchor"), request.get("dataPath")) {
            (Some(Value::String(anchor)), Some(Value::String(path))) => {
                let anchor = Path::new(anchor);
                let data = Path::new(path);
                let valid = |p: &Path| p.is_absolute() && !p.components().any(|part| matches!(part, std::path::Component::ParentDir));
                if !valid(anchor) || !valid(data) || !data.starts_with(anchor) || data.starts_with(&root) ||
                    !anchor.symlink_metadata().is_ok_and(|meta|meta.is_dir()) {
                    return Err("Invalid local draft data location");
                }
                let drafts = data.join("bettermail-drafts-v1");
                super::drafts::validate_chain(anchor,&drafts).map_err(|_|"Invalid local draft data location")?;
                Some((anchor.to_owned(),drafts))
            }
            (None,None) => None,
            _ => return Err("Invalid local draft data location"),
        };
        if let Some((anchor,path)) = &configured {
            if self.root.is_some() && (self.draft_root.as_ref()!=Some(path) || self.draft_anchor.as_ref()!=Some(anchor)) {
                return Err("Local draft data location cannot change");
            }
        }
        private_dir(&root).map_err(|_| "Cache unavailable")?;
        if self.root.is_none() {
            if let Some((anchor,path))=configured {self.draft_anchor=Some(anchor);self.draft_root=Some(path);}
        }
        self.close();
        self.root = Some(root.clone());
        let id = if request["id"].is_null() {
            json_file(&root.join("latest"))
        } else {
            account(&request["id"])
        };
        if let Some(id) = id {
            self.bind(id);
            if let Some(dir) = &self.dir {
                if let Some(mut page) = snapshot(dir, &self.id, &request["changes"]) {
                    let mut budget = MAX_BYTES;
                    previews::restore(dir, &self.id, &mut page, &mut budget);
                    self.page = Some(page.clone());
                    return Ok(page);
                }
            }
        }
        Ok(json!({"empty":true}))
    }

    pub fn navigate(&mut self, action: &str, req: &Value) -> Result<Value, &'static str> {
        let current = self.page.as_ref().ok_or(MISS)?;
        let index = if action == "folder" {
            &req["id"]
        } else {
            &current["folder"]
        };
        let folder = current["folders"][index.as_u64().ok_or(MISS)? as usize]["key"]
            .as_str()
            .ok_or(MISS)?;
        if action == "older" && current["older"] == false { return Err(MISS); }
        let number = page_number(current, action);
        let dir = self.dir.as_ref().ok_or(MISS)?;
        let mut view = stored_page(dir, &self.id, folder, number).ok_or(MISS)?;
        if action != "folder" && (current["uidValidity"] != view["uidValidity"] ||
            current["revision"] != view["revision"]) { return Err(MISS); }
        view["folders"] = current["folders"].clone();
        view["folder"] = index.clone();
        let mut budget = MAX_BYTES;
        previews::restore(dir, &self.id, &mut view, &mut budget);
        self.page = Some(view.clone());
        Ok(view)
    }

    pub fn forget(&mut self, record: &Value) -> Result<bool, &'static str> {
        let id = account(record).ok_or("Invalid account")?;
        if let Some(root) = &self.root {
            let latest = root.join("latest");
            if json_file(&latest).as_ref() == Some(&id) {
                let _ = fs::remove_file(latest);
            }
            let dir = root.join(key(&id));
            if dir.exists() {
                fs::remove_dir_all(dir).map_err(|_| "Could not clear cache")?;
            }
        }
        let active = self.id == id;
        if active {
            self.close();
        }
        Ok(active)
    }

    // A new IMAP connection has no in-memory snippets. Carry only the same
    // account, folder, UIDVALIDITY, UID and envelope across reconnects.
    pub fn restore_previews(&self, account: &Account, view: &mut Value) {
        let (Some(dir), Some(epoch), Some(rows)) =
            (&self.dir, account.uid_validity(), view["rows"].as_array_mut()) else { return };
        if !rows.iter().any(previews::missing) { return; }
        let folder = &account.folders[account.folder].id;
        let disk = json_file(&page_file(dir, folder, account.page));
        for old in disk.iter().chain(self.page.iter()) {
            if old["owner"] != self.id || old["uidValidity"] != epoch ||
                old["folders"][old["folder"].as_u64().unwrap_or(u64::MAX) as usize]["key"] != *folder { continue; }
            let Some(saved) = old["rows"].as_array() else { continue };
            // Index only usable previews. Preserve first-match precedence, including
            // the document check below, if a damaged snapshot repeats an envelope.
            let mut previews_by_key = std::collections::HashMap::new();
            for prior in saved {
                let (Some(key), Some(size), Some(Value::Null | Value::String(_))) =
                    (prior["key"].as_str(), prior["bytes"].as_u64(), prior.get("mid")) else { continue };
                if previews::missing(prior) { continue; }
                let mid = prior["mid"].as_str().filter(|s| !s.is_empty());
                previews_by_key.entry((key, size, mid)).or_insert(prior);
            }
            for (i, (row, envelope)) in rows.iter_mut().zip(&account.rows).enumerate() {
                if !previews::missing(row) { continue; }
                let Some(key) = row["key"].as_str() else { continue };
                let mid = envelope.message_id.as_deref().filter(|s| !s.is_empty());
                if let Some(previous) = previews_by_key.get(&(key, envelope.size, mid)) {
                    if account.row_key(i).as_deref() != Some(key) { continue; }
                    let doc = document_key(&self.id, folder, &envelope.id, &envelope.message_id, envelope.size, Some(epoch));
                    if previous["doc"] != doc { continue; }
                    if let Some(text) = previous["preview"].as_str() {
                        row["preview"] = Value::String(text.chars().take(181).collect());
                    }
                }
            }
        }
        // A delivery or deletion can shift a row from a different page.
        // Derive the exact document from the live envelope, never its index.
        let mut budget = MAX_BYTES;
        for (i, (row, envelope)) in rows.iter_mut().zip(&account.rows).enumerate() {
            if !previews::missing(row) || account.row_key(i).as_deref() != row["key"].as_str() { continue; }
            let doc = document_key(&self.id, folder, &envelope.id, &envelope.message_id, envelope.size, Some(epoch));
            if let Some(text) = previews::extract(dir.join(doc), envelope.size, envelope.message_id.as_deref(), &mut budget) {
                row["preview"] = Value::String(text);
            }
        }
    }

    pub fn warm(&self, account: &mut Account) {
        let _ = self.download(account, false);
    }

    pub(crate) fn large_pending(&self, account: &Account) -> bool {
        self.missing_large(account).next().is_some()
    }

    fn missing_large<'a>(&'a self, account: &'a Account) -> impl Iterator<Item = (usize, PathBuf)> + 'a {
        account.rows.iter().enumerate().filter_map(move |(i, row)| {
            if row.size <= MAX_BYTES as u64 { return None; }
            let folder = &account.folders[account.folder].id;
            let path = self.dir.as_ref()?.join(document_key(&self.id, folder, &row.id, &row.message_id,
                row.size, Some(account.uid_validity()?)));
            (!complete_file(&path, row.size)).then_some((i, path))
        })
    }

    fn download_range(&mut self, account: &mut Account, index: usize, target: PathBuf) -> Result<bool, &'static str> {
        let mut part = match self.partial.take() {
            Some(part) if part.target == target => part,
            _ => PartialBody::create(target).map_err(|_| "Cannot create message file")?,
        };
        part.offset = account.peek_range(index, part.offset, &part.file)?;
        if part.offset == account.rows[index].size {
            part.publish().map_err(|_| "Cannot save message file")?;
            Ok(false)
        } else {
            self.partial = Some(part);
            Ok(true)
        }
    }

    pub fn backfill(&mut self, account: &mut Account, page: u32) -> Result<Value, &'static str> {
        let (Some(dir), Some(_)) = (self.dir.clone(), account.uid_validity()) else { return Ok(json!({"next":null})); };
        let folder=account.folders[account.folder].id.clone();
        let receipt=history_receipt(&dir,&folder);
        // Android and desktop can start history at page two after warming
        // page one. The final full validation still requires that first
        // page and its originals to match the same server revision.
        let warmed = page == 2 && account.page == 1 && self.history_scan.is_none()
            && account.selected_history_revision().is_some();
        let completed = if page == 1 || warmed {
            json_file(&receipt).as_ref().and_then(parse_history_revision)
                .filter(|&r| !warmed || account.selected_history_revision() == Some(r))
                .filter(|&r| complete_history_cache(&dir, &self.id, &folder, r))
                .map(|revision| (revision, self.id.clone()))
        } else { None };
        let state = folder_state(&dir, &folder);
        let before = read(&state);
        let mut observed=None;
        let result = account.history_page(page, |revision| {
            let (expected, owner) = completed?;
            if expected != revision || pending_transfer(&dir, &folder).exists() { return None; }
            // Reopen page one after SELECT so a concurrent cache refresh
            // cannot supply patches belonging to a different revision.
            let first = stored_page(&dir, &owner, &folder, 1)?;
            if first["historyRevision"] != history_revision_json(revision) { return None; }
            if warmed { return Some(Ok(json!({"next":null}))); }
            let patches: Vec<_> = first["rows"].as_array()?.iter()
                .filter(|row| !previews::missing(row)).map(|row|
                    json!({"key":row["key"],"preview":row["preview"],
                        "mid":row["mid"],"size":row["bytes"]})).collect();
            Some(Ok(json!({"next":null,"previewFolder":folder,"previewRows":patches})))
        }, |history| {
            observed=history.selected_history_revision();
            if page > 1 && history.rows.is_empty() { return Ok(json!({"next":null})); }
            let more = match self.download(history, true)? {
                Some(deferred) => deferred || self.large_pending(history),
                None => {
                    let (first, another) = {
                        let mut large = self.missing_large(history);
                        (large.next(), large.next().is_some())
                    };
                    match first {
                        Some((i, path)) => self.download_range(history, i, path)? || another,
                        None => false,
                    }
                }
            };
            let mut view = crate::live::route(&mut Default::default(), self, history, "resume", &Value::Null)?;
            self.restore_previews(history, &mut view);
            // Another session may have refreshed while FETCH was on the wire.
            if read(&state) != before { return Err(STALE); }
            self.save(history, &view, "backfill").map_err(|_| "Cannot save history")?;
            let next = if more { Some(page) } else { history.older().then(|| page + 1) };
            let mut reply = json!({"next":next});
            // A backfill never owns the reader. Only patch matching rows.
            if page == 1 {
                let patches = history.rows.iter().enumerate().filter_map(|(i, envelope)| {
                    let row = &view["rows"][i];
                    if previews::missing(row) { return None; }
                    Some(json!({"key":row["key"], "preview":row["preview"],
                        "mid":envelope.message_id, "size":envelope.size}))
                }).collect();
                reply["previewFolder"] = json!(history.folders[history.folder].id);
                reply["previewRows"] = Value::Array(patches);
            }
            Ok(reply)
        }).and_then(|r| r);
        if !result.as_ref().is_ok_and(|r| r["next"] == page) { self.partial = None; }
        if let (Ok(reply),Some(revision))=(&result,observed) {
            if page == 1 || (warmed && account.selected_history_revision() == Some(revision)) {
                self.history_scan = Some(HistoryScan { folder: folder.clone(), revision, next: page });
            }
            let matching=self.history_scan.as_ref().is_some_and(|scan|
                scan.folder==folder&&scan.revision==revision&&scan.next==page);
            if matching {
                if reply["next"]==page { /* same page's deferred original */ }
                else if reply["next"].as_u64()==Some(u64::from(page)+1) {
                    if let Some(scan)=&mut self.history_scan { scan.next=page+1; }
                } else if reply["next"].is_null()&&page==revision.pages() {
                    self.history_scan=None;
                    // Every completed page used this exact revision. Confirm
                    // once more after the final literal and before publishing.
                    if complete_history_cache(&dir,&self.id,&folder,revision) &&
                        account.probe_history_revision().ok().flatten()==Some(revision) &&
                        json_file(&state).as_ref()==Some(&base_history_revision_json(revision)) &&
                        !pending_transfer(&dir,&folder).exists() {
                        let bytes=serde_json::to_vec(&history_revision_json(revision)).map_err(|_|"Cannot save history")?;
                        if !matches_snapshot(&receipt,&bytes) {
                            // The receipt is only an optimization; cache data
                            // remains valid if its tiny metadata write fails.
                            let _=write(&receipt,&bytes);
                        }
                    }
                } else { self.history_scan=None; }
            } else { self.history_scan=None; }
        } else { self.history_scan=None; }
        result
    }

    fn download(&self, account: &mut Account, history: bool) -> Result<Option<bool>, &'static str> {
        let Some(epoch) = account.uid_validity() else { return Ok(None) };
        let folder = account.folders[account.folder].id.clone();
        let paths: Vec<_> = account.rows.iter().map(|row| self.dir.as_ref().map(|dir|
            dir.join(document_key(&self.id, &folder, &row.id, &row.message_id, row.size, Some(epoch)))
        )).collect();
        let missing: Vec<_> = account.rows.iter().enumerate().filter_map(|(i, row)| {
            if history && (row.size == 0 || row.size > MAX_BYTES as u64) { return None; }
            if paths[i].as_ref().is_some_and(|p| complete_file(p, row.size)) { return None; }
            if let (Some(path), Some(raw)) = (&paths[i], account.cached(i)) {
                if raw.len() as u64 == row.size && write_limited(path, raw, MAX_BYTES).is_ok() { return None; }
            }
            Some(i)
        }).collect();
        if missing.is_empty() { return Ok(None); }
        let sizes: Vec<_> = account.rows.iter().map(|row| row.size).collect();
        let deferred = account.warm_page(&missing, history, |i, raw| {
            if let Some(path) = &paths[i] {
                let _ = save_body(path, raw, sizes[i]);
            }
        });
        // Only repeat a page if all attempted literals reached disk. A
        // missing UID, short FETCH or full disk must not spin the worker.
        if history && missing.iter().filter(|&&i| !paths[i].as_ref().is_some_and(|p|
            complete_file(p, account.rows[i].size))).count() != deferred {
            return Err("Cannot download history");
        }
        Ok(Some(deferred > 0))
    }

    // Keep offline rows readable until a fresh page confirms the transfer.
    pub fn pending_transfer(&self, folder: &str) {
        if let Some(dir) = &self.dir {
            let _ = write(&pending_transfer(dir, folder), b"1");
        }
    }

    pub fn save(&self, account: &mut Account, view: &Value, action: &str) -> io::Result<()> {
        let disk_only = account.disk_only.take();
        if !account.selection_valid() || (account.history_changed && action != "backfill") { return Ok(()); }
        let (Some(root), Some(dir)) = (&self.root, &self.dir) else {
            return Ok(());
        };
        let mut added = false;
        let mut rows = view["rows"].clone();
        for (i, row) in account.rows.iter().enumerate() {
            let doc=document_key(&self.id,&account.folders[account.folder].id,&row.id,&row.message_id,
                row.size,account.uid_validity());
            rows[i]["doc"] = json!(doc);
            rows[i]["mid"] = json!(row.message_id);
            rows[i]["bytes"] = json!(row.size);
            if action == "warm" || view["selected"].as_u64() == Some(i as u64) {
                if let Some(raw) = account.cached(i).or_else(|| {
                    disk_only
                        .as_ref()
                        .filter(|(id, _)| *id == i)
                        .map(|(_, raw)| raw.as_slice())
                }) {
                    let file = dir.join(&doc);
                    if !complete_file(&file, row.size) && raw.len() as u64 == row.size && raw.len() <= MAX_BYTES {
                        write_limited(&file, raw, MAX_BYTES)?;
                        added = true;
                    }
                }
            }
        }
        let mut page = json!({"cached":true,"live":false,"owner":self.id,
            "folders":view["folders"],"folder":view["folder"],"selected":null,"trash":view["trash"],
            "number":account.page,"accountCounts":view["accountCounts"],"older":view["older"],"newer":view["newer"],
            "body":"","rich":null,"files":[],"reply":false,"status":"Offline"});
        page["rows"] = rows;
        let folder = &account.folders[account.folder];
        let path = page_file(dir, &folder.id, account.page);
        let current = dir.join("page");
        if let Some(epoch) = account.uid_validity() {
            page["uidValidity"] = json!(epoch);
            // Existing navigation/offline ownership depends only on the
            // sequence namespace. A flag-only MODSEQ change must not make
            // unrefreshed but readable cached pages disappear.
            page["revision"]=json!([epoch,folder.total,account.uid_next]);
            if let Some(revision)=account.selected_history_revision().filter(|revision|
                revision.epoch==epoch && Some(u64::from(revision.total))==folder.total &&
                Some(revision.next)==account.uid_next) {
                page["historyRevision"]=history_revision_json(revision);
            }
            let state = folder_state(dir, &folder.id);
            let revision = serde_json::to_vec(&page["revision"])?;
            let changed = !matches_snapshot(&state, &revision);
            if changed && matches!(action, "warm" | "read" | "seen" | "star") && state.exists() {
                return Ok(());
            }
            let bytes = serde_json::to_vec(&page)?;
            if !matches_snapshot(&path, &bytes) {
                let previous = json_file(&path);
                write(&path, &bytes)?;
                if let Some(old) = previous { retire_originals(dir, &self.id, account, &old); }
            }
            if changed { write(&state, &revision)?; }
            if account.page == 1 && !matches!(action, "warm" | "read" | "seen" | "star" | "batch") {
                let _ = fs::remove_file(pending_transfer(dir, &folder.id));
            }
            if action == "backfill" { return Ok(()); }
            if !matches_snapshot(&current, &bytes) { write(&current, &bytes)?; }
        } else {
            let bytes = serde_json::to_vec(&page)?;
            added |= !path.exists();
            // The local Maildir trim policy uses the selected page's mtime.
            if !matches_snapshot(&current, &bytes) {
                write(&path, &bytes)?;
                write(&current, &bytes)?;
            } else if !matches_snapshot(&path, &bytes) {
                write(&path, &bytes)?;
            }
        }
        if !matches!(action, "warm" | "read" | "seen" | "star") {
            let latest = root.join("latest");
            let owner = serde_json::to_vec(&self.id)?;
            if !matches_snapshot(&latest, &owner) {
                write(&latest, &owner)?;
            }
        }
        // Only local Maildir snapshots can be evicted. IMAP history keeps
        // every page and cannot scan an entire account during navigation.
        if added && account.uid_validity().is_none() {
            trim(dir, &path)?;
        }
        Ok(())
    }

    pub fn live_read(&self, account: &mut Account, i: usize) -> Option<Letter> {
        if !account.selection_valid(){return None;}
        let dir = self.dir.as_ref()?;
        let row = account.rows.get(i)?;
        if account.cached(i).is_some() ||
            (account.uid_validity().is_none() && row.message_id.as_deref().unwrap_or("").is_empty()) {
            return None;
        }
        let doc=document_key(&self.id,&account.folders[account.folder].id,&row.id,&row.message_id,
            row.size,account.uid_validity());
        if row.size > MAX_BYTES as u64 && account.uid_validity().is_some() {
            return large_preview(&dir.join(doc), row.size, row.message_id.as_deref());
        }
        let file = dir.join(doc);
        let raw = read_limited(&file, MAX_BYTES)?;
        if !valid_length(&file, row.size, raw.len() as u64) {
            return None;
        }
        account.decode(i, raw).ok()
    }

    // Internal peer integration only. No filesystem path, remote flags or
    // live account operation can be supplied by a Centeral record or UI.
    #[cfg(unix)]
    fn peer_cache(&self,grant:&crate::centeral_records::MailGrant)->Result<crate::centeral_records::PeerCache,&'static str>{
        if !grant.admits_mailbox(&self.id){return Err(STALE);}
        Ok(crate::centeral_records::PeerCache::new(self.dir.as_ref().ok_or(MISS)?))
    }

    #[cfg(unix)]
    pub(crate) fn peer_receive(&self,grant:&crate::centeral_records::MailGrant,
        route:&crate::centeral_peer_admission::OwnDeviceRoute,event:&Value)->Result<crate::centeral_records::Receipt,&'static str>{
        // Re-admit the currently bound account for each receipt; no reusable
        // account-directory capability crosses an account rebind.
        self.peer_cache(grant)?.receive(grant,route,event)
    }

    #[cfg(unix)]
    pub(crate) fn peer_open(&self,grant:&crate::centeral_records::MailGrant,
        id:&crate::centeral_records::RecordId)->Result<Letter,&'static str>{
        self.peer_cache(grant)?.open_offline(grant,id)
    }

    #[cfg(unix)]
    pub(crate) fn peer_export_cached(&self,grant:&crate::centeral_records::MailGrant,
        route:&crate::centeral_peer_admission::OwnDeviceRoute,index:usize,folder:usize,stable:&str)->Result<Value,&'static str>{
        // Fail before reading any record from a different admitted mailbox.
        if !grant.admits_mailbox(&self.id){return Err(STALE);}
        grant.admit_send(route)?;
        let page=self.page.as_ref().ok_or(MISS)?;
        if page["owner"]!=self.id||page["cached"]!=true||page["live"]!=false||page["folder"].as_u64()!=Some(folder as u64){return Err(STALE);}
        let epoch=page["uidValidity"].as_u64().and_then(|v|u32::try_from(v).ok()).filter(|v|*v>0).ok_or(STALE)?;
        let row=page["rows"].get(index).ok_or(STALE)?;
        if row["key"].as_str()!=Some(stable){return Err(STALE);}
        let prefix=format!("imap:{epoch}:");
        let uid=stable.strip_prefix(&prefix).and_then(|s|s.parse::<u32>().ok()).filter(|v|*v>0).ok_or(STALE)?;
        if stable!=format!("imap:{epoch}:{uid}"){return Err(STALE);}
        let folder_key=page["folders"][folder]["key"].as_str().ok_or(STALE)?;
        let id=crate::centeral_records::RecordId::imap(folder_key,epoch,uid)?;
        let mid=match row.get("mid"){Some(Value::Null)=>None,Some(Value::String(v))=>Some(v.clone()),_=>return Err(STALE)};
        let bytes=row["bytes"].as_u64().ok_or(STALE)?;
        let doc=document_key(&self.id,folder_key,&uid.to_string(),&mid,bytes,Some(epoch));
        if row["doc"].as_str()!=Some(doc.as_str()){return Err(STALE);}
        // No arbitrary cache filename, symlink/FIFO replacement, unbounded
        // export or stale per-folder UID namespace. No provider access.
        let raw=crate::centeral_records::read_cached_original(self.dir.as_ref().ok_or(MISS)?,&doc,bytes,&mid)?;
        crate::centeral_records::session_write(grant,route,&id,&raw)
    }

    pub fn offline_read(&self, request: &Value) -> Result<(Value, Letter, Vec<u8>), &'static str> {
        let page = self.page.as_ref().ok_or(STALE)?;
        let (index, letter, raw) = self.read_page(page, request)?;
        let mut view = page.clone();
        view["selected"] = json!(index);
        Ok((view, letter, raw))
    }

    pub fn disconnected_read(&self, account: &Account, request: &Value) -> Result<(Value, Letter, Vec<u8>), &'static str> {
        let folder = &account.folders[account.folder].id;
        let dir = self.dir.as_ref().ok_or(MISS)?;
        let mut page = stored_page(dir, &self.id, folder, account.page).ok_or(MISS)?;
        if page["uidValidity"] != account.uid_validity().ok_or(STALE)? || page["folder"] != account.folder ||
            !(0..account.rows.len()).any(|i| account.row_key(i).as_deref() == request["key"].as_str()) {
            return Err(STALE);
        }
        let mut budget = MAX_BYTES;
        previews::restore(dir, &self.id, &mut page, &mut budget);
        let (index, letter, raw) = self.read_page(&page, request)?;
        page["selected"] = json!(index);
        Ok((page, letter, raw))
    }

    fn read_page(&self, page: &Value, request: &Value) -> Result<(usize, Letter, Vec<u8>), &'static str> {
        if let Some(revision) = page.get("revision") {
            let folder = page["folders"][page["folder"].as_u64().ok_or(STALE)? as usize]["key"].as_str().ok_or(STALE)?;
            if json_file(&folder_state(self.dir.as_ref().ok_or(MISS)?, folder)).as_ref() != Some(revision) {
                return Err(STALE);
            }
        }
        let index = page["rows"].as_array().ok_or(STALE)?.iter()
            .position(|row| row["key"] == request["key"]).ok_or(STALE)?;
        let row = &page["rows"][index];
        if request["folder"] != page["folder"]
            || !request["key"].is_string()
        {
            return Err(STALE);
        }
        let (letter, raw) = Self::read_original(self.dir.as_ref().ok_or(STALE)?, row, page["uidValidity"].is_u64())?;
        Ok((index, letter, raw))
    }

    fn read_original(dir: &Path, row: &Value, imap: bool) -> Result<(Letter, Vec<u8>), &'static str> {
        let doc = row["doc"]
            .as_str()
            .filter(|s| s.len() == 16 && s.bytes().all(|b| b.is_ascii_hexdigit()))
            .ok_or(STALE)?;
        let path = dir.join(doc);
        let size = row["bytes"].as_u64().ok_or(STALE)?;
        if size > MAX_BYTES as u64 && imap {
            let letter = large_preview(&path, size, row["mid"].as_str()).ok_or("Large message preview unavailable")?;
            return Ok((letter, Vec::new()));
        }
        let raw = read_limited(&path, MAX_BYTES).ok_or(MISS)?;
        if !valid_length(&path, size, raw.len() as u64) {
            return Err(STALE);
        }
        let letter = mail_backend::mail_file::read(&raw).ok_or(STALE)?;
        if row["mid"]
            .as_str()
            .is_some_and(|id| id != letter.message_id)
        {
            return Err(STALE);
        }
        Ok((letter, raw))
    }

    pub fn resume(
        &self,
        record: &Value,
        online: &mut Account,
        mut req: Value,
        parked: bool,
    ) -> Result<Value, &'static str> {
        let Some(page) = &self.page else {
            return if req.is_null() {
                if parked { online.refresh()?; }
                Ok(json!({"action":"resume"}))
            } else {
                Err(STALE)
            };
        };
        if account(record).as_ref() != Some(&self.id) || page["owner"] != self.id {
            return Err(STALE);
        }
        let folder = |id: &Value| {
            let old = &page["folders"][id.as_u64().ok_or(STALE)? as usize];
            online
                .folders
                .iter()
                .position(|f| old["key"] == f.id)
                .ok_or(STALE)
        };
        let action = req["action"].as_str().unwrap_or("resume").to_owned();
        let target = folder(if action == "folder" {
            &req["id"]
        } else {
            &page["folder"]
        })?;
        if action == "batch" && matches!(req["path"].as_str(), Some("move" | "copy")) {
            req["changes"]["destination"] = json!(folder(&req["changes"]["destination"])?);
        }
        let number = page_number(page, &action);
        // A parked connection needs a fresh selection before any UID use.
        // A page or folder change already performs that selection itself.
        if parked && target == online.folder && number == online.page {
            online.refresh()?;
        }
        // A refresh can land on page one when the previous window vanished.
        if target != online.folder || number != online.page {
            if action == "refresh" {
                online.refresh_page(target, number)?;
            } else {
                match online.load(target, number) {
                    Err("No older messages") if action != "older" => {
                        if let Err(error) = online.load(target, number.saturating_sub(1).max(1)) {
                            if error != "No older messages" { return Err(error); }
                            online.load(target, 1)?;
                        }
                    }
                    result => result?,
            }
            }
        }
        if matches!(
            action.as_str(),
            "resume" | "refresh" | "folder" | "older" | "newer"
        ) {
            return Ok(json!({"action":"resume"}));
        }
        if req["folder"] != page["folder"] {
            return Err(STALE);
        }
        let keys = match action.as_str() {
            "read" | "seen" | "star" => std::slice::from_ref(&req["key"]),
            "batch" => req["id"].as_array().filter(|v| !v.is_empty()).ok_or(STALE)?.as_slice(),
            _ => return Err("Refresh to reconnect"),
        };
        // Require a matching cached identity before following a shifted page.
        let epoch = online.uid_validity();
        if page["uidValidity"] != json!(epoch) { return Err(STALE); }
        let saved = page["rows"].as_array().ok_or(STALE)?;
        let mut selected = Vec::with_capacity(keys.len());
        for key in keys {
            let old = saved.iter().find(|row| row["key"] == *key).ok_or(STALE)?;
            let uid = if let Some(epoch) = epoch {
                let uid = key.as_str().and_then(|s| s.strip_prefix(&format!("imap:{epoch}:")))
                    .and_then(|s| s.parse::<u32>().ok()).filter(|uid| *uid > 0).ok_or(STALE)?;
                if *key != format!("imap:{epoch}:{uid}") { return Err(STALE); }
                uid
            } else {
                if old["mid"].as_str().is_none_or(str::is_empty) { return Err(STALE); }
                0
            };
            selected.push((uid, old));
        }
        // Newly delivered mail can push the entire selection past the page edge.
        // Never split a batch across pages or apply it to a partial match.
        if epoch.is_some() && online.page == number && online.older() {
            let last = online.rows.last().and_then(|r| r.id.parse::<u32>().ok()).ok_or(STALE)?;
            if selected.iter().all(|(uid, _)| *uid < last) {
                // Unified inbox reads the first page even if the account moves to page two.
                let mut first = crate::live::route(&mut Default::default(), self, online, "resume", &Value::Null)?;
                self.restore_previews(online, &mut first);
                let _ = self.save(online, &first, "resume");
                match online.turn(true) {
                    Err("No older messages") => online.load(target, number)?,
                    result => result?,
                }
                if online.uid_validity() != epoch { return Err(STALE); }
            }
        }
        let mut resolved = 0;
        for (_, old) in selected {
            let Some(index) = (0..online.rows.len()).find(|&i| online.row_key(i).as_deref() == old["key"].as_str()) else {
                return Ok(json!({"action":"resume","stale":true}));
            };
            let row = &online.rows[index];
            if !same_envelope(old, row.size, row.message_id.as_deref()) { return Err(STALE); }
            resolved = index;
        }
        if action != "batch" { req["id"] = json!(resolved); }
        req["folder"] = json!(target);
        Ok(req)
    }
}

#[cfg(test)]
#[test]
fn remote_document_epoch_fences_legacy_cache_and_same_record_is_idempotent(){
    use sha2::{Digest,Sha256};
    let owner=identity("fixture.invalid","reader");
    let mid=Some("same@example.invalid".to_owned());
    let first=document_key(&owner,"INBOX","7",&mid,42,Some(11));
    assert_eq!(first,document_key(&owner,"INBOX","7",&mid,42,Some(11)));
    assert_ne!(first,document_key(&owner,"INBOX","7",&mid,42,Some(22)));
    assert_ne!(first,document_key(&owner,"INBOX","7",&mid,42,None));
    assert_eq!(document_key(&owner,"local","7",&mid,42,None),key((&owner,"local","7",&mid,42u64)));
    // Identical immutable peer bytes have one content receipt; an altered
    // payload under the same provider identity must not be considered equal.
    let raw=b"Subject: synthetic\r\n\r\nbody";
    let same=b"Subject: synthetic\r\n\r\nbody";
    let changed=b"Subject: synthetic\r\n\r\nBODY";
    assert_eq!(Sha256::digest(raw),Sha256::digest(same));
    assert_ne!(Sha256::digest(raw),Sha256::digest(changed));
}

#[cfg(test)]
#[test]
fn offline_epoch_snapshot_opens_exact_immutable_original_without_writes(){
    use sha2::{Digest,Sha256};
    let root=std::env::temp_dir().join(format!("bettermail-uidvalidity-offline-{}",std::process::id()));
    fs::create_dir(&root).unwrap();
    struct Cleanup(PathBuf);
    impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    let _cleanup=Cleanup(root.clone());
    let mut cache=Cache::default();
    let owner=identity("fixture.invalid","reader");
    cache.open(&json!({"path":root.join("cache"),"id":{"host":"fixture.invalid","user":"reader"}})).unwrap();
    let directory=cache.dir.clone().unwrap();
    let raw_a=b"Subject: Same\r\nMessage-ID: <same@example.invalid>\r\nContent-Type: text/plain\r\n\r\nAAA";
    let raw_b=b"Subject: Same\r\nMessage-ID: <same@example.invalid>\r\nContent-Type: text/plain\r\n\r\nBBB";
    assert_eq!(raw_a.len(),raw_b.len());
    let mid=Some(mail_backend::mail_file::read(raw_a).unwrap().message_id);
    assert_eq!(mid,Some(mail_backend::mail_file::read(raw_b).unwrap().message_id));
    let size=raw_a.len() as u64;
    let first=document_key(&owner,"INBOX","7",&mid,size,Some(11));
    let second=document_key(&owner,"INBOX","7",&mid,size,Some(22));
    assert_ne!(first,second);
    let first_path=directory.join(&first);
    let second_path=directory.join(&second);
    write_limited(&first_path,raw_a,MAX_BYTES).unwrap();
    let snapshot=|epoch,doc:&str|json!({"owner":owner,"folder":0,"number":1,"uidValidity":epoch,
        "rows":[{"id":0,"key":format!("imap:{epoch}:7"),"doc":doc,"mid":mid,"bytes":size}]});
    cache.page=Some(snapshot(11,&first));
    let request=|epoch|json!({"action":"read","folder":0,"id":0,"key":format!("imap:{epoch}:7")});
    let before=first_path.metadata().unwrap();
    let (_,a,bytes_a)=cache.offline_read(&request(11)).unwrap();
    let (_,again,bytes_again)=cache.offline_read(&request(11)).unwrap();
    assert!(a.text.contains("AAA")&&again.text.contains("AAA"));
    assert_eq!(Sha256::digest(&bytes_a),Sha256::digest(&bytes_again));
    assert_eq!(bytes_a,raw_a);
    let mut shifted = request(11);
    shifted["id"] = json!(9);
    assert_eq!(cache.offline_read(&shifted).unwrap().0["selected"], 0);
    let after=first_path.metadata().unwrap();
    assert_eq!(before.modified().unwrap(),after.modified().unwrap());
    assert_eq!(before.len(),after.len());
    #[cfg(unix)]{
        use std::os::unix::fs::MetadataExt;
        assert_eq!((before.dev(),before.ino(),before.ctime(),before.ctime_nsec()),
            (after.dev(),after.ino(),after.ctime(),after.ctime_nsec()));
    }
    // Same UID, MID and size, but a new namespace and different actual body.
    // Old offline identity must not graft the previous original.
    write_limited(&second_path,raw_b,MAX_BYTES).unwrap();
    cache.page=Some(snapshot(22,&second));
    assert!(cache.offline_read(&request(11)).is_err());
    let (_,b,bytes_b)=cache.offline_read(&request(22)).unwrap();
    assert!(b.text.contains("BBB"));
    assert_ne!(Sha256::digest(&bytes_a),Sha256::digest(&bytes_b));
    assert_eq!(fs::read(first_path).unwrap(),raw_a);
}

#[cfg(test)]
#[test]
fn maildir_trim_counts_only_unreferenced_originals() {
    let dir = std::env::temp_dir().join(format!("bettermail-trim-{}", std::process::id()));
    fs::create_dir(&dir).unwrap();
    let page = page_file(&dir, "Inbox", 1);
    write(&page, br#"{"rows":[{"doc":"0000000000000000"}]}"#).unwrap();
    let body = |n: usize| dir.join(format!("{n:016x}"));
    let oldest = body(1);
    let marker = oldest.with_extension("length");
    write(&marker, &[1; 8]).unwrap();
    for n in 0..=1 {
        write(&body(n), b"x").unwrap();
        fs::File::open(body(n)).unwrap().set_modified(std::time::UNIX_EPOCH).unwrap();
    }
    let large = fs::File::create(body(2)).unwrap();
    large.set_len(96 * 1024 * 1024 - 1).unwrap();
    trim(&dir, &page).unwrap();
    assert!(oldest.exists() && marker.exists());
    large.set_len(96 * 1024 * 1024).unwrap();
    trim(&dir, &page).unwrap();
    assert!(!oldest.exists() && !marker.exists());
    assert!(body(0).exists() && body(2).exists());

    large.set_len(1).unwrap();
    drop(large);
    write(&page, br#"{"rows":[{},{"doc":"0000000000000000"}]}"#).unwrap();
    for n in 3..=258 { write(&body(n), b"x").unwrap(); }
    trim(&dir, &page).unwrap();
    assert!(body(0).exists());
    assert_eq!((2..=258).filter(|&n| body(n).exists()).count(), 256);
    fs::remove_dir_all(dir).unwrap();
}

#[cfg(test)]
#[test]
fn offline_restart_and_forget() {
    use crate::Client;
    fn call(client: &mut Client, q: Value) -> Value {
        serde_json::from_str(&client.request(&q.to_string())).unwrap()
    }
    let root = std::env::temp_dir().join(format!("bettermail-snapshot-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let source = root.join("mail");
    for part in ["new", "cur", "tmp"] {
        fs::create_dir_all(source.join(part)).unwrap();
        fs::create_dir_all(source.join("Archive").join(part)).unwrap();
    }
    // A large inline image followed by text beyond the rich renderer's input limit,
    // and a separate 10 MiB base64 attachment. Stream the fixture to avoid large copies.
    let mut eml = fs::File::create(source.join("new/1800000001.local")).unwrap();
    eml.write_all(b"Subject: Sample\r\nFrom: demo@example.org\r\nMessage-ID: <1@example.org>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=big\r\n\r\n--big\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Private body</p><img src=\"data:image/png;base64,").unwrap();
    for _ in 0..10240 {
        eml.write_all(&[b'A'; 1024]).unwrap();
    }
    eml.write_all(b"\"><p>Footer beyond limit</p>\r\n--big\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=sample.bin\r\nContent-Transfer-Encoding: base64\r\n\r\n").unwrap();
    let chunk = ("A".repeat(76) + "\r\n").repeat(256);
    for _ in 0..720 {
        eml.write_all(chunk.as_bytes()).unwrap();
    }
    eml.write_all(b"--big--\r\n").unwrap();
    let original_size = eml.metadata().unwrap().len();
    drop(eml);
    for i in 0..51 {
        fs::write(source.join(format!("Archive/new/1800000{i:03}.local")),format!("Subject: Archive {i}\r\nFrom: demo@example.org\r\nMessage-ID: <{i}@example.org>\r\n\r\nArchived")).unwrap();
    }
    let mut client = Client::default();
    let init = json!({"action":"cache","path":root});
    assert_eq!(call(&mut client, init.clone())["empty"], true);
    let page = call(&mut client, json!({"action":"maildir","path":source}));
    let read = json!({"action":"read","folder":page["folder"],"id":0,"key":page["rows"][0]["key"]});
    let opened = call(&mut client, read.clone());
    assert_eq!(opened["original"]["size"], original_size);
    assert!(opened["body"]
        .as_str()
        .unwrap()
        .contains("Private body"));
    let archive = page["folders"]
        .as_array()
        .unwrap()
        .iter()
        .find(|f| f["name"] == "Archive")
        .unwrap();
    let folder = json!({"action":"folder","id":archive["id"]});
    let first = call(&mut client, folder.clone());
    let second = call(&mut client, json!({"action":"older"}));
    assert_eq!(second["newer"], true, "{second}");
    drop(client);
    fs::remove_dir_all(&source).unwrap();
    let mut client = Client::default();
    let page = call(&mut client, init.clone());
    assert_eq!(page["cached"], true);
    assert_eq!(page["number"], 2);
    assert_eq!(page["rows"][0]["key"], second["rows"][0]["key"]);
    assert_eq!(call(&mut client, json!({"action":"older"}))["error"], MISS);
    assert_eq!(
        call(&mut client, json!({"action":"newer"}))["rows"][0]["key"],
        first["rows"][0]["key"]
    );
    assert_eq!(call(&mut client, json!({"action":"older"}))["number"], 2);
    assert_eq!(call(&mut client, folder)["number"], 1);
    let inbox = call(&mut client, json!({"action":"folder","id":read["folder"]}));
    assert_eq!(inbox["rows"][0]["subject"], "Sample");
    let mut stale = read.clone();
    stale["key"] = json!("other");
    assert!(call(&mut client, stale)["error"].is_string());
    let reopened = call(&mut client, read);
    assert_eq!(reopened["original"]["size"], original_size);
    assert!(reopened["body"]
        .as_str()
        .unwrap()
        .contains("Footer beyond limit"));
    assert_eq!(reopened["files"][0]["name"], "sample.bin");
    assert_eq!(reopened["files"][0]["size"], 57 * 256 * 720);
    let mut other = init.clone();
    other["id"] = json!({"host":"maildir","user":"other"});
    assert_eq!(call(&mut client, other)["empty"], true);
    call(
        &mut client,
        json!({"action":"forget-cache","id":{"host":"maildir","user":source}}),
    );
    assert_eq!(call(&mut client, init)["empty"], true);
    fs::remove_dir_all(root).unwrap();
}

#[test]
fn unified_routes_same_uid_across_accounts_without_switching() {
    let root = std::env::temp_dir().join(format!("bettermail-unified-{}", std::process::id()));
    let mut client = crate::Client::default();
    let cache = json!({"action":"cache","path":root});
    client.dispatch(cache.clone()).unwrap();
    let mut ids = vec![json!({"host":"maildir","user":"missing"})];
    for day in 1..=2 {
        let mail = root.join(format!("mail{day}"));
        for part in ["new", "cur", "tmp"] {
            fs::create_dir_all(mail.join(part)).unwrap();
            fs::create_dir_all(mail.join("Archive").join(part)).unwrap();
        }
        fs::write(mail.join("new/1800000001.local"),format!("Subject: Mail {day}\r\nFrom: demo@example.org\r\nDate: {day} Jan 2026 10:00:00 +0000\r\nMessage-ID: <{day}@example.org>\r\n\r\nBody")).unwrap();
        let page = client
            .dispatch(json!({"action":"maildir","path":mail}))
            .unwrap();
        let archive = page["folders"]
            .as_array()
            .unwrap()
            .iter()
            .find(|f| f["name"] == "Archive")
            .unwrap();
        client
            .dispatch(json!({"action":"folder","id":archive["id"]}))
            .unwrap();
        // Synthetic scalar server receipt on the latest (Archive) page;
        // the cached Inbox page has only one row and no matching count.
        let owner = identity("maildir", &mail.to_string_lossy());
        let latest = root.join("bettermail-v1").join(key(&owner)).join("page");
        let mut metadata = json_file(&latest).unwrap();
        metadata["accountCounts"] = json!({"scope":"inbox-and-declared-starred","unread":day * 79,"starred":day * 7,"observedAtMillis":1234});
        write(&latest, &serde_json::to_vec(&metadata).unwrap()).unwrap();
        ids.push(json!({"host":"maildir","user":mail}));
    }
    let all = client
        .dispatch(json!({"action":"unified","path":root,"id":ids}))
        .unwrap();
    assert_eq!(all["unreadOnPage"], 2);
    assert!(all["unread"].is_null());
    assert_eq!(all["accountCounts"].as_array().unwrap().len(), 3);
    assert!(all["accountCounts"][0]["counts"].is_null());
    assert_eq!(all["accountCounts"][1]["counts"]["unread"], 79);
    assert_eq!(all["accountCounts"][2]["counts"]["starred"], 14);
    assert_eq!(all["accountCounts"][2]["counts"]["observedAtMillis"], 1234);
    assert_eq!(all["rows"][0]["accountIndex"], 2);
    assert_eq!(all["rows"][1]["accountIndex"], 1);
    let active = client.dispatch(json!({"action":"refresh"})).unwrap();
    assert_eq!(active["rows"], json!([]));
    for (i, row) in all["rows"].as_array().unwrap().iter().enumerate() {
        let mut request = cache.clone();
        request["id"] = ids[row["accountIndex"].as_u64().unwrap() as usize].clone();
        request["changes"] = json!({"inbox":true});
        let page = client.dispatch(request).unwrap();
        let entry = &all["accountCounts"][row["accountIndex"].as_u64().unwrap() as usize];
        assert_eq!(entry["index"], row["accountIndex"]);
        assert_eq!(entry["folders"], page["folders"]);
        assert_eq!(entry["folder"], row["folder"]);
        assert_eq!(row["id"], i);
        assert_eq!(row["sourceId"], 0);
        assert_eq!(row["folder"], page["folder"]);
        assert_eq!(row["key"], page["rows"][0]["key"]);
        assert_eq!(row["subject"], page["rows"][0]["subject"]);
    }
    fs::remove_dir_all(root).unwrap();
}

#[cfg(test)]
#[test]
fn unchanged_live_snapshots_do_not_replace_cache_files() {
    use std::time::{Duration, UNIX_EPOCH};
    let root = std::env::temp_dir().join(format!("bettermail-cache-idempotent-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    struct Cleanup(PathBuf);
    impl Drop for Cleanup {
        fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
    }
    let _cleanup = Cleanup(root.clone());
    let source = root.join("mail");
    let cache = root.join("cache");
    for part in ["new", "cur", "tmp"] {
        fs::create_dir_all(source.join(part)).unwrap();
        fs::create_dir_all(source.join("Archive").join(part)).unwrap();
    }
    fs::write(source.join("new/1800000001.local"),
        b"Subject: Synthetic\r\nFrom: demo@example.org\r\nMessage-ID: <idempotent@example.org>\r\n\r\nBody").unwrap();
    let mut client = crate::Client::default();
    client.dispatch(json!({"action":"cache","path":cache})).unwrap();
    let page = client.dispatch(json!({"action":"maildir","path":source})).unwrap();
    let root = cache.join("bettermail-v1");
    let owner = identity("maildir", &source.to_string_lossy());
    let dir = root.join(key(&owner));
    let folder = page["folder"].as_u64().unwrap() as usize;
    let current = dir.join("page");
    let hashed = page_file(&dir, page["folders"][folder]["key"].as_str().unwrap(), 1);
    let latest = root.join("latest");
    let sentinel = UNIX_EPOCH + Duration::from_secs(1_234_567);
    let stamp = |p: &Path| {
        fs::File::open(p).unwrap().set_modified(sentinel).unwrap();
        assert_eq!(p.metadata().unwrap().modified().unwrap(), sentinel);
    };
    let unchanged = |p: &Path| assert_eq!(p.metadata().unwrap().modified().unwrap(), sentinel);
    for path in [&current, &hashed, &latest] { stamp(path); }
    #[cfg(unix)]
    let old_inodes = {
        use std::os::unix::fs::MetadataExt;
        [&current, &hashed, &latest].map(|path| path.metadata().unwrap().ino())
    };
    // Maildir warm is a no-op and refresh returns the same visible envelope.
    // Verify the real dispatch-to-persistence path, not just helper return values.
    for action in ["warm", "warm", "refresh"] {
        let actual = client.dispatch(json!({"action":action})).unwrap();
        assert_eq!(actual["rows"], page["rows"]);
        for path in [&current, &hashed, &latest] { unchanged(path); }
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        assert_eq!([&current, &hashed, &latest].map(|path| path.metadata().unwrap().ino()), old_inodes);
    }
    let request = json!({"action":"read","id":0,"folder":folder,"key":page["rows"][0]["key"]});
    let opened = client.dispatch(request.clone()).unwrap();
    assert!(opened["body"].as_str().unwrap().contains("Body"));
    let saved = json_file(&current).unwrap();
    assert_eq!(saved["rows"][0]["read"], true);
    assert_ne!(current.metadata().unwrap().modified().unwrap(), sentinel);
    assert_ne!(hashed.metadata().unwrap().modified().unwrap(), sentinel);
    unchanged(&latest);
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        assert_ne!(current.metadata().unwrap().ino(), old_inodes[0]);
        assert_ne!(hashed.metadata().unwrap().ino(), old_inodes[1]);
        assert_eq!(latest.metadata().unwrap().ino(), old_inodes[2]);
    }
    let body = dir.join(saved["rows"][0]["doc"].as_str().unwrap());
    let body_bytes = fs::read(&body).unwrap();
    for path in [&current, &hashed, &body] { stamp(path); }
    client.dispatch(request).unwrap();
    for path in [&current, &hashed, &latest, &body] { unchanged(path); }
    assert_eq!(fs::read(&body).unwrap(), body_bytes);
    // A same-size but different per-folder snapshot must not be trusted. The
    // current exact snapshot should remain untouched when only its mate is repaired.
    let expected = fs::read(&current).unwrap();
    fs::write(&hashed, vec![b'x'; expected.len()]).unwrap();
    client.dispatch(json!({"action":"warm"})).unwrap();
    assert_eq!(fs::read(&hashed).unwrap(), expected);
    unchanged(&current);
    // Independent eviction must also be repaired; no in-memory 'already saved' flag.
    fs::remove_file(&hashed).unwrap();
    client.dispatch(json!({"action":"warm"})).unwrap();
    assert_eq!(fs::read(&hashed).unwrap(), expected);
    unchanged(&current);
    // Simulate pages added by another session before a newly cached body
    // triggers trim. The active page must not be evicted just because it had
    // no content changes while those other pages were saved.
    stamp(&hashed);
    let mut competing = Vec::new();
    for i in 0..25u64 {
        let page = dir.join(format!("p{i:016x}"));
        if page == hashed { continue; }
        competing.push(page.clone());
        write(&page, b"other page").unwrap();
        if competing.len() == 24 { break; }
    }
    trim(&dir, &hashed).unwrap();
    assert_eq!(fs::read(&hashed).unwrap(), expected);
    unchanged(&hashed);
    assert_eq!(competing.iter().filter(|page| page.exists()).count(), 23);
    for page in competing { if page.exists() { fs::remove_file(page).unwrap(); } }
    // Navigating to a different current page still refreshes the per-folder
    // snapshot recency, even when returning to the same bytes.
    let archive = page["folders"].as_array().unwrap().iter().find(|f| f["name"] == "Archive").unwrap();
    stamp(&hashed);
    client.dispatch(json!({"action":"folder","id":archive["id"]})).unwrap();
    client.dispatch(json!({"action":"folder","id":folder})).unwrap();
    assert_ne!(hashed.metadata().unwrap().modified().unwrap(), sentinel);
    unchanged(&latest);
    // An independent native session can publish a different latest-owner
    // marker. The first client's subsequent refresh must re-admit its own
    // exact owner, without touching the second account's snapshots.
    let another = source.parent().unwrap().join("mail2");
    for part in ["new", "cur", "tmp"] { fs::create_dir_all(another.join(part)).unwrap(); }
    let mut other = crate::Client::default();
    other.dispatch(json!({"action":"cache","path":cache})).unwrap();
    other.dispatch(json!({"action":"maildir","path":another})).unwrap();
    let other_owner = identity("maildir", &another.to_string_lossy());
    assert_eq!(json_file(&latest).unwrap(), other_owner);
    let other_current = root.join(key(&other_owner)).join("page");
    let other_bytes = fs::read(&other_current).unwrap();
    stamp(&other_current);
    client.dispatch(json!({"action":"refresh"})).unwrap();
    assert_eq!(json_file(&latest).unwrap(), owner);
    unchanged(&other_current);
    assert_eq!(fs::read(&other_current).unwrap(), other_bytes);
}

#[cfg(all(test, unix))]
#[test]
fn cache_equality_requires_regular_private_file_and_directory_mode() {
    use std::os::unix::fs::{symlink, MetadataExt, PermissionsExt};
    let root = std::env::temp_dir().join(format!("bettermail-cache-privacy-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    struct Cleanup(PathBuf);
    impl Drop for Cleanup {
        fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
    }
    let _cleanup = Cleanup(root.clone());
    fs::set_permissions(&root, fs::Permissions::from_mode(0o1755)).unwrap();
    private_dir(&root).unwrap();
    assert_eq!(root.metadata().unwrap().permissions().mode() & 0o7777, 0o700);
    let uid = effective_uid();
    let foreign_uid = uid ^ 1;
    let before = root.metadata().unwrap();
    assert_eq!(before.uid(), uid);
    assert!(!directory_needs_mode_repair(&before, uid).unwrap());
    // Inject a distinct effective UID into the exact production policy; no
    // privileged chown or real foreign-owned path is needed to exercise it.
    assert_eq!(directory_needs_mode_repair(&before, foreign_uid).unwrap_err().kind(), io::ErrorKind::PermissionDenied);
    // Cross a filesystem timestamp tick so a redundant chmod would be visible.
    std::thread::sleep(std::time::Duration::from_millis(20));
    private_dir(&root).unwrap();
    let after = root.metadata().unwrap();
    assert_eq!((before.ctime(), before.ctime_nsec()), (after.ctime(), after.ctime_nsec()));
    // Repair an owned inaccessible mode, not merely a readable 0755 mode.
    fs::set_permissions(&root, fs::Permissions::from_mode(0)).unwrap();
    assert_eq!(directory_needs_mode_repair(&root.symlink_metadata().unwrap(), foreign_uid).unwrap_err().kind(), io::ErrorKind::PermissionDenied);
    private_dir(&root).unwrap();
    assert!(!directory_needs_mode_repair(&root.symlink_metadata().unwrap(), uid).unwrap());
    let p = root.join("snapshot");
    let bytes = vec![b'a'; 8192 * 2 + 9];
    write(&p, &bytes).unwrap();
    assert!(matches_snapshot(&p, &bytes));
    let meta = p.symlink_metadata().unwrap();
    assert!(private_snapshot_metadata(&meta, uid));
    assert!(!private_snapshot_metadata(&meta, foreign_uid));
    let mut wrong = bytes.clone();
    wrong[8192] ^= 1;
    assert!(!matches_snapshot(&p, &wrong));
    fs::set_permissions(&p, fs::Permissions::from_mode(0o640)).unwrap();
    assert!(!matches_snapshot(&p, &bytes));
    write(&p, &bytes).unwrap();
    assert!(matches_snapshot(&p, &bytes));
    let link = root.join("linked-snapshot");
    symlink(&p, &link).unwrap();
    assert!(!matches_snapshot(&link, &bytes));
    // Deterministically simulate replacements between metadata proof and
    // open. The guarded open must reject a symlink and must not block on
    // a FIFO without a writer; the descriptor metadata admits neither.
    let race = root.join("snapshot-race");
    write(&race, &bytes).unwrap();
    assert!(private_snapshot_metadata(&race.symlink_metadata().unwrap(), uid));
    fs::remove_file(&race).unwrap();
    symlink(&p, &race).unwrap();
    assert!(open_snapshot(&race).is_err());
    fs::remove_file(&race).unwrap();
    use std::{ffi::CString, os::unix::{ffi::OsStrExt, fs::FileTypeExt}};
    let fifo = CString::new(race.as_os_str().as_bytes()).unwrap();
    // SAFETY: fifo is a live NUL-terminated path in this private fixture.
    assert_eq!(unsafe { libc::mkfifo(fifo.as_ptr(), 0o600) }, 0);
    let fd = open_snapshot(&race).unwrap();
    let fifo_meta = fd.metadata().unwrap();
    assert!(fifo_meta.file_type().is_fifo());
    assert!(!private_snapshot_metadata(&fifo_meta, uid));
    drop(fd);
    assert!(!matches_snapshot(&race, &[]));
    let directory_link = root.join("linked-directory");
    symlink(&root, &directory_link).unwrap();
    assert!(private_dir(&directory_link).is_err());
}

#[cfg(all(test,unix))]
#[test]
fn peer_cache_export_is_exact_bound_mailbox_epoch_and_no_server_mutation(){
    use crate::centeral_peer_admission::{admit_own_device,ProviderOwner,Device,Session,SessionPeer,Target,Purpose,APP_ID,SYNC_PROTOCOL};
    use crate::centeral_records::{MailGrant,RecordId,Receipt};
    fn route(send:bool)->crate::centeral_peer_admission::OwnDeviceRoute{
        let (local,remote)=if send{("desktop","android")}else{("android","desktop")};
        let owner=ProviderOwner{account_public_key:"ab".repeat(32),provider_generation:format!("gen-{local}")};
        let devices=[Device{id:local.into(),current:true,revoked:false},Device{id:remote.into(),current:false,revoked:false}];
        let session=Session{id:"fixture".into(),owner_app:APP_ID.into(),protocol:SYNC_PROTOCOL.into(),target:Target::OwnDevice("android".into()),reliable_stream:true,open:true};
        let peer=SessionPeer{session_id:session.id.clone(),account_public_key:owner.account_public_key.clone(),device_id:remote.into(),initiated_by_local:send};
        admit_own_device(&owner,&owner,&devices,&session,&peer,Purpose::Sync,remote).unwrap()
    }
    let root=std::env::temp_dir().join(format!("bettermail-peer-bridge-{}",std::process::id()));
    fs::create_dir(&root).unwrap();struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    let _cleanup=Cleanup(root.clone());
    let owner=json!({"host":"mail.example.invalid","user":"fixture@example.invalid"});
    let mut source=Cache::default();let mut dest=Cache::default();
    source.open(&json!({"path":root.join("a"),"id":owner})).unwrap();
    dest.open(&json!({"path":root.join("b"),"id":owner})).unwrap();
    let raw=b"From: sender@example.invalid\r\nTo: fixture@example.invalid\r\nSubject: Cache bound fixture\r\nMessage-ID: <fixture@example.invalid>\r\n\r\nOffline, never from a server.";
    let letter=mail_backend::mail_file::read(raw).unwrap();
    let doc=document_key(&source.id,"INBOX","7",&Some(letter.message_id.clone()),raw.len() as u64,Some(9));
    let source_file=source.dir.as_ref().unwrap().join(&doc);write_limited(&source_file,raw,MAX_BYTES).unwrap();
    source.page=Some(json!({"cached":true,"live":false,"owner":source.id,"folder":0,"uidValidity":9,"folders":[{"key":"INBOX"}],"rows":[{"key":"imap:9:7","doc":doc,"bytes":raw.len(),"mid":letter.message_id}]}));
    let a=route(true);let b=route(false);
    let src=MailGrant::established(&a.account_public_key,&a.provider_generation,&a.local_device,&a.remote_device,"mail.example.invalid","fixture@example.invalid",3,true,false,&[22;32]).unwrap();
    let dst=MailGrant::established(&b.account_public_key,&b.provider_generation,&b.local_device,&b.remote_device,"mail.example.invalid","fixture@example.invalid",3,false,true,&[22;32]).unwrap();
    assert!(source.peer_export_cached(&src,&a,0,0,"imap:8:7").is_err());
    assert!(source.peer_export_cached(&src,&a,0,1,"imap:9:7").is_err());
    assert!(source.peer_export_cached(&src,&a,1,0,"imap:9:7").is_err());
    let previous=source.page.as_ref().unwrap().clone();source.page.as_mut().unwrap()["owner"]=json!(["mail.example.invalid","other@example.invalid"]);
    assert!(source.peer_export_cached(&src,&a,0,0,"imap:9:7").is_err());source.page=Some(previous);
    let original=source.page.as_ref().unwrap().clone();source.page.as_mut().unwrap()["rows"][0]["doc"]=json!("abcdef0123456789");
    assert!(source.peer_export_cached(&src,&a,0,0,"imap:9:7").is_err());source.page=Some(original);
    // Exact owner source path changed into a symlink; must never follow it.
    let retained=source_file.with_extension("fixture-retained");fs::rename(&source_file,&retained).unwrap();
    std::os::unix::fs::symlink(&retained,&source_file).unwrap();assert!(source.peer_export_cached(&src,&a,0,0,"imap:9:7").is_err());
    fs::remove_file(&source_file).unwrap();fs::rename(retained,&source_file).unwrap();
    let before=source_file.metadata().unwrap();
    let packet=source.peer_export_cached(&src,&a,0,0,"imap:9:7").unwrap();
    let event=json!({"type":"session_data","session_id":packet["session_id"],"payload":packet["payload"]});
    let id=RecordId::imap("INBOX",9,7).unwrap();
    assert_eq!(dest.peer_receive(&dst,&b,&event).unwrap(),Receipt::Cached);
    assert_eq!(dest.peer_receive(&dst,&b,&event).unwrap(),Receipt::Unchanged);
    assert!(dest.page.is_none()); // no provider listing/flags grafted from peer
    assert_eq!(dest.peer_open(&dst,&id).unwrap().subject,"Cache bound fixture");
    dest.bind(identity("mail.example.invalid","wrong@example.invalid"));assert!(dest.peer_receive(&dst,&b,&event).is_err());assert!(dest.peer_open(&dst,&id).is_err());
    use std::os::unix::fs::MetadataExt;let after=source_file.metadata().unwrap();
    assert_eq!((before.ino(),before.mtime(),before.mtime_nsec(),before.ctime(),before.ctime_nsec()),(after.ino(),after.mtime(),after.mtime_nsec(),after.ctime(),after.ctime_nsec()));
}
