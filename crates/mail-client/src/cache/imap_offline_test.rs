use super::*;
use crate::Client;
use std::{
    collections::VecDeque,
    sync::{Arc, Mutex},
};

// Equal sizes and no Message-ID. Only the UID can identify each original.
fn original(uid: u32) -> String {
    if (10000..20000).contains(&uid) {
        return format!(
            "From: fixture@example.invalid\r\nSubject: History\r\n\r\nMessage {uid}\r\n"
        );
    }
    format!(
        concat!(
            "From: fixture@example.invalid\r\nSubject: Mail {}\r\n",
            "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=test\r\n\r\n",
            "--test\r\nContent-Type: text/plain\r\n\r\nMessage {}\r\n{}",
            "--test\r\nContent-Type: application/octet-stream\r\n",
            "Content-Disposition: attachment; filename=test.bin\r\n",
            "Content-Transfer-Encoding: base64\r\n\r\nAAEC\r\n--test--\r\n"
        ),
        uid,
        uid,
        "0123456789abcdef\r\n".repeat(if uid >= 20000 { 5500 } else { 4096 })
    )
}

const RANGE: usize = 4 * 1024 * 1024;
const OVERSIZE: usize = MAX_BYTES + 37;
const HEAD: &[u8] = concat!(
    "From: fixture@example.invalid\r\nSubject: Oversized\r\n",
    "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=file\r\n\r\n",
    "--file\r\nContent-Type: text/plain\r\n\r\nVisible preview\r\n",
    "--file\r\nContent-Type: application/octet-stream\r\n",
    "Content-Disposition: attachment; filename=large.bin\r\n\r\n"
)
.as_bytes();

struct Mailbox {
    total: u32,
    epoch: u32,
    fail: bool,
}

struct Script {
    mailbox: Arc<Mutex<Mailbox>>,
    trash: Option<bool>,
    replies: VecDeque<u8>,
    pending: Vec<u8>,
    downloads: Arc<Mutex<Vec<Vec<u32>>>>,
}

impl Read for Script {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        self.replies.read(out)
    }
}

