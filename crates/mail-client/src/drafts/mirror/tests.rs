use super::*;
use crate::Client;
use std::{
    collections::{BTreeMap, VecDeque},
    io,
    sync::{Arc, Mutex},
};

#[derive(Default)]
struct Store {
    messages: BTreeMap<u32, String>,
    epoch: u32,
    next: u32,
    lose_receipt: bool,
    expunged: Vec<u32>,
    selected: String,
}

struct Wire {
    store: Arc<Mutex<Store>>,
    replies: VecDeque<u8>,
    literal: Option<(String, usize)>,
    pending: Vec<u8>,
}

impl Read for Wire {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        self.replies.read(out)
    }
}

impl Write for Wire {
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.pending.extend_from_slice(bytes);
        let mut s = self.store.lock().unwrap();
        while self.pending.ends_with(b"\r\n") {
            if let Some((tag, len)) = self.literal.take() {
                assert_eq!(self.pending.len(), len + 2);
                self.pending.truncate(len);
                let raw = String::from_utf8(std::mem::take(&mut self.pending)).unwrap();
                let uid = s.next;
                s.messages.insert(uid, raw);
                s.next += 1;
                let receipt = if std::mem::take(&mut s.lose_receipt) {
                    String::new()
                } else {
                    format!("[APPENDUID {} {uid}] ", s.epoch)
                };
                write!(self.replies, "{tag} OK {receipt}saved\r\n")?;
                continue;
            }
            let line = String::from_utf8(std::mem::take(&mut self.pending)).unwrap();
            let (tag, cmd) = line.trim_end().split_once(' ').unwrap();
            let words: Vec<_> = cmd.split_whitespace().collect();
            match words[0] {
                "LOGIN"=>(),
                "CAPABILITY"=>write!(self.replies,"* CAPABILITY IMAP4rev1 UIDPLUS\r\n")?,
                "LIST"=>write!(self.replies,"* LIST () \"/\" INBOX\r\n* LIST (\\Drafts) \"/\" Borradores\r\n* LIST () \"/\" Drafts\r\n")?,
                "SELECT"=>{
                    s.selected=words[1].trim_matches('"').to_owned();
                    let epoch=if s.selected=="Borradores"{s.epoch}else{assert!(s.selected.eq_ignore_ascii_case("INBOX"));42};
                    write!(self.replies,"* 0 EXISTS\r\n* OK [UIDVALIDITY {epoch}] epoch\r\n* OK [UIDNEXT {}] next\r\n",s.next)?;
                }
                "APPEND"=>{
                    assert!(cmd.contains("Borradores") && cmd.contains("\\Draft"));
                    let len=words.last().unwrap().trim_matches(['{','}']).parse().unwrap();
                    self.literal=Some((tag.to_owned(),len));
                    write!(self.replies,"+ continue\r\n")?;
                    continue;
                }
                "UID"=>{
                    assert_eq!(s.selected,"Borradores");
                    match words[1] {
                        "SEARCH"=>{
                            let needle=words.last().unwrap().trim_matches('"');
                            write!(self.replies,"* SEARCH")?;
                            for (uid,raw) in &s.messages {
                                if raw.contains(needle) {write!(self.replies," {uid}")?;}
                            }
                            write!(self.replies,"\r\n")?;
                        }
                        "FETCH"=>{
                            let uid=words[2].parse::<u32>().unwrap();
                            assert!(cmd.contains("BODY.PEEK[]"));
                            let raw=&s.messages[&uid];
                            write!(self.replies,"* 1 FETCH (UID {uid} BODY[] {{{}}}\r\n{raw})\r\n",raw.len())?;
                        }
                        "STORE"=>assert!(cmd.contains("\\Deleted")),
                        "EXPUNGE"=>{
                            let uid=words[2].parse::<u32>().unwrap();
                            assert!(s.messages.remove(&uid).is_some());
                            s.expunged.push(uid);
                        }
                        _=>panic!("{cmd}"),
                    }
                }
                _=>panic!("{cmd}"),
            }
            write!(self.replies, "{tag} OK done\r\n")?;
        }
        Ok(bytes.len())
    }
}

