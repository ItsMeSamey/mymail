//! Private per-account snapshots. Never serialize requests, credentials or transport state.
use mail_backend::{
    mail_file::{Letter, MAX_BYTES},
    pimalaya::live::Account,
};
use serde_json::{json, Value};
use std::{
    fs::{self, OpenOptions},
    hash::{DefaultHasher, Hash, Hasher},
    io::{self, Write},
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

pub(crate) fn private_dir(path: &Path) -> io::Result<()> {
    let mut dir = fs::DirBuilder::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        dir.mode(0o700);
    }
    dir.recursive(true).create(path)?;
    if !path.symlink_metadata()?.is_dir() {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o700))?;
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

pub(crate) fn read(path: &Path) -> Option<Vec<u8>> {
    read_limited(path, LIMIT)
}
fn read_limited(path: &Path, limit: usize) -> Option<Vec<u8>> {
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
fn account(id: &Value) -> Option<Value> {
    let (host, user) = (id["host"].as_str()?, id["user"].as_str()?);
    (!host.trim().is_empty() && !user.trim().is_empty()).then(|| identity(host, user))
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

// Trim independently so large attachments never displace lists.
fn trim(dir: &Path) -> io::Result<()> {
    let mut entries = Vec::new();
    for entry in fs::read_dir(dir)?.flatten() {
        let name = entry.file_name();
        let name = name.to_string_lossy();
        let hash = name.strip_prefix('p').unwrap_or(&name);
        if hash.len() == 16 && hash.bytes().all(|b| b.is_ascii_hexdigit()) {
            if let Ok(meta) = entry.metadata() {
                entries.push((
                    meta.modified().ok(),
                    entry.path(),
                    name.starts_with('p'),
                    meta.len(),
                ));
            }
        }
    }
    entries.sort_unstable();
    let (mut pages, mut bodies, mut bytes) = (0, 0, 0);
    for (_, path, page, size) in entries.into_iter().rev() {
        let expired = if page {
            pages += 1;
            pages > 24
        } else {
            bytes += size;
            bodies += 1;
            bodies > 256 || bytes > 96 * 1024 * 1024
        };
        if expired {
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

fn snapshot(dir: &Path, id: &Value, inbox: bool) -> Option<Value> {
    let mut page = json_file(&dir.join("page"))?;
    if page["owner"] != *id || !page["rows"].is_array() || !page["folders"].is_array() {
        return None;
    }
    if inbox {
        // Account counters belong to the latest owner snapshot, not to an
        // older cached first-page window used to display the unified inbox.
        let account_counts = page["accountCounts"].clone();
        let folders = page["folders"].take();
        let index = folders.as_array()?.iter().position(|f| {
            f["name"]
                .as_str()
                .is_some_and(|name| name.eq_ignore_ascii_case("inbox"))
        })?;
        if page["folder"] != index || page["number"].as_u64().unwrap_or(1) != 1 {
            let folder = folders[index]["key"].as_str()?;
            page = json_file(&page_file(dir, folder, 1))?;
            let old = page["folder"].as_u64()? as usize;
            if page["owner"] != *id
                || page["number"] != 1
                || page["folders"][old]["key"] != folder
                || !page["rows"].is_array()
            {
                return None;
            }
        }
        page["folders"] = folders;
        page["folder"] = json!(index);
        page["accountCounts"] = account_counts;
    }
    Some(page)
}

pub fn unified(request: &Value) -> Result<Value, &'static str> {
    let root = cache_root(request)?;
    let accounts = request["id"].as_array().ok_or("Missing accounts")?;
    let mut rows = Vec::new();
    let mut account_counts = Vec::new();
    for (index, record) in accounts.iter().enumerate() {
        let Some(id) = account(record) else { continue };
        let directory = root.join(key(&id));
        let page = snapshot(&directory, &id, true);
        let metadata = page.as_ref().map(|p| p["accountCounts"].clone())
            .or_else(|| snapshot(&directory, &id, false).map(|p| p["accountCounts"].clone())).unwrap_or(Value::Null);
        account_counts.push(json!({"owner":{"host":id[0],"user":id[1]},"counts":metadata}));
        let Some(mut page) = page else { continue; };
        let folder = page["folder"].take();
        if let Value::Array(mut source) = page["rows"].take() {
            source.retain(|row| row["id"].is_u64() && row["key"].is_string());
            for row in &mut source {
                row["sourceId"] = row["id"].take();
                row["folder"] = folder.clone();
                row["accountIndex"] = json!(index);
            }
            rows.append(&mut source);
        }
    }
    rows.sort_by_key(|row| std::cmp::Reverse(row["date"].as_i64()));
    for (id, row) in rows.iter_mut().enumerate() {
        row["id"] = json!(id);
    }
    let unread = rows.iter().filter(|row| row["read"] == false).count();
    let server_unread = (!account_counts.is_empty()).then(|| account_counts.iter().try_fold(0u64, |sum, entry| {
        let counts = &entry["counts"];
        if counts["scope"] != "inbox-and-declared-starred" || !counts["observedAtMillis"].is_u64() { return None; }
        sum.checked_add(counts["unread"].as_u64()?)
    })).flatten();
    let mut result = json!({"unified":true,"folders":[],"unread":server_unread,"unreadOnPage":unread,"accountCounts":account_counts});
    result["rows"] = Value::Array(rows);
    Ok(result)
}

#[derive(Default)]
pub struct Cache {
    root: Option<PathBuf>,
    draft_root: Option<PathBuf>,
    draft_anchor: Option<PathBuf>,
    id: Value,
    dir: Option<PathBuf>,
    pub page: Option<Value>,
}

impl Cache {
    pub(crate) fn mailbox_address(&self) -> &str {
        self.id.get(1).and_then(Value::as_str).unwrap_or_default()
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
            let inbox = request["changes"]["inbox"] == true;
            if let Some(page) = self
                .dir
                .as_ref()
                .and_then(|dir| snapshot(dir, &self.id, inbox))
            {
                self.page = Some(page.clone());
                return Ok(page);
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
        let number = page_number(current, action);
        let path = page_file(self.dir.as_ref().ok_or(MISS)?, folder, number);
        let mut view = json_file(&path).ok_or(MISS)?;
        let old = view["folder"].as_u64().ok_or(MISS)? as usize;
        if view["owner"] != self.id
            || view["number"] != number
            || view["folders"][old]["key"] != folder
            || !view["rows"].is_array()
        {
            return Err(MISS);
        }
        view["folders"] = current["folders"].clone();
        view["folder"] = index.clone();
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

    pub fn save(&self, account: &mut Account, view: &Value, action: &str) -> io::Result<()> {
        let disk_only = account.disk_only.take();
        let (Some(root), Some(dir)) = (&self.root, &self.dir) else {
            return Ok(());
        };
        let mut added = false;
        let mut rows = view["rows"].clone();
        for (i, row) in account.rows.iter().enumerate() {
            let doc = key((
                &self.id,
                &account.folders[account.folder].id,
                &row.id,
                &row.message_id,
                row.size,
            ));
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
                    if !file.exists() && raw.len() <= MAX_BYTES {
                        write_limited(&file, raw, MAX_BYTES)?;
                        added = true;
                    }
                }
            }
        }
        let page = json!({"cached":true,"live":false,"owner":self.id,"rows":rows,
            "folders":view["folders"],"folder":view["folder"],"selected":null,"trash":view["trash"],
            "number":account.page,"accountCounts":view["accountCounts"],"older":view["older"],"newer":view["newer"],
            "body":"","rich":null,"files":[],"reply":false,"status":"Offline"});
        let bytes = serde_json::to_vec(&page)?;
        let path = page_file(dir, &account.folders[account.folder].id, account.page);
        added |= !path.exists();
        write(&path, &bytes)?;
        write(&dir.join("page"), &bytes)?;
        if !matches!(action, "warm" | "read" | "seen" | "star") {
            write(&root.join("latest"), &serde_json::to_vec(&self.id)?)?;
        }
        if added {
            trim(dir)?;
        }
        Ok(())
    }

    pub fn live_read(&self, account: &mut Account, i: usize) -> Option<Letter> {
        let dir = self.dir.as_ref()?;
        let row = account.rows.get(i)?;
        if account.cached(i).is_some() || row.message_id.as_deref().unwrap_or("").is_empty() {
            return None;
        }
        let doc = key((
            &self.id,
            &account.folders[account.folder].id,
            &row.id,
            &row.message_id,
            row.size,
        ));
        let raw = read_limited(&dir.join(doc), MAX_BYTES)?;
        if raw.len() as u64 != row.size {
            return None;
        }
        account.decode(i, raw).ok()
    }

    pub fn offline_read(&self, request: &Value) -> Result<(Value, Letter, Vec<u8>), &'static str> {
        let page = self.page.as_ref().ok_or(STALE)?;
        let index = request["id"].as_u64().ok_or(STALE)? as usize;
        let row = &page["rows"][index];
        if request["folder"] != page["folder"]
            || !request["key"].is_string()
            || request["key"] != row["key"]
        {
            return Err(STALE);
        }
        let doc = row["doc"]
            .as_str()
            .filter(|s| s.len() == 16 && s.bytes().all(|b| b.is_ascii_hexdigit()))
            .ok_or(STALE)?;
        let raw =
            read_limited(&self.dir.as_ref().ok_or(STALE)?.join(doc), MAX_BYTES).ok_or(MISS)?;
        if row["bytes"].as_u64() != Some(raw.len() as u64) {
            return Err(STALE);
        }
        let letter = mail_backend::mail_file::read(&raw).ok_or(STALE)?;
        if row["mid"]
            .as_str()
            .is_some_and(|id| id != letter.message_id)
        {
            return Err(STALE);
        }
        let mut view = page.clone();
        view["selected"] = json!(index);
        Ok((view, letter, raw))
    }

    pub fn resume(
        &self,
        record: &Value,
        online: &mut Account,
        mut req: Value,
    ) -> Result<Value, &'static str> {
        let Some(page) = &self.page else {
            return if req.is_null() {
                Ok(json!({"action":"resume"}))
            } else {
                Err(STALE)
            };
        };
        if account(record).as_ref() != Some(&self.id) {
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
        if target != online.folder || number != online.page {
            online.load(target, number)?;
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
        let validate = |key: &Value| {
            let old = page["rows"]
                .as_array()
                .ok_or(STALE)?
                .iter()
                .find(|row| row["key"] == *key)
                .ok_or(STALE)?;
            let mid = old["mid"].as_str().filter(|s| !s.is_empty()).ok_or(STALE)?;
            online
                .rows
                .iter()
                .position(|r| {
                    *key == r.id && r.message_id.as_deref() == Some(mid) && old["bytes"] == r.size
                })
                .ok_or(STALE)
        };
        match action.as_str() {
            "read" | "seen" | "star" => req["id"] = json!(validate(&req["key"])?),
            "batch" => {
                for k in req["id"].as_array().ok_or(STALE)? {
                    validate(k)?;
                }
            }
            _ => return Err("Refresh to reconnect"),
        }
        req["folder"] = json!(target);
        Ok(req)
    }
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
        assert_eq!(row["id"], i);
        assert_eq!(row["sourceId"], 0);
        assert_eq!(row["folder"], page["folder"]);
        assert_eq!(row["key"], page["rows"][0]["key"]);
        assert_eq!(row["subject"], page["rows"][0]["subject"]);
    }
    fs::remove_dir_all(root).unwrap();
}
