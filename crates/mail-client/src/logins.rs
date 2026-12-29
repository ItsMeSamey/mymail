//! Desktop-only. No credentials in snapshots, UI replies or Centeral records.
use super::{cache, Client};
use ring::{
    aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM},
    rand::{SecureRandom, SystemRandom},
};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, OpenOptions},
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

const INVALID: io::ErrorKind = io::ErrorKind::InvalidData;
const MISSING: &str = "Choose Connect account to sign in.";
fn read(path: &Path) -> io::Result<Vec<u8>> {
    let mut options = OpenOptions::new();
    options.read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_NOCTTY);
    }
    let f = options.open(path)?;
    let meta = f.metadata()?;
    if !meta.is_file() || meta.len() > 65536 {
        return Err(INVALID.into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if meta.uid() != unsafe { libc::geteuid() } || meta.mode() & 0o077 != 0 || meta.nlink() != 1
        {
            return Err(INVALID.into());
        }
    }
    let mut bytes = Vec::new();
    f.take(65536).read_to_end(&mut bytes)?;
    Ok(bytes)
}
struct Store {
    dir: PathBuf,
    owner: Value,
}
impl Store {
    fn path(&self) -> PathBuf {
        self.dir
            .join(format!("{:x}", Sha256::digest(self.owner.to_string())))
    }
    fn key(&self, create: bool) -> io::Result<LessSafeKey> {
        let path = self.dir.join("key");
        let bytes = match read(&path) {
            Err(e) if create && e.kind() == io::ErrorKind::NotFound => {
                let mut bytes = vec![0; 32];
                SystemRandom::new().fill(&mut bytes).map_err(|_| INVALID)?;
                let mut options = OpenOptions::new();
                #[cfg(unix)]
                {
                    use std::os::unix::fs::OpenOptionsExt;
                    options.mode(0o600);
                }
                let mut file = options.create_new(true).write(true).open(path)?;
                file.write_all(&bytes)?;
                file.sync_all()?;
                bytes
            }
            result => result?,
        };
        Ok(LessSafeKey::new(
            UnboundKey::new(&AES_256_GCM, &bytes).map_err(|_| INVALID)?,
        ))
    }
    fn load(&self) -> Option<Value> {
        let mut packet = read(&self.path()).ok()?;
        let (nonce, body) = packet.split_at_mut_checked(12)?;
        let plain = self
            .key(false)
            .ok()?
            .open_in_place(
                Nonce::try_assume_unique_for_key(nonce).ok()?,
                Aad::from(self.owner.to_string()),
                body,
            )
            .ok()?;
        let record: Value = serde_json::from_slice(plain).ok()?;
        (self.owner == cache::identity(record["host"].as_str()?, record["user"].as_str()?))
            .then_some(record)
    }
    fn save(&self, record: &Value) -> io::Result<()> {
        cache::private_dir(&self.dir)?;
        let mut nonce = [0; 12];
        SystemRandom::new().fill(&mut nonce).map_err(|_| INVALID)?;
        let mut body = record.to_string().into_bytes();
        self.key(true)?
            .seal_in_place_append_tag(
                Nonce::assume_unique_for_key(nonce),
                Aad::from(self.owner.to_string()),
                &mut body,
            )
            .map_err(|_| INVALID)?;
        if body.len() + 12 > 65536 {
            return Err(INVALID.into());
        }
        cache::write(&self.path(), &[&nonce[..], &body].concat())
    }
    fn forget(&self) -> io::Result<()> {
        match fs::remove_file(self.path()) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
            other => other,
        }
    }
}
impl Client {
    fn store(&self) -> Option<Store> {
        let (dir, owner) = self.cache.login_location()?;
        Some(Store {
            dir,
            owner: owner.clone(),
        })
    }
    pub(super) fn desktop_request(&mut self, mut request: Value) -> Result<Value, &'static str> {
        let action = request["action"].as_str().unwrap_or_default().to_owned();
        let startup = action == "cache" && request["startup"] == true;
        let path = request["path"].clone();
        let unified_folder = request["unifiedFolder"].clone();
        let visibility = request["hiddenFolders"].clone();
        let cached_inboxes = if startup { request["cachedInboxes"].take() } else { Value::Null };
        if action == "backfill" {
            let mut result = self.dispatch(request).unwrap_or_else(|_| json!({"next":null}));
            result["history"] = json!(true);
            return Ok(result);
        }
        if matches!(action.as_str(), "cache" | "connect" | "restore") &&
            self.cache.draft_owner().is_some() && self.online.as_ref().is_some_and(|a| a.uid_validity().is_some()) {
            self.park_mailbox()?;
        }
        let resume = action == "resume" && request["savedLogin"] == true;
        if resume {
            if request["liveConnection"] == true { return Err("Ambiguous mailbox"); }
            request["id"] = self.store().and_then(|s| s.load()).ok_or(MISSING)?;
        } else if action == "resume" && request["liveConnection"] == true {
            request["id"] = self.cache.draft_owner().ok_or(MISSING)?;
        }
        let choice = request["remember"].as_bool();
        let manual = (action == "connect" && choice == Some(true)).then(|| {
            let id = &request["id"];
            json!({"host":id["host"],"user":id["user"],"password":id["password"]})
        });
        let mut view = self.dispatch(request)?;
        if startup {
            if let Some(store) = self.store() {
                let ids: Vec<Value> = self.cache.cached_accounts().into_iter().filter_map(|owner| {
                    let candidate = Store { dir: store.dir.clone(), owner };
                    if !self.idle.contains_key(&candidate.owner) {
                        // A previous Centeral session can contribute its cached rows
                        // offline. It grants no live connection or sending capability.
                        let digest = format!("{:x}", Sha256::digest(candidate.owner.to_string()));
                        if !cached_inboxes.as_array().is_some_and(|ids| ids.iter().any(|id| id == &digest)) {
                            candidate.load()?;
                        }
                    }
                    use base64::Engine;
                    let host = candidate.owner[0].as_str()?;
                    let user = candidate.owner[1].as_str()?;
                    let digest = Sha256::digest(format!("{host}\0{user}"));
                    let slot = format!("folders.{}", base64::engine::general_purpose::STANDARD.encode(digest));
                    Some(json!({"host":host,"user":user,"hiddenFolders":visibility[slot]}))
                }).collect();
                if !ids.is_empty() {
                    return cache::unified(&json!({"path":path,"id":ids,"unifiedFolder":unified_folder}));
                }
            }
        }
        if view["cached"] == true {
            self.remember = false;
            if self.store().and_then(|s| s.load()).is_some() {
                view["savedLogin"] = json!(true);
            } else if self.store().is_some_and(|s| self.idle.contains_key(&s.owner)) {
                view["liveConnection"] = json!(true);
            }
        }
        let login = matches!(action.as_str(), "connect" | "oauth-poll" | "restore") && view["live"] == true;
        if login || action == "resume" {
            self.remember = resume || choice == Some(true);
            if let Some(store) = self.store() { self.idle.remove(&store.owner); }
        }
        if login && choice == Some(false) {
            if self.store().is_none_or(|s| s.forget().is_err()) {
                view["status"] = json!("Could not remove saved login.");
            }
        } else if self.remember
            && (login || resume || (action == "submit" && self.session.is_some()))
        {
            let record = manual.or_else(|| self.manual_login.clone())
                .or_else(|| serde_json::from_str(&self.session.as_ref()?.credentials()?).ok());
            if !self
                .store()
                .zip(record)
                .is_some_and(|(s, r)| s.load().as_ref() == Some(&r) || s.save(&r).is_ok())
            {
                view["status"] = json!("Could not remember this login.");
            }
        }
        Ok(view)
    }
}
#[test]
fn local_login_is_bound_to_owner_and_rejects_tampering() {
    let dir = std::env::temp_dir().join(format!("bettermail-login-{}", std::process::id()));
    let mut store = Store {
        dir,
        owner: json!(["imap.example.org", "a"]),
    };
    let record = json!({"host":"imap.example.org","user":"a","refresh":"private-test-token"});
    store.save(&record).unwrap();
    assert_eq!(store.load().as_ref(), Some(&record));
    let mut packet = read(&store.path()).unwrap();
    assert!(!packet.windows(18).any(|w| w == b"private-test-token"));
    store.owner[1] = json!("b");
    cache::write(&store.path(), &packet).unwrap();
    assert!(store.load().is_none());
    store.owner[1] = json!("a");
    packet[12] ^= 1;
    cache::write(&store.path(), &packet).unwrap();
    assert!(store.load().is_none());
    store.save(&record).unwrap();
    store.forget().unwrap();
    assert!(store.load().is_none());
    fs::remove_dir_all(store.dir).unwrap();
}