impl Write for Script {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.pending.extend_from_slice(bytes);
        while let Some(end) = self.pending.iter().position(|&b| b == b'\n') {
            let line = String::from_utf8(self.pending.drain(..=end).collect()).unwrap();
            let (tag, cmd) = line.trim_end().split_once(' ').unwrap();
            let cmd = cmd.to_ascii_uppercase();
            let mut mailbox = self.mailbox.lock().unwrap();
            if cmd.starts_with("SELECT ") && self.trash.is_some() {
                self.trash = Some(cmd.contains("TRASH"));
            }
            let total = if self.trash == Some(true) { 8 - mailbox.total } else { mailbox.total };
            if total == 0 {
                return Err(io::ErrorKind::ConnectionReset.into());
            }
            let uid_for = |seq: u32| {
                if self.trash == Some(true) {
                    18000 + seq
                } else if total == 2 {
                    [17, 89][seq as usize - 1]
                } else if total == 50 {
                    20000 + seq
                } else {
                    10000 + seq
                }
            };
            let size = if total == 1 && self.trash.is_none() {
                OVERSIZE
            } else {
                original(uid_for(1)).len()
            };
            let response = match cmd.split_whitespace().next().unwrap() {
                "LOGIN" => "",
                "CAPABILITY" => "* CAPABILITY IMAP4rev1\r\n",
                "LIST" if self.trash.is_some() => "* LIST () \"/\" INBOX\r\n* LIST (\\Trash) \"/\" Trash\r\n",
                "LIST" => "* LIST () \"/\" INBOX\r\n",
                "SELECT" => {
                    write!(
                        self.replies,
                        "* {total} EXISTS\r\n* OK [UIDVALIDITY {}] epoch\r\n",
                        if self.trash == Some(true) { 77 } else { mailbox.epoch }
                    )
                    .unwrap();
                    ""
                }
                "STATUS" => "* STATUS INBOX (MESSAGES 2 UNSEEN 2)\r\n",
                "FETCH" => {
                    assert!(cmd.contains("RFC822.SIZE"));
                    let range = cmd.split_whitespace().nth(1).unwrap();
                    let (lo, hi) = range.split_once(':').unwrap_or((range, range));
                    for seq in lo.parse::<u32>().unwrap()..=hi.parse().unwrap() {
                        let uid = uid_for(seq);
                        write!(
                            self.replies,
                            "* {seq} FETCH (UID {uid} FLAGS () RFC822.SIZE {size})\r\n"
                        )
                        .unwrap();
                    }
                    ""
                }
                "UID" if cmd.starts_with("UID MOVE ") => {
                    assert_eq!(self.trash, Some(false));
                    assert_eq!(cmd.replace('"', ""), "UID MOVE 10007 TRASH");
                    mailbox.total -= 1;
                    "* 7 EXPUNGE\r\n"
                }
                "UID" if total == 1 && self.trash.is_none() => {
                    assert!(cmd.starts_with("UID FETCH 10001 "));
                    let range = cmd
                        .split_once("BODY.PEEK[]<")
                        .unwrap()
                        .1
                        .split_once('>')
                        .unwrap()
                        .0;
                    let (start, len) = range.split_once('.').unwrap();
                    let offset = start.parse::<usize>().unwrap();
                    let length = len.parse::<usize>().unwrap();
                    assert!(length <= RANGE && offset + length <= OVERSIZE);
                    let origin = if mailbox.fail { offset + 1 } else { offset };
                    write!(
                        self.replies,
                        "* 1 FETCH (UID 10001 BODY[]<{origin}> {{{length}}}\r\n"
                    )
                    .unwrap();
                    let mut data = vec![b'A' + (offset / RANGE) as u8; length];
                    if offset == 0 {
                        data[..HEAD.len()].copy_from_slice(HEAD);
                    }
                    if offset + length == OVERSIZE {
                        data[length - 12..].copy_from_slice(b"\r\n--file--\r\n");
                    }
                    self.replies.write_all(&data).unwrap();
                    self.replies.write_all(b")\r\n").unwrap();
                    self.downloads
                        .lock()
                        .unwrap()
                        .push(vec![offset as u32, length as u32]);
                    ""
                }
                "UID" => {
                    assert!(
                        cmd.starts_with("UID FETCH ")
                            && cmd.contains(&format!("BODY.PEEK[]<0.{size}>")),
                        "{cmd}"
                    );
                    let mut ids: Vec<u32> = cmd
                        .split_whitespace()
                        .nth(2)
                        .unwrap()
                        .split(',')
                        .flat_map(|s| {
                            let (lo, hi) = s.split_once(':').unwrap_or((s, s));
                            lo.parse::<u32>().unwrap()..=hi.parse().unwrap()
                        })
                        .collect();
                    ids.sort_unstable();
                    // Return oldest first, opposite to the displayed rows.
                    for seq in 1..=total {
                        let uid = uid_for(seq);
                        if !mailbox.fail && ids.contains(&uid) {
                            write!(
                                self.replies,
                                "* {seq} FETCH (UID {uid} BODY[]<0> {{{size}}}\r\n{})\r\n",
                                original(uid)
                            )
                            .unwrap();
                        }
                    }
                    self.downloads.lock().unwrap().push(ids);
                    ""
                }
                _ => panic!("unexpected command {cmd}"),
            };
            write!(
                self.replies,
                "{response}{tag} OK [CAPABILITY IMAP4rev1] done\r\n"
            )
            .unwrap();
        }
        Ok(bytes.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

struct Cleanup(PathBuf);
impl Drop for Cleanup {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
type Downloads = Arc<Mutex<Vec<Vec<u32>>>>;
fn fixture(total: u32, user: &str) -> (Account, Arc<Mutex<Mailbox>>, Downloads) {
    let downloads = Arc::new(Mutex::new(Vec::new()));
    let mailbox = Arc::new(Mutex::new(Mailbox {
        total,
        epoch: 42,
        fail: false,
    }));
    let stream = Script {
        mailbox: mailbox.clone(),
        trash: (user == "transfer").then_some(false),
        replies: VecDeque::from(b"* OK IMAP ready\r\n".to_vec()),
        pending: Vec::new(),
        downloads: downloads.clone(),
    };
    (
        Account::imaps(stream, user, "dummy", false).unwrap(),
        mailbox,
        downloads,
    )
}

fn connect(
    total: u32,
) -> (
    Cleanup,
    Value,
    Client,
    Arc<Mutex<Mailbox>>,
    Arc<Mutex<Vec<Vec<u32>>>>,
) {
    let root = std::env::temp_dir().join(format!(
        "bettermail-imap-offline-{total}-{}",
        std::process::id()
    ));
    fs::create_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let init = json!({"action":"cache","path":root.join("cache"),"dataAnchor":root,"dataPath":root.join("data"),"id":{"host":"imap.invalid","user":"fixture"}});
    let (account, mailbox, downloads) = fixture(total, "fixture");
    let mut client = Client::default();
    client.dispatch(init.clone()).unwrap();
    client.online = Some(account);
    (_cleanup, init, client, mailbox, downloads)
}

#[test]
fn warm_downloads_unread_originals_once_and_repairs_only_truncated_mail() {
    let (_cleanup, init, mut client, _, downloads) = connect(2);
    let warm = json!({"action":"warm"});
    client.dispatch(warm.clone()).unwrap();
    client.dispatch(json!({"action":"refresh"})).unwrap();
    client.dispatch(warm.clone()).unwrap();
    assert_eq!(*downloads.lock().unwrap(), [vec![17, 89]]);

    let dir = client.cache.dir.as_ref().unwrap();
    let page = json_file(&dir.join("page")).unwrap();
    assert_eq!(page["rows"][0]["key"], "imap:42:89");
    fs::write(dir.join(page["rows"][0]["doc"].as_str().unwrap()), b"short").unwrap();
    client.dispatch(warm).unwrap();
    assert_eq!(*downloads.lock().unwrap(), [vec![17, 89], vec![89]]);
    drop(client);

    let mut offline = Client::default();
    let page = offline.dispatch(init).unwrap();
    assert_eq!(page["cached"], true);
    for (index, uid) in [(0usize, 89), (1, 17)] {
        let row = &page["rows"][index];
        assert_eq!(row["key"], format!("imap:42:{uid}"));
        assert_eq!(row["read"], false);
        assert!(row["mid"].is_null());
        let opened = offline
            .dispatch(
                json!({"action":"read","folder":page["folder"],"id":row["id"],"key":row["key"]}),
            )
            .unwrap();
        assert!(opened["body"]
            .as_str()
            .unwrap()
            .contains(&format!("Message {uid}")));
        let file = opened["files"][0]["id"].as_i64().unwrap();
        assert_eq!(offline.attachment_bytes(file, 3).unwrap(), &[0, 1, 2]);
        let raw = opened["original"]["id"].as_i64().unwrap();
        let expected = original(uid);
        assert!(offline.attachment_bytes(raw, expected.len()).unwrap() == expected.as_bytes());
    }
}

#[test]
fn history_restarts_offline_past_24_pages_without_changing_the_reader() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect(1201);
    client.dispatch(json!({"action":"warm"})).unwrap();
    let reader = client
        .dispatch(json!({"action":"read","folder":0,"key":"imap:42:11201"}))
        .unwrap();
    let handle = reader["original"]["id"].as_i64().unwrap();
    let step = |page: u32| json!({"action":"backfill","page":page});
    let current = client.cache.dir.as_ref().unwrap().join("page");
    let before = fs::read(&current).unwrap();
    for page in 1..=25 {
        let reply = client.dispatch(step(page)).unwrap();
        assert_eq!(reply["next"], json!((page < 25).then_some(page + 1)));
    }
    assert_eq!(downloads.lock().unwrap().len(), 25);
    assert_eq!(fs::read(current).unwrap(), before);
    let account = client.online.as_ref().unwrap();
    assert_eq!(account.page, 1);
    assert_eq!(account.rows[0].id, "11201");
    assert!(account.pending(0));
    assert_eq!(
        client.files.fetch_raw(&json!(handle)).unwrap(),
        original(11201).as_bytes()
    );

    let mut offline = Client::default();
    let mut page = offline.dispatch(init.clone()).unwrap();
    for n in 2..=25 {
        assert_eq!(page["older"], true);
        page = offline.dispatch(json!({"action":"older"})).unwrap();
        assert_eq!(page["number"], n);
    }
    assert_eq!(page["older"], false);
    assert_eq!(page["rows"][0]["read"], false);
    // A staged desktop action rebinds its source after the user navigates away.
    let mut source = init.clone();
    source["changes"] = json!({"folderKey":page["folders"][0]["key"],"number":25});
    assert_eq!(offline.dispatch(source).unwrap()["rows"], page["rows"]);
    let oldest = offline
        .dispatch(json!({"action":"read","folder":0,"key":"imap:42:10001"}))
        .unwrap();
    assert!(oldest["body"].as_str().unwrap().contains("Message 10001"));

    mailbox.lock().unwrap().total = 1200;
    assert_eq!(client.dispatch(step(24)).unwrap()["next"], Value::Null);
    assert!(offline.dispatch(json!({"action":"newer"})).is_err());
    assert!(offline.dispatch(json!({"action":"older"})).is_err());

    mailbox.lock().unwrap().epoch = 43;
    assert!(client.dispatch(step(2)).is_err());
    assert!(!client.online.as_ref().unwrap().selection_valid());
    assert_eq!(downloads.lock().unwrap().len(), 25);
}

#[test]
fn missing_literal_ends_the_sweep() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect(51);
    mailbox.lock().unwrap().fail = true;
    assert!(client
        .dispatch(json!({"action":"backfill","page":2}))
        .is_err());
    assert_eq!(*downloads.lock().unwrap(), [vec![10001]]);
    assert_eq!(client.online.as_ref().unwrap().page, 1);
}

#[test]
fn deleted_uid_never_reappears_from_an_older_startup_page_or_a_shifted_row() {
    let (_cleanup, init, mut client, mailbox, _) = connect(52);
    client.dispatch(json!({"action":"warm"})).unwrap();
    client
        .dispatch(json!({"action":"backfill","page":2}))
        .unwrap();
    let mut offline = Client::default();
    let before = offline.dispatch(init.clone()).unwrap();
    assert_eq!(before["rows"][0]["key"], "imap:42:10052");
    let deleted = client
        .cache
        .dir
        .as_ref()
        .unwrap()
        .join(before["rows"][0]["doc"].as_str().unwrap());
    assert!(deleted.exists());
    mailbox.lock().unwrap().total = 51;
    client
        .dispatch(json!({"action":"backfill","page":1}))
        .unwrap();
    assert!(!deleted.exists());
    let unified = offline
        .dispatch(json!({"action":"unified","path":init["path"],"id":[init["id"]]}))
        .unwrap();
    assert_eq!(unified["rows"][0]["key"], "imap:42:10051");
    let stale = json!({"action":"read","folder":0,"key":"imap:42:10052","id":0});
    assert!(offline.dispatch(stale.clone()).is_err());
    let latest = offline.dispatch(init).unwrap();
    assert_eq!(latest["rows"][0]["key"], "imap:42:10051");
    assert!(offline.dispatch(stale).is_err());
    assert!(offline.dispatch(json!({"action":"older"})).is_err());
    client
        .dispatch(json!({"action":"backfill","page":2}))
        .unwrap();
    let tail = offline.dispatch(json!({"action":"older"})).unwrap();
    assert_eq!(tail["rows"].as_array().unwrap().len(), 1);
    assert_eq!(tail["rows"][0]["key"], "imap:42:10001");
}

#[test]
fn large_history_page_yields_between_batches() {
    let (_cleanup, _, mut client, _, downloads) = connect(50);
    let step = json!({"action":"backfill","page":1});
    assert_eq!(client.dispatch(step.clone()).unwrap()["next"], 1);
    assert_eq!(client.dispatch(step).unwrap()["next"], Value::Null);
    let downloads = downloads.lock().unwrap();
    assert_eq!(downloads.len(), 2);
    assert_eq!(downloads.iter().map(Vec::len).sum::<usize>(), 50);
}

#[test]
#[cfg(not(target_os = "android"))]
fn desktop_unified_refreshes_three_live_accounts_without_saved_logins() {
    let root = std::env::temp_dir().join(format!("bettermail-imap-desktop-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let mut client = Client::default();
    let cache = |id: Value, startup: bool| {
        json!({"action":"cache","path":root.join("cache"),
        "dataAnchor":root,"dataPath":root.join("data"),"id":id,"startup":startup})
    };
    let owner = |user: &str| json!({"host":"imap.invalid","user":user});
    let mut mailboxes = Vec::new();
    for (user, total) in [("amy", 3), ("ben", 4), ("cam", 5)] {
        client.desktop_request(cache(owner(user), false)).unwrap();
        let (account, mailbox, _) = fixture(total, user);
        client.online = Some(account);
        client.desktop_request(json!({"action":"warm"})).unwrap();
        client.park_mailbox().unwrap();
        mailboxes.push((user, mailbox, total));
    }
    let (store, _) = client.cache.login_location().unwrap();
    assert!(!store.exists());
    let startup = cache(Value::Null, true);
    let view = client.desktop_request(startup.clone()).unwrap();
    assert_eq!(view["unified"], true);
    assert_eq!(view["rows"].as_array().unwrap().len(), 12);
    for (user, mailbox, total) in mailboxes {
        let page = client.desktop_request(cache(owner(user), false)).unwrap();
        assert_eq!(page["liveConnection"], true);
        assert!(page["savedLogin"].is_null());
        mailbox.lock().unwrap().total = total + 1;
        let live = client
            .desktop_request(json!({"action":"resume","liveConnection":true,
            "changes":{"action":"refresh"}}))
            .unwrap();
        assert_eq!(live["live"], true);
        assert_eq!(live["rows"].as_array().unwrap().len(), total as usize + 1);
        assert_eq!(client.cache.mailbox_address(), user);
    }
    let updated = client.desktop_request(startup).unwrap();
    assert_eq!(updated["rows"].as_array().unwrap().len(), 15);
    assert_eq!(client.idle.len(), 3);
    assert!(!store.exists());
}

#[test]
fn disconnected_history_still_opens_the_visible_original_without_network_or_seen() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect(53);
    client.dispatch(json!({"action":"warm"})).unwrap();
    mailbox.lock().unwrap().total = 0;
    assert!(client
        .dispatch(json!({"action":"backfill","page":2}))
        .is_err());
    let opened = client
        .dispatch(json!({"action":"read","folder":0,"key":"imap:42:10053"}))
        .unwrap();
    assert_eq!(opened["cached"], true);
    assert!(opened["body"].as_str().unwrap().contains("Message 10053"));
    assert_eq!(opened["rows"][0]["read"], false);
    assert!(!client.online.as_ref().unwrap().pending(0));
    assert_eq!(downloads.lock().unwrap().len(), 1);
    assert!(client
        .dispatch(json!({"action":"star","folder":0,"key":"imap:42:10053"}))
        .is_err());
}

#[test]
fn oversized_original_is_published_only_after_exact_ranges_and_opens_as_text() {
    use std::io::{Seek, SeekFrom};
    let (_cleanup, init, mut client, mailbox, downloads) = connect(1);
    let mut step = json!({"action":"backfill","page":1});
    assert_eq!(
        client.dispatch(json!({"action":"warm"})).unwrap()["largePending"],
        true
    );
    let dir = client.cache.dir.clone().unwrap();
    let page = json_file(&dir.join("page")).unwrap();
    let doc = dir.join(page["rows"][0]["doc"].as_str().unwrap());
    assert_eq!(client.dispatch(step.clone()).unwrap()["next"], 1);
    assert!(!doc.exists());
    mailbox.lock().unwrap().fail = true;
    assert!(client.dispatch(step.clone()).is_err());
    assert!(!doc.exists());
    assert!(!fs::read_dir(&dir)
        .unwrap()
        .flatten()
        .any(|e| e.path().extension().is_some_and(|ext| ext == "part")));
    mailbox.lock().unwrap().fail = false;
    downloads.lock().unwrap().clear();
    for offset in (0..OVERSIZE).step_by(RANGE) {
        if offset == RANGE {
            client.dispatch(json!({"action":"history-start"})).unwrap();
            step["id"] = init["id"].clone();
        }
        assert!(!doc.exists());
        let next = client.dispatch(step.clone()).unwrap();
        assert_eq!(
            next["next"],
            json!((offset + RANGE < OVERSIZE).then_some(1))
        );
        assert_eq!(
            downloads.lock().unwrap().last().unwrap(),
            &vec![offset as u32, (OVERSIZE - offset).min(RANGE) as u32]
        );
    }
    let mut file = fs::File::open(&doc).unwrap();
    assert_eq!(file.metadata().unwrap().len(), OVERSIZE as u64);
    for n in 1..=8 {
        file.seek(SeekFrom::Start((n * RANGE) as u64)).unwrap();
        let mut b = [0];
        file.read_exact(&mut b).unwrap();
        assert_eq!(b[0], b'A' + n as u8);
    }
    client.dispatch(step).unwrap();
    assert_eq!(downloads.lock().unwrap().len(), 9);
    drop(client);
    let mut offline = Client::default();
    let cached = offline.dispatch(init).unwrap();
    assert_eq!(cached["rows"][0]["read"], false);
    let opened = offline
        .dispatch(json!({"action":"read","folder":0,"key":"imap:42:10001"}))
        .unwrap();
    let body = opened["body"].as_str().unwrap();
    assert!(body.contains("Preview only") && body.contains("Visible preview"));
    assert!(opened["original"].is_null());
    assert_eq!(opened["files"], json!([]));
    assert_eq!(opened["reply"], false);
}

#[test]
#[cfg(not(target_os = "android"))]
fn desktop_move_reloads_cached_trash_and_removes_only_the_selected_uid() {
    let root = std::env::temp_dir().join(format!("bettermail-imap-transfer-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let owner = json!({"host":"imap.invalid","user":"transfer"});
    let cache = || json!({"action":"cache","path":root.join("cache"),
        "dataAnchor":root,"dataPath":root.join("data"),"id":owner,"changes":{"inbox":true}});
    let merged = |folder: &str| json!({"action":"unified","path":root.join("cache"),
        "id":[owner],"unifiedFolder":folder});
    let mut client = Client::default();
    client.desktop_request(cache()).unwrap();
    let (account, mailbox, _) = fixture(7, "transfer");
    let trash = account.trash().unwrap();
    client.online = Some(account);
    client.desktop_request(json!({"action":"warm"})).unwrap();
    client.desktop_request(json!({"action":"folder","id":trash})).unwrap();
    let before = client.desktop_request(merged("trash")).unwrap();
    assert_eq!(before["accountCounts"][0]["cached"], true);
    assert_eq!(before["rows"][0]["key"], "imap:77:18001");
    let inbox = client.desktop_request(cache()).unwrap();
    assert_eq!(inbox["liveConnection"], true);
    let response = client.desktop_request(json!({"action":"resume","liveConnection":true,
        "changes":{"action":"batch","path":"trash","id":["imap:42:10007"],"folder":inbox["folder"]}})).unwrap();
    assert_eq!(response["rows"].as_array().unwrap().len(), 6);
    assert_eq!(mailbox.lock().unwrap().total, 6);
    let mut offline = Client::default();
    let source = offline.dispatch(merged("inbox")).unwrap();
    assert_eq!(source["rows"].as_array().unwrap().len(), 6);
    assert_eq!(source["rows"][0]["key"], "imap:42:10006");
    let pending = offline.dispatch(merged("trash")).unwrap();
    assert_eq!(pending["rows"], before["rows"]);
    assert_eq!(pending["accountCounts"][0]["cached"], true);
    assert_eq!(pending["accountCounts"][0]["refreshRequired"], true);
    client.desktop_request(cache()).unwrap();
    client.desktop_request(json!({"action":"resume","liveConnection":true,
        "changes":{"action":"folder","id":trash}})).unwrap();
    let updated = offline.dispatch(merged("trash")).unwrap();
    assert_eq!(updated["accountCounts"][0]["cached"], true);
    assert_eq!(updated["accountCounts"][0]["refreshRequired"], false);
    assert_eq!(updated["rows"][0]["key"], "imap:77:18002");
    assert_eq!(updated["rows"].as_array().unwrap().len(), 2);
}
