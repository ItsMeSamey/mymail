use super::{reconcile, register, sync_authenticated_buffered, Db, Mailbox, PageReport};
use std::fs;
use std::io::{self, BufReader, Cursor, Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};

struct Profile { dir: PathBuf, file: PathBuf, mailbox: Mailbox }

impl Profile {
    fn new() -> Self {
        static NEXT: AtomicUsize = AtomicUsize::new(0);
        let dir = loop {
            let path = std::env::temp_dir().join(format!("imap-author-test-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
            match fs::create_dir(&path) {
                Ok(()) => break path,
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => (),
                Err(e) => panic!("could not create fixture directory: {e}"),
            }
        };
        let file = dir.join("mail.sqlite");
        let mailbox = Mailbox {
            account: "owner@example.invalid".into(), host: "server.example.invalid".into(),
            port: 993, mailbox: "INBOX".into(),
        };
        register(&file, &mailbox).unwrap();
        Self { dir, file, mailbox }
    }

    fn page(&self, epoch: u32, next: u32, uid: u32, from: &str) -> Result<PageReport, String> {
        let message = format!("From: {from}\r\nSubject: Synthetic {uid}\r\nContent-Type: text/plain\r\n\r\nBody.");
        let data = format!(
            "* OK [UIDVALIDITY {epoch}] epoch\r\n* OK [UIDNEXT {next}] next\r\nM1 OK selected\r\n* 1 FETCH (UID {uid} FLAGS () BODY[]<0> {{{}}}\r\n{message})\r\nM2 OK fetched\r\n",
            message.len()
        );
        sync_authenticated_buffered(&self.file, &self.mailbox,
            &mut BufReader::new(Wire(Cursor::new(data.into_bytes()))))
    }

    fn authors(&self, active_only: bool) -> Vec<(i64, i64, String, String)> {
        let db = Db::open_readonly(&self.file).unwrap();
        let sql = if active_only {
            c"SELECT a.message_id,a.position,a.address,a.label FROM mail_authors a JOIN messages m ON m.id=a.message_id ORDER BY a.message_id,a.position"
        } else {
            c"SELECT message_id,position,address,label FROM mail_authors ORDER BY message_id,position"
        };
        let query = db.prepare(sql).unwrap();
        let mut rows = Vec::new();
        while query.row().unwrap() {
            rows.push((query.integer(0), query.integer(1),
                String::from_utf8(query.bytes(2).unwrap()).unwrap(),
                String::from_utf8(query.bytes(3).unwrap()).unwrap()));
        }
        rows
    }
}

impl Drop for Profile {
    fn drop(&mut self) { let _ = fs::remove_dir_all(&self.dir); }
}

struct Wire(Cursor<Vec<u8>>);
impl Read for Wire {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> { self.0.read(out) }
}
impl Write for Wire {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> { Ok(bytes.len()) }
    fn flush(&mut self) -> io::Result<()> { Ok(()) }
}

const AUTHORS: &str = "=?UTF-8?Q?Decoy=40else.invalid?= <real@example.invalid>, \"Other, Name\" <second@example.invalid>";

#[test]
fn ordered_mailboxes_follow_message_identity_through_stage_publish_and_expunge() {
    let f = Profile::new();
    f.page(7, 2, 1, "Previous <old@example.invalid>").unwrap();
    let previous = f.authors(true);
    assert_eq!(previous.len(), 1);
    assert_eq!(previous[0].2, "old@example.invalid");
    let old_id = previous[0].0;

    assert!(!f.page(8, 34, 1, AUTHORS).unwrap().caught_up);
    assert_eq!(f.authors(true), previous);
    let staged = f.authors(false);
    assert_eq!(staged.len(), 3);
    assert_eq!(staged[0], previous[0]);
    let replacement_id = staged[1].0;
    assert_ne!(replacement_id, old_id);
    assert_eq!(staged[1], (replacement_id, 0, "real@example.invalid".into(), "Decoy@else.invalid".into()));
    assert_eq!(staged[2], (replacement_id, 1, "second@example.invalid".into(), "Other, Name".into()));

    assert!(f.page(8, 34, 33, "Survivor <survivor@example.invalid>").unwrap().caught_up);
    let published = f.authors(true);
    assert_eq!(published, f.authors(false));
    assert_eq!(published.len(), 3);
    assert_eq!(published[..2], staged[1..]);
    assert_eq!(published[2].2, "survivor@example.invalid");
    assert_ne!(published[2].0, old_id);
    assert_ne!(published[2].0, replacement_id);

    // UID 1 was expunged. Tagged OK confirms the absence and UID 33 remains.
    let flags = b"* 1 EXISTS\r\n* OK [UIDVALIDITY 8] epoch\r\n* OK [UIDNEXT 34] next\r\nR1 OK selected\r\n* 1 FETCH (UID 33 FLAGS ())\r\nR2 OK complete\r\n";
    let report = reconcile::reconcile_buffered(&f.file, &f.mailbox, &mut BufReader::new(Wire(Cursor::new(flags.to_vec())))).unwrap();
    assert_eq!(report.removed, 1);
    assert_eq!(f.authors(false), published[2..]);
    assert_eq!(f.authors(true), published[2..]);
}

#[test]
fn metadata_failure_rolls_back_message_its_first_author_and_uid_checkpoint() {
    let f = Profile::new();
    f.page(42, 2, 1, "First <first@example.invalid>").unwrap();
    let saved = f.authors(true);
    assert_eq!(saved.len(), 1);
    let db = Db::open(&f.file).unwrap();
    db.exec(c"CREATE TRIGGER fail_second_author BEFORE INSERT ON mail_authors WHEN NEW.position=1 BEGIN SELECT RAISE(ABORT,'fixture rejected second author'); END").unwrap();
    assert!(f.page(42, 3, 2, AUTHORS).is_err());
    assert_eq!(f.authors(false), saved);
    assert_eq!(super::scalar(&db, c"SELECT count(*) FROM imap_messages").unwrap(), 1);
    assert_eq!(super::scalar(&db, c"SELECT through_uid FROM remote").unwrap(), 1);
    db.exec(c"DROP TRIGGER fail_second_author").unwrap();
    assert_eq!(f.page(42, 3, 2, AUTHORS).unwrap().added, 1);
    let recovered = f.authors(true);
    assert_eq!(recovered.len(), 3);
    assert_eq!(recovered[0], saved[0]);
    assert_eq!(recovered[1].2, "real@example.invalid");
    assert_eq!(recovered[2].2, "second@example.invalid");
}

#[test]
fn only_complete_active_inbox_source_can_seed_a_direct_reply() {
    let f = Profile::new();
    f.page(7, 2, 1, "From <author@example.invalid>\r\nReply-To: Reply <reply@example.invalid>\r\nBcc: private@example.invalid\r\nReferences: <root@epoch7>\r\nMessage-ID: <epoch7@source>").unwrap();
    let mut app = crate::App::open(&f.file);
    let id = app.messages[0].0;
    app.select_message(id);
    let drawn = app.drawn_reply().unwrap();
    let edit = app.reply_draft(drawn).unwrap();
    assert_eq!(edit.fields().to, "reply@example.invalid");
    assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().message_id(), "<epoch7@source>");
    assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().references().as_deref(), Some("<root@epoch7> <epoch7@source>"));
    assert!(edit.fields().bcc.is_empty() && edit.fields().cc.is_empty());
    assert_eq!(edit.fields().body, "\n\n> Body.");
    assert!(f.page(8, 2, 1, "Next <next@example.invalid>").unwrap().caught_up);
    assert!(app.reply_draft(drawn).is_none());
    app.reload();
    app.select_message(app.messages[0].0);
    let next = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(next.fields().to, "next@example.invalid");
    assert!(next.fields().in_reply_to.is_none());
}