#[test]
fn restart_loads_only_matching_login() {
    let root = std::env::temp_dir().join(format!("bettermail-restart-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let init = json!({"action":"cache","path":root.join("cache"),"dataAnchor":root,"dataPath":root.join("data")});
    let mut first = Client::default();
    first.desktop_request(init.clone()).unwrap();
    let owner = json!(["imap.example.org", "a"]);
    first.cache.bind(owner.clone());
    let store = first.store().unwrap();
    store
        .save(&json!({"host":"imap.example.org","user":"a","password":"private-test-password"}))
        .unwrap();
    let mut second = Client::default();
    second.desktop_request(init).unwrap();
    second.cache.bind(owner);
    assert_eq!(
        second.store().unwrap().load().unwrap()["password"],
        "private-test-password"
    );
    second.cache.bind(json!(["imap.example.org", "b"]));
    assert!(second.store().unwrap().load().is_none());
    fs::remove_dir_all(root).unwrap();
}

#[test]
fn startup_merges_only_remembered_inboxes_and_never_exposes_login_data() {
    let root = std::env::temp_dir().join(format!("bettermail-start-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let start = json!({"action":"cache","startup":true,"path":root.join("cache"),
        "dataAnchor":root,"dataPath":root.join("data")});
    let mut client = Client::default();
    assert_eq!(client.desktop_request(start.clone()).unwrap()["empty"], true);
    for i in 0..3 {
        let user = format!("mail{i}");
        let owner = cache::identity("imap.example.org", &user);
        client.cache.bind(owner.clone());
        if i != 1 {
            client.store().unwrap().save(&json!({"host":"imap.example.org","user":user,"password":"fixture-only"})).unwrap();
        }
        let dir = root.join("cache/bettermail-v1");
        let folder = fs::read_dir(dir).unwrap().flatten()
            .find(|entry| !entry.path().join("page").exists()).unwrap().path();
        let page = json!({"owner":owner,"folder":0,"number":1,"folders":[{"name":"Inbox","key":"INBOX"}],
            "rows":[{"key":"same-key","id":0,"date":i,"subject":user}]});
        cache::write(&folder.join("page"), page.to_string().as_bytes()).unwrap();
    }
    let opened = Client::default().desktop_request(start.clone()).unwrap();
    assert_eq!(opened["unified"],true);
    assert_eq!(opened["rows"].as_array().unwrap().len(),2);
    assert_eq!(opened["rows"][0]["subject"], "mail2");
    assert_eq!(opened["rows"][1]["subject"], "mail0");
    assert!(!opened.to_string().contains("fixture-only"));
    let mut restart = start;
    let owner = cache::identity("imap.example.org", "mail1");
    restart["cachedInboxes"] = json!([format!("{:x}", Sha256::digest(owner.to_string()))]);
    let mut offline = Client::default();
    let all = offline.desktop_request(restart.clone()).unwrap();
    assert_eq!(all["rows"].as_array().unwrap().len(), 3);
    let cached = offline.desktop_request(json!({"action":"cache","path":restart["path"],
        "id":{"host":"imap.example.org","user":"mail1"}})).unwrap();
    assert!(cached.get("savedLogin").is_none() && cached.get("liveConnection").is_none());
    fs::remove_dir_all(root).unwrap();
}
