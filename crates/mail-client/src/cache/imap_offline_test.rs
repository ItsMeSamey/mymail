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

fn exchange_original() -> String {
    original(89).replacen("From: fixture@example.invalid", "Message-ID: <ex1@example.org>", 1)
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
    // For UID 89, overstate RFC822.SIZE and return this byte at the EOF probe.
    eof_byte: Option<u8>,
    // Count actual commands, not backfill UI requests. A server without
    // MODSEQ still requires historical flag/deletion reconciliation.
    selections: usize,
    select_gate: Option<(std::sync::mpsc::Sender<()>, std::sync::mpsc::Receiver<()>)>,
    envelope_fetches: usize,
    seen_uid: Option<u32>,
    condstore: bool,
    modseq: Option<u64>,
    ambiguous_modseq: bool,
    uid_next: u32,
    strict_selections: usize,
    condstore_bad: bool,
    condstore_no: bool,
    condstore_disconnect: bool,
    conflicting_epoch: bool,
    foreign_condstore_tag: Option<bool>,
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
            if total == 0 && !mailbox.condstore {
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
            let eof_injected = mailbox.eof_byte.is_some();
            let advertised = |uid| if uid == 89 && eof_injected { exchange_original().len() + 60_000 } else { size };
            let response = match cmd.split_whitespace().next().unwrap() {
                "LOGIN" => "",
                "CAPABILITY" if mailbox.condstore => "* CAPABILITY IMAP4rev1 CONDSTORE\r\n",
                "CAPABILITY" => "* CAPABILITY IMAP4rev1\r\n",
                "LIST" if self.trash.is_some() => "* LIST () \"/\" INBOX\r\n* LIST (\\Trash) \"/\" Trash\r\n",
                "LIST" => "* LIST () \"/\" INBOX\r\n",
                "SELECT" => {
                    mailbox.selections += 1;
                    if let Some((started, release)) = mailbox.select_gate.take() {
                        started.send(()).unwrap();
                        release.recv_timeout(std::time::Duration::from_secs(5)).unwrap();
                    }
                    let strict=cmd.ends_with("(CONDSTORE)");
                    if strict {
                        assert!(mailbox.condstore);
                        mailbox.strict_selections+=1;
                        if mailbox.condstore_disconnect {
                            return Err(io::ErrorKind::ConnectionReset.into());
                        }
                        if let Some(bad)=mailbox.foreign_condstore_tag {
                            let foreign=if tag=="foreign-tag"{"foreign-tag-2"}else{"foreign-tag"};
                            if bad {
                                write!(self.replies,"{foreign} BAD unrelated command\r\n").unwrap();
                            } else {
                                write!(self.replies,"* {total} EXISTS\r\n* OK [UIDVALIDITY {}] epoch\r\n* OK [UIDNEXT {}] next\r\n* OK [HIGHESTMODSEQ {}] revision\r\n{foreign} OK unrelated command\r\n",mailbox.epoch,mailbox.uid_next,mailbox.modseq.unwrap()).unwrap();
                            }
                            continue;
                        }
                        if mailbox.condstore_bad || mailbox.condstore_no {
                            let status=if mailbox.condstore_bad{"BAD"}else{"NO"};
                            write!(self.replies,"{tag} {status} fixture selection rejected\r\n").unwrap();
                            continue;
                        }
                    }
                    write!(
                        self.replies,
                        "* {total} EXISTS\r\n* OK [UIDVALIDITY {}] epoch\r\n",
                        if self.trash == Some(true) { 77 } else { mailbox.epoch }
                    )
                    .unwrap();
                    if mailbox.condstore {
                        write!(self.replies,"* OK [UIDNEXT {}] next\r\n",mailbox.uid_next).unwrap();
                    }
                    if strict {
                        match mailbox.modseq {
                            Some(rev)=>write!(self.replies,"* OK [HIGHESTMODSEQ {rev}] revision\r\n").unwrap(),
                            None=>write!(self.replies,"* OK [NOMODSEQ] unavailable\r\n").unwrap(),
                        }
                        if mailbox.ambiguous_modseq {
                            // The dependency convenience SELECT silently
                            // overwrites a duplicate and drops NOMODSEQ.
                            write!(self.replies,"* OK [HIGHESTMODSEQ 10] duplicate\r\n* OK [NOMODSEQ] contradictory\r\n").unwrap();
                        }
                        if mailbox.conflicting_epoch {
                            write!(self.replies,"* OK [UIDVALIDITY {}] contradictory epoch\r\n",mailbox.epoch+1).unwrap();
                        }
                    }
                    ""
                }
                "STATUS" => "* STATUS INBOX (MESSAGES 2 UNSEEN 2)\r\n",
                "FETCH" => {
                    mailbox.envelope_fetches += 1;
                    assert!(cmd.contains("RFC822.SIZE"));
                    let range = cmd.split_whitespace().nth(1).unwrap();
                    let (lo, hi) = range.split_once(':').unwrap_or((range, range));
                    for seq in lo.parse::<u32>().unwrap()..=hi.parse().unwrap() {
                        let uid = uid_for(seq);
                        let size = advertised(uid);
                        let envelope = if uid == 89 && mailbox.eof_byte.is_some() {
                            r#" ENVELOPE (NIL NIL NIL NIL NIL NIL NIL NIL NIL "<ex1@example.org>")"#
                        } else { "" };
                        let flags = if mailbox.seen_uid == Some(uid) { r"\Seen" } else { "" };
                        write!(
                            self.replies,
                            "* {seq} FETCH (UID {uid} FLAGS ({flags}) RFC822.SIZE {size}{envelope})\r\n"
                        )
                        .unwrap();
                    }
                    ""
                }
                "UID" if cmd.starts_with("UID MOVE ") => {
                    assert_eq!(self.trash, Some(false));
                    assert_eq!(cmd.replace('"', ""), "UID MOVE 10007 TRASH");
                    mailbox.total -= 1;
                    if mailbox.fail { return Err(io::ErrorKind::ConnectionReset.into()); }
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
                "UID" if mailbox.eof_byte.is_some() && cmd.contains(&format!("BODY.PEEK[]<{}.2>", size - 1)) => {
                    assert!(cmd.starts_with("UID FETCH 89 "), "{cmd}");
                    write!(self.replies, "* 2 FETCH (UID 89 BODY[]<{}> {{1}}\r\n", size - 1).unwrap();
                    self.replies.push_back(mailbox.eof_byte.unwrap());
                    self.replies.write_all(b")\r\n").unwrap();
                    self.downloads.lock().unwrap().push(vec![89, size as u32 - 1, 2]);
                    ""
                }
                "UID" => {
                    assert!(cmd.starts_with("UID FETCH "), "{cmd}");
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
                    let requested = ids.iter().copied().map(advertised).max().unwrap();
                    assert!(cmd.contains(&format!("BODY.PEEK[]<0.{requested}>")), "{cmd}");
                    // Return oldest first, opposite to the displayed rows.
                    for seq in 1..=total {
                        let uid = uid_for(seq);
                        if !mailbox.fail && ids.contains(&uid) {
                            let body = if uid == 89 && mailbox.eof_byte.is_some() { exchange_original() } else { original(uid) };
                            let size = body.len();
                            write!(
                                self.replies,
                                "* {seq} FETCH (UID {uid} BODY[]<0> {{{size}}}\r\n{})\r\n",
                                body
                            )
                            .unwrap();
                        }
                    }
                    self.downloads.lock().unwrap().push(ids);
                    ""
                }
                _ => panic!("unexpected command {cmd}"),
            };
            // The real login coroutine consumes the tagged capability
            // response and may never issue a separate CAPABILITY command.
            let capabilities=if mailbox.condstore{"IMAP4rev1 CONDSTORE"}else{"IMAP4rev1"};
            write!(
                self.replies,
                "{response}{tag} OK [CAPABILITY {capabilities}] done\r\n"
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
    fixture_revision(total,user,None)
}

fn fixture_revision(total:u32,user:&str,modseq:Option<u64>) -> (Account,Arc<Mutex<Mailbox>>,Downloads) {
    let downloads = Arc::new(Mutex::new(Vec::new()));
    let mailbox = Arc::new(Mutex::new(Mailbox {
        total,
        epoch: 42,
        fail: false,
        eof_byte: None,
        selections: 0,
        select_gate: None,
        envelope_fetches: 0,
        seen_uid: None,
        condstore: modseq.is_some(),
        modseq,
        ambiguous_modseq:false,
        uid_next:30000+total,
        strict_selections:0,
        condstore_bad:false,
        condstore_no:false,
        condstore_disconnect:false,
        conflicting_epoch:false,
        foreign_condstore_tag:None,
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
    connect_revision(total,None)
}

fn connect_revision(total:u32,modseq:Option<u64>) -> (Cleanup,Value,Client,Arc<Mutex<Mailbox>>,Downloads) {
    use std::sync::atomic::{AtomicUsize, Ordering};
    static NEXT: AtomicUsize = AtomicUsize::new(0);
    let root = std::env::temp_dir().join(format!(
        "bettermail-imap-offline-{}-{}",
        std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)
    ));
    fs::create_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let init = json!({"action":"cache","path":root.join("cache"),"dataAnchor":root,"dataPath":root.join("data"),"id":{"host":"imap.invalid","user":"fixture"}});
    let (account, mailbox, downloads) = fixture_revision(total, "fixture", modseq);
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
fn overstated_size_requires_matching_eof_and_repairs_truncated_offline_original() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect(8);
    {
        let mut server = mailbox.lock().unwrap();
        server.total = 2;
        server.eof_byte = Some(b'X');
    }
    let original = exchange_original();
    let probe = vec![89, original.len() as u32 - 1, 2];
    let warm = json!({"action":"warm"});
    let read = json!({"action":"read","folder":0,"key":"imap:42:89"});
    client.dispatch(json!({"action":"refresh"})).unwrap();
    client.dispatch(warm.clone()).unwrap();
    let dir = client.cache.dir.clone().unwrap();
    let page = json_file(&dir.join("page")).unwrap();
    let row = &page["rows"][0];
    assert_eq!(row["key"], "imap:42:89");
    assert_eq!(row["bytes"], original.len() + 60_000);
    let doc = dir.join(row["doc"].as_str().unwrap());
    assert_eq!(*downloads.lock().unwrap(), [vec![17, 89], probe.clone()]);
    assert!(!doc.exists());
    let mut offline = Client::default();
    offline.dispatch(init.clone()).unwrap();
    assert!(offline.dispatch(read.clone()).is_err());

    mailbox.lock().unwrap().eof_byte = original.as_bytes().last().copied();
    downloads.lock().unwrap().clear();
    client.dispatch(warm.clone()).unwrap();
    client.dispatch(json!({"action":"refresh"})).unwrap();
    client.dispatch(warm.clone()).unwrap();
    assert_eq!(*downloads.lock().unwrap(), [vec![89], probe.clone()]);
    assert_eq!(fs::read(&doc).unwrap(), original.as_bytes());

    fs::write(&doc, &original.as_bytes()[..original.len() - 1]).unwrap();
    offline.dispatch(init.clone()).unwrap();
    assert!(offline.dispatch(read.clone()).is_err());
    downloads.lock().unwrap().clear();
    client.dispatch(warm).unwrap();
    assert_eq!(*downloads.lock().unwrap(), [vec![89], probe]);
    drop(client);

    let mut offline = Client::default();
    let page = offline.dispatch(init).unwrap();
    assert!(page["rows"][0]["preview"].as_str().unwrap().contains("Message 89"));
    assert_eq!(page["rows"][0]["read"], false);
    let opened = offline.dispatch(read).unwrap();
    assert!(opened["body"].as_str().unwrap().contains("Message 89"));
    let handle = opened["original"]["id"].as_i64().unwrap();
    assert_eq!(offline.attachment_bytes(handle, original.len()).unwrap(), original.as_bytes());
}

#[test]
fn condstore_completion_uses_one_select_and_repairs_missing_body() {
    let (_cleanup, _, mut client, mailbox, downloads)=connect_revision(101,Some(10));
    let step=|page:u32|json!({"action":"backfill","page":page});
    for page in 1..=3 {
        assert_eq!(client.dispatch(step(page)).unwrap()["next"],json!((page<3).then_some(page+1)));
    }
    let dir=client.cache.dir.as_ref().unwrap().clone();
    let folder=client.online.as_ref().unwrap().folders[0].id.clone();
    assert_eq!(json_file(&history_receipt(&dir,&folder)),Some(json!([42,101,30101,10])));
    let body_fetches=downloads.lock().unwrap().len();
    {
        let mut server=mailbox.lock().unwrap();
        server.selections=0;
        server.envelope_fetches=0;
    }
    assert_eq!(client.dispatch(step(1)).unwrap()["next"],Value::Null);
    {
        let server=mailbox.lock().unwrap();
        assert_eq!((server.selections,server.envelope_fetches),(1,0));
    }
    assert_eq!(downloads.lock().unwrap().len(),body_fetches);
    // The durable receipt cannot bypass an actually damaged original.
    let page=json_file(&page_file(&dir,&folder,3)).unwrap();
    let body=dir.join(page["rows"][0]["doc"].as_str().unwrap());
    fs::write(&body,b"").unwrap();
    for number in 1..=3 {client.dispatch(step(number)).unwrap();}
    assert_eq!(downloads.lock().unwrap().len(),body_fetches+1);
    assert!(body.metadata().unwrap().len()>0);
}

#[test]
fn condstore_flag_change_and_mid_scan_revision_never_reuse_old_completion() {
    let (_cleanup, init, mut client, mailbox, _)=connect_revision(101,Some(10));
    client.dispatch(json!({"action":"warm"})).unwrap();
    let step=|page:u32|json!({"action":"backfill","page":page});
    for page in 1..=3 {client.dispatch(step(page)).unwrap();}
    let dir=client.cache.dir.as_ref().unwrap().clone();
    let folder=client.online.as_ref().unwrap().folders[0].id.clone();
    {
        let mut server=mailbox.lock().unwrap();
        server.modseq=Some(11);
        server.seen_uid=Some(10001);
    }
    assert_eq!(client.dispatch(step(1)).unwrap()["next"],2);
    // A flag-only revision must not invalidate the base navigation snapshot.
    // The old page remains readable before its fresh flags are reconciled.
    let mut offline=Client::default();
    offline.dispatch(init).unwrap();
    assert_eq!(offline.dispatch(json!({"action":"older"})).unwrap()["number"],2);
    let old_page=offline.dispatch(json!({"action":"older"})).unwrap();
    assert_eq!(old_page["number"],3);
    assert_eq!(old_page["rows"][0]["read"],false);
    assert!(offline.dispatch(json!({"action":"read","folder":0,"key":"imap:42:10001"})).is_ok());
    // Changes during the scan prohibit completion at the successor epoch.
    mailbox.lock().unwrap().modseq=Some(12);
    for page in 2..=3 {client.dispatch(step(page)).unwrap();}
    assert_eq!(json_file(&history_receipt(&dir,&folder)),Some(json!([42,101,30101,10])));
    for page in 1..=3 {client.dispatch(step(page)).unwrap();}
    assert_eq!(json_file(&history_receipt(&dir,&folder)),Some(json!([42,101,30101,12])));
    assert_eq!(json_file(&page_file(&dir,&folder,3)).unwrap()["rows"][0]["read"],true);
    // Server can disable MODSEQ for this mailbox without losing capability.
    mailbox.lock().unwrap().modseq=None;
    assert_eq!(client.dispatch(step(1)).unwrap()["next"],2);
}

#[test]
fn contradictory_condstore_fields_do_not_authorize_completion_shortcut() {
    let (_cleanup, _, mut client, mailbox, downloads)=connect_revision(101,Some(10));
    let step=|page:u32|json!({"action":"backfill","page":page});
    for page in 1..=3 {client.dispatch(step(page)).unwrap();}
    let dir=client.cache.dir.as_ref().unwrap().clone();
    let folder=client.online.as_ref().unwrap().folders[0].id.clone();
    assert_eq!(json_file(&history_receipt(&dir,&folder)),Some(json!([42,101,30101,10])));
    let old=downloads.lock().unwrap().len();
    {
        let mut server=mailbox.lock().unwrap();
        server.ambiguous_modseq=true;
        server.seen_uid=Some(10001);
        server.envelope_fetches=0;
    }
    for page in 1..=3 {
        assert_eq!(client.dispatch(step(page)).unwrap()["next"],json!((page<3).then_some(page+1)));
    }
    assert_eq!(mailbox.lock().unwrap().envelope_fetches,3);
    assert_eq!(downloads.lock().unwrap().len(),old);
    assert_eq!(json_file(&page_file(&dir,&folder,3)).unwrap()["rows"][0]["read"],true);
    // Normal selected epoch remains valid; malformed revision is not a
    // reason to break reading or refreshing real mail.
    assert!(client.online.as_ref().unwrap().selection_valid());
}

#[test]
fn condstore_expunge_reconciles_exact_deleted_uid_and_stable_uidnext() {
    let (_cleanup, init, mut client, mailbox, _)=connect_revision(101,Some(10));
    client.dispatch(json!({"action":"warm"})).unwrap();
    let step=|page:u32|json!({"action":"backfill","page":page});
    for page in 1..=3 {client.dispatch(step(page)).unwrap();}
    let dir=client.cache.dir.as_ref().unwrap().clone();
    let folder=client.online.as_ref().unwrap().folders[0].id.clone();
    let old=json_file(&page_file(&dir,&folder,1)).unwrap();
    let deleted=dir.join(old["rows"][0]["doc"].as_str().unwrap());
    assert!(deleted.exists());
    {
        let mut server=mailbox.lock().unwrap();
        server.total=100; // highest UID expunged, UIDNEXT never decreases
        server.modseq=Some(11);
        assert_eq!(server.uid_next,30101);
    }
    assert_eq!(client.dispatch(step(1)).unwrap()["next"],2);
    assert!(!deleted.exists());
    assert_eq!(client.dispatch(step(2)).unwrap()["next"],Value::Null);
    assert_eq!(json_file(&history_receipt(&dir,&folder)),Some(json!([42,100,30101,11])));
    let mut offline=Client::default();
    offline.dispatch(init).unwrap();
    assert!(offline.dispatch(json!({"action":"read","folder":0,"key":"imap:42:10101"})).is_err());
    assert_eq!(client.dispatch(step(1)).unwrap()["next"],Value::Null);
}

#[test]
fn empty_condstore_mailbox_completes_without_envelope_fetch() {
    let (_cleanup, _, mut client, mailbox, downloads)=connect_revision(0,Some(10));
    mailbox.lock().unwrap().selections=0;
    let step=json!({"action":"backfill","page":1});
    assert_eq!(client.dispatch(step.clone()).unwrap()["next"],Value::Null);
    {
        let account=client.online.as_ref().unwrap();
        let folder=&account.folders[account.folder].id;
        assert_eq!(json_file(&history_receipt(client.cache.dir.as_ref().unwrap(),folder)),Some(json!([42,0,30000,10])));
    }
    assert_eq!(client.dispatch(step).unwrap()["next"],Value::Null);
    let server=mailbox.lock().unwrap();
    assert_eq!((server.selections,server.envelope_fetches),(3,0));
    assert!(downloads.lock().unwrap().is_empty());
}

#[test]
fn explicit_condstore_bad_falls_back_once_but_no_or_disconnect_never_replays() {
    {
        let (_cleanup, _, mut client, mailbox, _)=connect_revision(101,Some(10));
        let visible_revision=client.online.as_ref().unwrap().selected_history_revision();
        assert!(visible_revision.is_some());
        {
            let mut server=mailbox.lock().unwrap();
            server.condstore_bad=true;
            server.selections=0;
            server.strict_selections=0;
            server.envelope_fetches=0;
        }
        client.dispatch(json!({"action":"backfill","page":1})).unwrap();
        client.dispatch(json!({"action":"backfill","page":1})).unwrap();
        let server=mailbox.lock().unwrap();
        assert_eq!((server.selections,server.strict_selections,server.envelope_fetches),(3,1,2));
        let account=client.online.as_ref().unwrap();
        // History borrows the view and restores its exact earlier revision;
        // it must not mark that old view as a freshly observed revision.
        assert_eq!(account.selected_history_revision(),visible_revision);
        assert!(account.history_changed);
        let folder=&account.folders[account.folder].id;
        let dir=client.cache.dir.as_ref().unwrap();
        let page=stored_page(dir,&client.cache.id,folder,1).unwrap();
        assert!(page.get("historyRevision").is_none());
        assert!(!history_receipt(dir,folder).exists());
    }
    for disconnect in [false,true] {
        let (_cleanup, _, mut client, mailbox, _)=connect_revision(101,Some(10));
        {
            let mut server=mailbox.lock().unwrap();
            server.condstore_no=!disconnect;
            server.condstore_disconnect=disconnect;
            server.selections=0;
            server.strict_selections=0;
        }
        assert!(client.dispatch(json!({"action":"backfill","page":1})).is_err());
        assert!(!client.online.as_ref().unwrap().selection_valid());
        let server=mailbox.lock().unwrap();
        assert_eq!((server.selections,server.strict_selections),(1,1));
    }
}

#[test]
fn foreign_tagged_condstore_reply_never_falls_back_or_authorizes_cached_completion() {
    for bad in [false,true] {
        for completed in [false,true] {
            let (_cleanup, _, mut client, mailbox, downloads)=connect_revision(101,Some(10));
            if completed {
                for page in 1..=3 {client.dispatch(json!({"action":"backfill","page":page})).unwrap();}
            }
            let account=client.online.as_ref().unwrap();
            let receipt=history_receipt(client.cache.dir.as_ref().unwrap(),&account.folders[account.folder].id);
            let before=read(&receipt);
            assert_eq!(before.is_some(),completed);
            let body_fetches=downloads.lock().unwrap().len();
            {
                let mut server=mailbox.lock().unwrap();
                server.foreign_condstore_tag=Some(bad);
                server.selections=0;
                server.strict_selections=0;
                server.envelope_fetches=0;
            }
            assert!(client.dispatch(json!({"action":"backfill","page":1})).is_err());
            assert!(!client.online.as_ref().unwrap().selection_valid());
            assert_eq!(read(&receipt),before);
            let server=mailbox.lock().unwrap();
            assert_eq!((server.selections,server.strict_selections,server.envelope_fetches),(1,1,0));
            assert_eq!(downloads.lock().unwrap().len(),body_fetches);
        }
    }
}

#[test]
fn contradictory_uidvalidity_never_authorizes_fetch_or_stale_selection() {
    let (_cleanup, _, mut client, mailbox, _)=connect_revision(101,Some(10));
    {
        let mut server=mailbox.lock().unwrap();
        server.conflicting_epoch=true;
        server.selections=0;
        server.envelope_fetches=0;
    }
    assert!(client.dispatch(json!({"action":"backfill","page":1})).is_err());
    assert!(!client.online.as_ref().unwrap().selection_valid());
    let server=mailbox.lock().unwrap();
    assert_eq!((server.selections,server.envelope_fetches),(1,0));
}

#[test]
fn completed_history_without_modseq_still_reconciles_all_page_envelopes() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect(101);
    let step = |page: u32| json!({"action":"backfill","page":page});
    for page in 1..=3 {
        let reply = client.dispatch(step(page)).unwrap();
        assert_eq!(reply["next"], json!((page < 3).then_some(page + 1)));
    }
    let body_fetches = downloads.lock().unwrap().len();
    assert_eq!(body_fetches, 3);
    {
        let mut server = mailbox.lock().unwrap();
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    for page in 1..=3 {
        let reply = client.dispatch(step(page)).unwrap();
        assert_eq!(reply["next"], json!((page < 3).then_some(page + 1)));
    }
    let server = mailbox.lock().unwrap();
    assert_eq!((server.selections, server.envelope_fetches), (3, 3));
    assert_eq!(downloads.lock().unwrap().len(), body_fetches);
}

#[test]
fn unchanged_uidvalidity_and_count_do_not_hide_old_page_flag_changes() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect(101);
    let step = |page: u32| json!({"action":"backfill","page":page});
    for page in 1..=3 { client.dispatch(step(page)).unwrap(); }
    let account = client.online.as_ref().unwrap();
    let folder = &account.folders[account.folder].id;
    let cache_path = page_file(client.cache.dir.as_ref().unwrap(), folder, 3);
    assert_eq!(json_file(&cache_path).unwrap()["rows"][0]["key"], "imap:42:10001");
    assert_eq!(json_file(&cache_path).unwrap()["rows"][0]["read"], false);
    let body_fetches = downloads.lock().unwrap().len();
    {
        let mut server = mailbox.lock().unwrap();
        // Only an old message flag changes. UIDVALIDITY, EXISTS and all
        // message bytes remain unchanged; no server MODSEQ is available.
        server.seen_uid = Some(10001);
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    assert_eq!(client.dispatch(step(3)).unwrap()["next"], Value::Null);
    assert_eq!(json_file(&cache_path).unwrap()["rows"][0]["read"], true);
    let server = mailbox.lock().unwrap();
    assert_eq!((server.selections, server.envelope_fetches), (1, 1));
    assert_eq!(downloads.lock().unwrap().len(), body_fetches);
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
    let dir = client.cache.dir.as_ref().unwrap();
    let mut page = json_file(&dir.join("page")).unwrap();
    let path = page_file(dir, page["folders"][0]["key"].as_str().unwrap(), 1);
    page["rows"][0]["preview"] = json!("");
    write(&path, &serde_json::to_vec(&page).unwrap()).unwrap();
    mailbox.lock().unwrap().total = 0;
    assert!(client
        .dispatch(json!({"action":"backfill","page":2}))
        .is_err());
    let opened = client
        .dispatch(json!({"action":"read","folder":0,"key":"imap:42:10053"}))
        .unwrap();
    assert_eq!(opened["cached"], true);
    assert!(opened["body"].as_str().unwrap().contains("Message 10053"));
    assert_eq!(opened["rows"][0]["preview"], "Message 10053");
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
    let mut budget = mail_backend::pimalaya::live::LONG_PEEK as usize;
    assert_eq!(previews::extract(doc.clone(), OVERSIZE as u64, None, &mut budget).as_deref(),
        Some("Visible preview"));
    assert_eq!(budget, 0);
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

#[test]
#[cfg(not(target_os = "android"))]
fn partial_transfers_mark_only_dispatched_folders_after_restart() {
    let root = std::env::temp_dir().join(format!("bettermail-partial-transfer-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let owners = ["confirmed", "disconnected", "rejected"].map(|user|
        json!({"host":"imap.invalid","user":user}));
    for owner in &owners {
        let cache = json!({"action":"cache","path":root.join("cache"),
            "dataAnchor":root,"dataPath":root.join("data"),"id":owner,"changes":{"inbox":true}});
        let mut client = Client::default();
        client.desktop_request(cache.clone()).unwrap();
        let (account, mailbox, _) = fixture(7, "transfer");
        let trash = account.trash().unwrap();
        client.online = Some(account);
        let inbox = client.desktop_request(json!({"action":"warm"})).unwrap();
        client.desktop_request(json!({"action":"folder","id":trash})).unwrap();
        if owner["user"] == "confirmed" {
            client.desktop_request(json!({"action":"folder","id":inbox["folder"]})).unwrap();
            client.desktop_request(json!({"action":"batch","path":"trash","id":["imap:42:10007"],
                "folder":inbox["folder"]})).unwrap();
        } else {
            let inbox = client.desktop_request(cache).unwrap();
            let disconnected = owner["user"] == "disconnected";
            mailbox.lock().unwrap().fail = disconnected;
            let destination = if disconnected { json!(trash) } else { inbox["folder"].clone() };
            let batch = json!({"action":"batch","path":"move","id":["imap:42:10007"],
                "folder":inbox["folder"],"changes":{"destination":destination}});
            assert!(client.desktop_request(json!({"action":"resume","liveConnection":true,
                "changes":batch})).is_err());
        }
        assert_eq!(mailbox.lock().unwrap().total, if owner["user"] == "rejected" { 7 } else { 6 });
    }

    let mut offline = Client::default();
    for (folder, expected) in [("inbox", [false, true, false]), ("trash", [true, true, false])] {
        let page = offline.dispatch(json!({"action":"unified","path":root.join("cache"),
            "id":owners,"unifiedFolder":folder})).unwrap();
        for (index, refresh) in expected.into_iter().enumerate() {
            assert_eq!(page["accountCounts"][index]["cached"], true);
            assert_eq!(page["accountCounts"][index]["refreshRequired"], refresh);
        }
        if folder == "inbox" {
            let retained: Vec<_> = page["rows"].as_array().unwrap().iter()
                .filter(|row| row["key"] == "imap:42:10007")
                .map(|row| row["accountIndex"].as_u64().unwrap()).collect();
            assert_eq!(retained, [1, 2]);
        }
    }
}

#[test]
fn swipe_peek_reads_only_the_requested_cached_uid_without_touching_the_reader() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect(5);
    client.dispatch(json!({"action":"warm"})).unwrap();
    let dir = client.cache.dir.clone().unwrap();
    let page = json_file(&dir.join("page")).unwrap();
    let folder = &page["folders"][0]["key"];
    let file = page_file(&dir, folder.as_str().unwrap(), 1);
    let request = json!({"action":"cache-peek","path":init["path"],"owner":init["id"],
        "folderKey":folder,"number":1,"key":"imap:42:10004"});
    let reader = client.dispatch(json!({"action":"read","folder":0,"key":"imap:42:10005"})).unwrap();
    let handle = reader["original"]["id"].as_i64().unwrap();
    let snapshot = fs::read(&file).unwrap();
    let modified = file.metadata().unwrap().modified().unwrap();
    let count = downloads.lock().unwrap().len();
    mailbox.lock().unwrap().total = 0;
    let peeked = client.dispatch(request.clone()).unwrap();
    assert!(peeked["body"].as_str().unwrap().contains("Message 10004"));
    assert!(peeked.get("files").is_none() && peeked.get("original").is_none());
    for (field, value) in [
        ("key", json!("imap:43:10004")),
        ("number", json!(2)),
        ("folderKey", json!("Trash")),
        ("owner", json!({"host":"imap.invalid","user":"absent"})),
    ] {
        let mut wrong = request.clone();
        wrong[field] = value;
        assert!(client.dispatch(wrong).is_err());
    }
    assert!(!dir.parent().unwrap().join(key(identity("imap.invalid","absent"))).exists());
    assert_eq!(downloads.lock().unwrap().len(), count);
    assert_eq!(fs::read(&file).unwrap(), snapshot);
    assert_eq!(file.metadata().unwrap().modified().unwrap(), modified);
    assert_eq!(json_file(&file).unwrap()["rows"][1]["read"], false);
    let mut stale = json_file(&file).unwrap();
    stale["rows"][1]["doc"] = stale["rows"][0]["doc"].clone();
    write(&file, &serde_json::to_vec(&stale).unwrap()).unwrap();
    assert!(client.dispatch(request).is_err());
    let bytes = original(10005);
    assert_eq!(client.attachment_bytes(handle, bytes.len()).unwrap(), bytes.as_bytes());
}

#[test]
fn first_history_batch_updates_list_without_opening_or_refetching() {
    let (_cleanup, init, mut client, _, downloads) = connect(13);
    client.dispatch(json!({"action":"refresh"})).unwrap();
    let merged = json!({"action":"unified","path":init["path"],"id":[init["id"]]});
    assert_eq!(Client::default().dispatch(merged).unwrap()["accountCounts"][0]["missingBodies"], true);
    let reply = client.dispatch(json!({"action":"backfill","page":1})).unwrap();
    let dir = client.cache.dir.clone().unwrap();
    let folder = &client.online.as_ref().unwrap().folders[0].id;
    assert_eq!(reply["previewFolder"], folder.as_str());
    let page = json_file(&page_file(&dir, folder, 1)).unwrap();
    let patches = reply["previewRows"].as_array().unwrap();
    assert_eq!(patches.len(), 13);
    for (patch,row) in patches.iter().zip(page["rows"].as_array().unwrap()) {
        for key in ["key","mid","preview"] { assert_eq!(patch[key],row[key]); }
        assert_eq!(patch["size"],row["bytes"]);
        assert_eq!(row["read"],false);
        assert!(complete_file(&dir.join(row["doc"].as_str().unwrap()),row["bytes"].as_u64().unwrap()));
    }
    let mut offline = Client::default();
    let listing = offline.dispatch(json!({"action":"unified","path":init["path"],"id":[init["id"]]})).unwrap();
    assert_eq!(listing["accountCounts"][0]["missingBodies"], false);
    assert_eq!(listing["rows"].as_array().unwrap().len(), 13);
    assert!(listing["rows"].as_array().unwrap().iter().all(|row| !previews::missing(row)));
    assert_eq!(downloads.lock().unwrap().len(), 1);
}

#[test]
fn preview_backfill_recovers_offline_unified_and_live_refresh_without_another_fetch() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect(6);
    client.dispatch(json!({"action":"warm"})).unwrap();
    mailbox.lock().unwrap().total = 0;
    let dir = client.cache.dir.clone().unwrap();
    let mut page = json_file(&dir.join("page")).unwrap();
    let folder = page["folders"][0]["key"].as_str().unwrap().to_owned();
    let file = page_file(&dir, &folder, 1);
    for row in page["rows"].as_array_mut().unwrap() {
        row["preview"] = json!("");
    }
    page["rows"][1].as_object_mut().unwrap().remove("preview");
    page["rows"][2]["subject"] = json!("History");
    page["rows"][2]["preview"] = json!("History");
    let bytes = serde_json::to_vec(&page).unwrap();
    write(&file, &bytes).unwrap();
    write(&dir.join("page"), &bytes).unwrap();
    let merge = json!({"action":"unified","path":init["path"],"id":[init["id"]]});
    let check = |view: &Value| {
        let rows = view["rows"].as_array().unwrap();
        assert_eq!(rows.len(), 6);
        for row in rows {
            let uid = row["key"].as_str().unwrap().strip_prefix("imap:42:").unwrap();
            assert_eq!(row["preview"], format!("Message {uid}"));
            assert_eq!(row["read"], false);
        }
    };
    let mut offline = Client::default();
    check(&offline.dispatch(merge.clone()).unwrap());
    check(&offline.dispatch(init.clone()).unwrap());
    check(&offline.dispatch(merge.clone()).unwrap());
    assert_eq!(fs::read(&file).unwrap(), bytes);
    let mut repeat = page.clone();
    let mut budget = 0;
    previews::restore(&dir, &page["owner"], &mut repeat, &mut budget);
    check(&repeat);
    assert_eq!(downloads.lock().unwrap().len(), 1);

    // Empty in-memory previews, empty on-disk snippets and freshly loaded
    // envelopes. The first live refresh persists the recovered text.
    let (fresh, _, network) = fixture(6, "fixture");
    client.online = Some(fresh);
    check(&client.dispatch(json!({"action":"refresh"})).unwrap());
    check(&client.dispatch(json!({"action":"warm"})).unwrap());
    assert!(network.lock().unwrap().is_empty());
    check(&json_file(&file).unwrap());
    check(&offline.dispatch(merge).unwrap());
}

#[test]
fn preview_repair_validates_snapshot_and_handles_long_multipart_mail() {
    let (_cleanup, init, mut client, _, _) = connect(7);
    client.dispatch(json!({"action":"warm"})).unwrap();
    let dir = client.cache.dir.clone().unwrap();
    let mut page = json_file(&dir.join("page")).unwrap();
    let owner = page["owner"].clone();
    let folder = page["folders"][0]["key"].as_str().unwrap().to_owned();
    let mail = format!(
        "Message-ID: <copy@example.invalid>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=x\r\n\r\n--x\r\nContent-Type: text/plain\r\n\r\n \r\n--x\r\nContent-Type: text/html\r\n\r\n<style>{}</style><p>News &amp; offers</p>\r\n--x--\r\n",
        " ".repeat(70_000));
    let size = mail.len() as u64;
    let mid = Some("copy@example.invalid".to_owned());
    let doc = document_key(&owner, &folder, "10007", &mid, size, Some(42));
    let path = dir.join(&doc);
    write(&path, mail.as_bytes()).unwrap();
    page["rows"][0] = json!({"id":0,"preview":"","key":"imap:42:10007","mid":mid,"doc":doc,"bytes":size});
    let file = page_file(&dir, &folder, 1);
    write(&file, &serde_json::to_vec(&page).unwrap()).unwrap();
    let merge = json!({"path":init["path"],"id":[init["id"]]});
    let first = || unified(&merge).unwrap()["rows"][0]["preview"].clone();
    assert_eq!(first(), "News & offers");
    let mut budget = MAX_BYTES;
    assert!(previews::extract(path.clone(), size, Some("wrong@example.invalid"), &mut budget).is_none());
    for (field, wrong) in [
        ("key", json!("imap:43:10007")), ("mid", json!("other@example.invalid")),
        ("doc", page["rows"][1]["doc"].clone()), ("bytes", json!(size - 1)),
    ] {
        let mut stale = page.clone();
        stale["rows"][0][field] = wrong;
        let mut budget = MAX_BYTES;
        previews::restore(&dir, &owner, &mut stale, &mut budget);
        assert_eq!(stale["rows"][0]["preview"], "");
    }
    let mut other = page.clone();
    let mut budget = MAX_BYTES;
    previews::restore(&dir, &identity("imap.invalid","other"), &mut other, &mut budget);
    assert_eq!(other["rows"][0]["preview"], "");
    write(&path, mail.replace("copy@", "fake@").as_bytes()).unwrap();
    assert_eq!(first(), "");
    write(&path, &mail.as_bytes()[..100]).unwrap();
    assert_eq!(first(), "");
    write(&path, mail.as_bytes()).unwrap();
    assert_eq!(first(), "News & offers");
}

#[test]
fn reordered_preview_cache_requires_the_exact_live_envelope() {
    let (_cleanup, _, mut client, _, downloads) = connect(17);
    client.dispatch(json!({"action":"refresh"})).unwrap();
    let account = client.online.as_ref().unwrap();
    let dir = client.cache.dir.as_ref().unwrap();
    let file = page_file(dir, &account.folders[0].id, 1);
    let mut saved = json_file(&file).unwrap();
    let mut incoming = saved.clone();
    for row in incoming["rows"].as_array_mut().unwrap() { row["preview"] = Value::Null; }
    incoming["rows"][0]["preview"] = json!("Already visible");
    let rows = saved["rows"].as_array_mut().unwrap();
    for row in rows.iter_mut() { row["preview"] = row["key"].clone(); }
    rows[1]["mid"] = json!("");
    rows[2]["bytes"] = json!(999999);
    rows[3]["mid"] = json!("another-message");
    rows[4].as_object_mut().unwrap().remove("mid");
    rows[5]["mid"] = json!(false);
    rows[6]["preview"] = rows[6]["subject"].clone();
    rows[7]["preview"] = json!("界".repeat(200));
    let mut corrupt = rows[8].clone();
    corrupt["doc"] = rows[9]["doc"].clone();
    rows.reverse();
    rows.insert(0, corrupt);
    for (field, value) in [("owner",json!(["imap.invalid","other"])), ("uidValidity",json!(41))] {
        let mut foreign = saved.clone();
        foreign[field] = value;
        write(&file, &serde_json::to_vec(&foreign).unwrap()).unwrap();
        let mut view = incoming.clone();
        client.cache.restore_previews(account, &mut view);
        assert!(view == incoming);
    }
    write(&file, &serde_json::to_vec(&saved).unwrap()).unwrap();
    client.cache.restore_previews(account, &mut incoming);
    let rows = incoming["rows"].as_array().unwrap();
    assert_eq!(rows[0]["preview"], "Already visible");
    for i in [2, 3, 4, 5, 6, 8] { assert!(rows[i]["preview"].is_null(), "row {i}"); }
    assert_eq!(rows[7]["preview"], "界".repeat(181));
    for i in [1, 9, 16] { assert_eq!(rows[i]["preview"], rows[i]["key"]); }
    assert!(downloads.lock().unwrap().is_empty());
}

#[test]
fn swipe_preview_checks_the_current_folder_directory_and_exact_page() {
    let (_cleanup, init, mut client, _, downloads) = connect(19);
    client.dispatch(json!({"action":"warm"})).unwrap();
    let dir = client.cache.dir.as_ref().unwrap();
    let current = dir.join("page");
    let mut latest = json_file(&current).unwrap();
    let folder = latest["folders"][0]["key"].as_str().unwrap().to_owned();
    let mut request = json!({"path":init["path"],"owner":init["id"],"folderKey":folder,
        "number":1,"key":"imap:42:10019"});
    assert!(peek(&request).is_ok());
    for number in [0, 2, u32::MAX as u64 + 1] {
        request["number"] = json!(number);
        assert!(peek(&request).is_err());
    }
    request["number"] = json!(1);
    for (k, v) in [("owner",json!(["imap.invalid","other"])), ("rows",Value::Null), ("folders",json!([]))] {
        let mut wrong = latest.clone();
        wrong[k] = v;
        write(&current, &serde_json::to_vec(&wrong).unwrap()).unwrap();
        assert!(peek(&request).is_err());
    }
    latest["folders"].as_array_mut().unwrap().reverse();
    write(&current, &serde_json::to_vec(&latest).unwrap()).unwrap();
    assert!(peek(&request).is_ok());
    write(&pending_transfer(dir, &folder), b"pending").unwrap();
    assert!(peek(&request).is_err());
    assert_eq!(downloads.lock().unwrap().len(), 1);
}

#[test]
fn warmed_first_page_completes_parked_history_and_repairs_missing_originals() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect_revision(107, Some(10));
    let step = |page: u32| json!({"action":"backfill","page":page,"id":init["id"]});
    let warmed = client.dispatch(json!({"action":"warm"})).unwrap();
    assert_eq!(warmed["rows"][0]["preview"], "Message 10107");
    let dir = client.cache.dir.clone().unwrap();
    let folder = client.online.as_ref().unwrap().folders[0].id.clone();
    let receipt = history_receipt(&dir, &folder);
    client.dispatch(json!({"action":"history-start"})).unwrap();
    assert_eq!(client.dispatch(step(2)).unwrap()["next"], 3);
    assert!(!receipt.exists());
    assert_eq!(client.dispatch(step(3)).unwrap()["next"], Value::Null);
    assert_eq!(json_file(&receipt), Some(json!([42,107,30107,10])));
    let downloaded = downloads.lock().unwrap().len();
    let last = page_file(&dir, &folder, 3);
    let original_path = dir.join(json_file(&last).unwrap()["rows"][0]["doc"].as_str().unwrap());
    let stamp = last.metadata().unwrap().modified().unwrap();
    {
        let mut server = mailbox.lock().unwrap();
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    assert_eq!(client.dispatch(step(2)).unwrap(), json!({"next":null}));
    {
        let server = mailbox.lock().unwrap();
        assert_eq!((server.selections, server.envelope_fetches), (1, 0));
    }
    assert_eq!(downloads.lock().unwrap().len(), downloaded);
    assert_eq!(last.metadata().unwrap().modified().unwrap(), stamp);
    fs::remove_file(&original_path).unwrap();
    assert_eq!(client.dispatch(step(2)).unwrap()["next"], 3);
    assert_eq!(client.dispatch(step(3)).unwrap()["next"], Value::Null);
    assert_eq!(downloads.lock().unwrap().len(), downloaded + 1);
    assert_eq!(fs::read_to_string(original_path).unwrap(), original(10007));
}

#[test]
fn changed_history_reuses_the_probe_selection_and_preserves_the_reader() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect_revision(104, Some(10));
    let step = |page: u32| json!({"action":"backfill","page":page});
    client.dispatch(json!({"action":"warm"})).unwrap();
    for page in 2..=3 { client.dispatch(step(page)).unwrap(); }
    let dir = client.cache.dir.clone().unwrap();
    let folder = client.online.as_ref().unwrap().folders[0].id.clone();
    let receipt = history_receipt(&dir, &folder);
    assert_eq!(json_file(&receipt), Some(json!([42,104,30104,10])));
    let downloaded = downloads.lock().unwrap().len();
    let opened = client.dispatch(json!({"action":"read","folder":0,"key":"imap:42:10104"})).unwrap();
    let handle = opened["original"]["id"].as_i64().unwrap();
    for (page, revision) in [(2, 11), (1, 12)] {
        {
            let mut server = mailbox.lock().unwrap();
            server.modseq = Some(revision);
            server.seen_uid = Some(10001);
            server.selections = 0;
            server.envelope_fetches = 0;
        }
        assert_eq!(client.dispatch(step(page)).unwrap()["next"], page + 1);
        {
            let server = mailbox.lock().unwrap();
            assert_eq!((server.selections,server.envelope_fetches), (1,1));
        }
        for n in page+1..=3 { client.dispatch(step(n)).unwrap(); }
        let last = json_file(&page_file(&dir, &folder, 3)).unwrap();
        assert_eq!(last["rows"][3]["read"], true);
        // A page-two start cannot publish a receipt across an older page one.
        let expected = if page == 2 { 10 } else { 12 };
        assert_eq!(json_file(&receipt), Some(json!([42,104,30104,expected])));
        let body = original(10104);
        assert!(client.online.as_ref().unwrap().pending(0));
        assert_eq!(client.files.fetch_raw(&json!(handle)).unwrap(), body.as_bytes());
    }
    assert_eq!(downloads.lock().unwrap().len(), downloaded);
}

#[test]
fn projected_history_requires_exact_folder_epoch_and_canonical_row_identity() {
    let (_cleanup, _, mut client, mailbox, _) = connect_revision(57, Some(11));
    let step = |page: u32| json!({"action":"backfill","page":page});
    for page in 1..=2 { client.dispatch(step(page)).unwrap(); }
    let dir = client.cache.dir.as_ref().unwrap();
    let account = client.online.as_ref().unwrap();
    let folder = &account.folders[0].id;
    let revision = account.selected_history_revision().unwrap();
    let path = page_file(dir, folder, 2);
    let page = json_file(&path).unwrap();
    let valid = || complete_history_cache(dir, &client.cache.id, folder, revision);
    assert!(valid());
    for (field, value) in [
        ("folder", json!(999)), ("number", json!(1)), ("uidValidity", json!(43)),
        ("owner", json!(["imap.invalid","other"])), ("revision", json!([42,57,30056])),
        ("historyRevision", json!([42,57,30057,12])), ("rows", json!([])),
    ] {
        let mut invalid = page.clone();
        invalid[field] = value;
        write(&path, &serde_json::to_vec(&invalid).unwrap()).unwrap();
        assert!(!valid(), "{field}");
    }
    for (field, value) in [
        ("key", json!("imap:42:010007")), ("key", json!("imap:42:+10007")),
        ("mid", json!(false)), ("doc", page["rows"][1]["doc"].clone()),
        ("bytes", json!(1)),
    ] {
        let mut invalid = page.clone();
        invalid["rows"][0][field] = value;
        write(&path, &serde_json::to_vec(&invalid).unwrap()).unwrap();
        assert!(!valid(), "{field}");
    }
    write(&path, &serde_json::to_vec(&page).unwrap()).unwrap();
    assert!(valid());
    {
        let mut server = mailbox.lock().unwrap();
        server.epoch += 1;
        server.envelope_fetches = 0;
    }
    assert!(client.dispatch(step(2)).is_err());
    assert!(!client.online.as_ref().unwrap().selection_valid());
    assert_eq!(mailbox.lock().unwrap().envelope_fetches, 0);
}

#[test]
fn independent_swipe_reads_paintable_text_before_history_select_returns() {
    use std::sync::mpsc::channel;
    use std::time::{Duration, Instant};
    let (_cleanup, init, mut client, mailbox, downloads) = connect_revision(61, Some(17));
    client.dispatch(json!({"action":"warm"})).unwrap();
    let step = json!({"action":"backfill","page":2});
    assert!(client.dispatch(step.clone()).unwrap()["next"].is_null());
    let folder = &client.online.as_ref().unwrap().folders[0].id;
    let request = json!({"action":"cache-peek","path":init["path"],"owner":init["id"],
        "folderKey":folder,"number":1,"key":"imap:42:10060"});
    let (started, wait) = channel();
    let (release, gate) = channel();
    let downloaded = downloads.lock().unwrap().len();
    mailbox.lock().unwrap().select_gate = Some((started, gate));
    let worker = std::thread::spawn(move || {
        wait.recv_timeout(Duration::from_secs(5)).unwrap();
        let start = Instant::now();
        let view = Client::default().dispatch(request).unwrap();
        assert_eq!(view["key"], "imap:42:10060");
        assert!(view["body"].as_str().unwrap().contains("Message 10060"));
        assert!(view.get("original").is_none() && view.get("files").is_none());
        eprintln!("cache-peek to useful body before SELECT release us {}", start.elapsed().as_micros());
        release.send(()).unwrap();
    });
    assert_eq!(client.dispatch(step).unwrap(), json!({"next":null}));
    worker.join().unwrap();
    assert_eq!(downloads.lock().unwrap().len(), downloaded);
}

#[test]
fn unchanged_condstore_refresh_keeps_visible_rows_without_refetching_flags() {
    let (_cleanup, _, mut client, mailbox, downloads) = connect_revision(143, Some(10));
    let refresh = json!({"action":"refresh"});
    let warm = json!({"action":"warm"});
    let initial = client.dispatch(warm.clone()).unwrap();
    let dir = client.cache.dir.clone().unwrap();
    let snapshot = dir.join("page");
    let stamp = snapshot.metadata().unwrap().modified().unwrap();
    let fetched = downloads.lock().unwrap().len();
    {
        let mut server = mailbox.lock().unwrap();
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    let view = client.dispatch(refresh.clone()).unwrap();
    assert!(view["rows"] == initial["rows"]);
    client.dispatch(warm.clone()).unwrap();
    assert_eq!(stamp, snapshot.metadata().unwrap().modified().unwrap());
    assert_eq!(downloads.lock().unwrap().len(), fetched);
    {
        let mut server = mailbox.lock().unwrap();
        assert_eq!((server.selections, server.envelope_fetches), (1,0));
        server.seen_uid = Some(10143);
        server.modseq = Some(11);
    }
    let changed = client.dispatch(refresh.clone()).unwrap();
    assert_eq!(changed["rows"][0]["read"], true);
    assert_eq!(changed["rows"][0]["preview"], "Message 10143");
    assert_eq!(mailbox.lock().unwrap().envelope_fetches, 1);
    // Even a numerically equal MODSEQ must not mask a changed sequence window.
    {
        let mut server = mailbox.lock().unwrap();
        server.total += 1;
        server.uid_next += 1;
    }
    let delivered = client.dispatch(refresh.clone()).unwrap();
    assert_eq!(delivered["rows"][0]["key"], "imap:42:10144");
    assert_eq!(delivered["rows"][1]["preview"], "Message 10143");
    client.dispatch(warm).unwrap();
    assert_eq!(downloads.lock().unwrap().last().unwrap(), &vec![10144]);
    assert_eq!(mailbox.lock().unwrap().envelope_fetches, 2);
    mailbox.lock().unwrap().epoch += 1;
    let replaced = client.dispatch(refresh).unwrap();
    assert_eq!(replaced["rows"][0]["key"], "imap:43:10144");
    assert_ne!(replaced["rows"][0]["preview"], "Message 10144");
    assert_eq!(mailbox.lock().unwrap().envelope_fetches, 3);
}

#[test]
fn unproven_refresh_revision_never_reuses_visible_flags() {
    let (_cleanup, _, mut client, mailbox, _) = connect_revision(67, Some(12));
    let refresh = json!({"action":"refresh"});
    {
        let mut server = mailbox.lock().unwrap();
        server.ambiguous_modseq = true;
        server.envelope_fetches = 0;
        server.seen_uid = Some(10067);
    }
    assert_eq!(client.dispatch(refresh.clone()).unwrap()["rows"][0]["read"], true);
    {
        let mut server = mailbox.lock().unwrap();
        server.ambiguous_modseq = false;
        server.modseq = None;
        server.seen_uid = None;
    }
    assert_eq!(client.dispatch(refresh.clone()).unwrap()["rows"][0]["read"], false);
    mailbox.lock().unwrap().seen_uid = Some(10067);
    assert_eq!(client.dispatch(refresh.clone()).unwrap()["rows"][0]["read"], true);
    assert_eq!(mailbox.lock().unwrap().envelope_fetches, 3);
    mailbox.lock().unwrap().condstore_no = true;
    assert!(client.dispatch(refresh).is_err());
    assert!(!client.online.as_ref().unwrap().selection_valid());
}

#[test]
#[cfg(not(target_os = "android"))]
fn parked_navigation_selects_only_the_requested_page() {
    let (_cleanup, init, mut client, mailbox, downloads) = connect_revision(113, Some(8));
    client.dispatch(json!({"action":"warm"})).unwrap();
    let initial = downloads.lock().unwrap().len();
    let resume = |action:&str| json!({"action":"resume","liveConnection":true,
        "id":init["id"],"changes":{"action":action}});
    client.park_mailbox().unwrap();
    client.dispatch(init.clone()).unwrap();
    {
        let mut server = mailbox.lock().unwrap();
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    let second = client.dispatch(resume("older")).unwrap();
    assert_eq!(second["number"], 2);
    assert_eq!(second["rows"][0]["key"], "imap:42:10063");
    {
        let server = mailbox.lock().unwrap();
        assert_eq!((server.selections,server.envelope_fetches), (1,1));
    }
    client.park_mailbox().unwrap();
    client.dispatch(init.clone()).unwrap();
    let same = client.dispatch(resume("refresh")).unwrap();
    assert_eq!(same["number"], 2);
    assert!(same["rows"] == second["rows"]);
    {
        let mut server = mailbox.lock().unwrap();
        assert_eq!((server.selections,server.envelope_fetches), (2,1));
        server.modseq = Some(9);
        server.seen_uid = Some(10063);
    }
    client.park_mailbox().unwrap();
    client.dispatch(init.clone()).unwrap();
    let updated = client.dispatch(resume("refresh")).unwrap();
    assert_eq!(updated["rows"][0]["read"], true);
    assert_eq!(downloads.lock().unwrap().len(), initial);
    let server = mailbox.lock().unwrap();
    assert_eq!((server.selections,server.envelope_fetches), (3,2));
}

#[test]
fn visible_refresh_after_rejected_selection_revalidates_before_reuse() {
    let (_cleanup, _, mut client, mailbox, _) = connect_revision(63, Some(9));
    let refresh = json!({"action":"refresh"});
    {
        let mut server = mailbox.lock().unwrap();
        server.condstore_no = true;
        server.selections = 0;
        server.envelope_fetches = 0;
    }
    assert!(client.dispatch(refresh.clone()).is_err());
    {
        let mut server = mailbox.lock().unwrap();
        server.condstore_no = false;
        server.seen_uid = Some(10063);
    }
    let fresh = client.dispatch(refresh.clone()).unwrap();
    assert_eq!(fresh["rows"][0]["read"], true);
    assert!(client.online.as_ref().unwrap().selection_valid());
    let stable = client.dispatch(refresh).unwrap();
    assert!(stable["rows"] == fresh["rows"]);
    let server = mailbox.lock().unwrap();
    assert_eq!((server.selections, server.envelope_fetches), (3,1));
}