struct Cleanup(PathBuf);
impl Drop for Cleanup {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn offline_draft_lost_append_receipt_replace_and_discard_are_uid_scoped() {
    let root = std::env::temp_dir().join(format!("bettermail-mirror-{}", nonce()));
    crate::cache::private_dir(&root).unwrap();
    let _cleanup = Cleanup(root.clone());
    let owner = json!({"host":"mail.example.invalid","user":"one@example.invalid"});
    let cache = json!({"action":"cache","path":root.join("cache"),"dataAnchor":root,"dataPath":root.join("data"),"id":owner});
    let store = Arc::new(Mutex::new(Store {
        epoch: 11,
        next: 17,
        lose_receipt: true,
        ..Default::default()
    }));
    let connect = || {
        let wire = Wire {
            store: store.clone(),
            replies: b"* OK ready\r\n".to_vec().into(),
            literal: None,
            pending: Vec::new(),
        };
        Account::imaps(wire, "one@example.invalid", "dummy", false).unwrap()
    };
    let mut client = Client::default();
    let call = |c: &mut Client, r: &Value| c.request_value(&r.to_string());
    assert_eq!(call(&mut client, &cache)["empty"], true);
    let save = json!({"action":"draft-save","owner":owner,"createToken":nonce(),"changes":{"body":"Offline text"}});
    let key = call(&mut client, &save)["draft"]["id"].clone();
    assert!(key.is_string());
    let listing = json!({"action":"draft-list","owner":owner});
    let pending = call(&mut client, &listing);
    assert_eq!(pending["drafts"][0]["providerSynced"], false);
    assert!(pending["drafts"][0].get("providerKey").is_none());
    let sync = json!({"action":"draft-sync","owner":owner,"draftId":key});
    assert_eq!(call(&mut client, &sync)["draftSynced"], false);
    client.online = Some(connect());
    let mut wrong = sync.clone();
    wrong["owner"]["user"] = json!("other@example.invalid");
    assert_eq!(call(&mut client, &wrong)["draftSynced"], false);
    assert_eq!(call(&mut client, &sync)["draftSynced"], false);
    assert_eq!(store.lock().unwrap().messages.len(), 1);
    drop(client);
    let mut client = Client::default();
    call(&mut client, &cache);
    client.online = Some(connect());
    assert_eq!(call(&mut client, &sync)["draftSynced"], true);
    assert_eq!(call(&mut client, &sync)["draftSynced"], true);
    assert_eq!(store.lock().unwrap().next, 18);
    let listed = call(&mut client, &listing);
    assert_eq!(listed["drafts"][0]["providerFolder"], "Borradores");
    assert_eq!(listed["drafts"][0]["providerKey"], "imap:11:17");
    assert_eq!(listed["drafts"][0]["providerSynced"], true);
    let edit = json!({"action":"draft-save","owner":owner,"id":key,"revision":1,"changes":{"bcc":"hidden@example.invalid","body":"second","attachments":[{"name":"file.bin","type":"application/octet-stream","size":3,"data":"YWJj"}]}});
    assert_eq!(call(&mut client, &edit)["draft"]["revision"], 2);
    let newer = call(&mut client, &listing);
    assert_eq!(newer["drafts"][0]["providerKey"], "imap:11:17");
    assert_eq!(newer["drafts"][0]["providerSynced"], false);
    store.lock().unwrap().epoch = 12;
    assert_eq!(call(&mut client, &sync)["draftSynced"], false);
    assert_eq!(store.lock().unwrap().next, 18);
    store.lock().unwrap().epoch = 11;
    let original = store.lock().unwrap().messages.remove(&17).unwrap();
    store.lock().unwrap().messages.insert(99, original.clone());
    assert_eq!(call(&mut client, &sync)["draftSynced"], false);
    {
        let mut s = store.lock().unwrap();
        assert_eq!(s.next, 18);
        assert!(s.expunged.is_empty());
        s.messages.remove(&99);
        s.messages.insert(17, original);
    }
    assert_eq!(call(&mut client, &sync)["draftSynced"], true);
    {
        let s = store.lock().unwrap();
        assert_eq!(s.messages.len(), 1);
        assert!(s.selected.eq_ignore_ascii_case("inbox"));
        assert_eq!(s.expunged, [17]);
        assert!(s.messages[&18].contains("Bcc: hidden@example.invalid"));
        assert!(s.messages[&18].contains("file.bin"));
    }
    let discard = json!({"action":"draft-delete","owner":owner,"id":key,"revision":2});
    assert_eq!(call(&mut client, &discard)["deleted"], true);
    let mut view = json!({});
    refresh(&client.cache, client.online.as_mut().unwrap(), &mut view);
    assert!(store.lock().unwrap().messages.is_empty());
    assert_eq!(store.lock().unwrap().expunged, [17, 18]);
    assert!(client.online.unwrap().selection_valid());
}
