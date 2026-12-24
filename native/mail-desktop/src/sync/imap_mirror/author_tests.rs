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
        self.page_raw(epoch, next, uid, &message)
    }

    fn page_raw(&self, epoch: u32, next: u32, uid: u32, message: &str) -> Result<PageReport, String> {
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

#[test]
fn complete_attachment_marker_follows_local_id_through_v4_upgrade_epoch_switch_and_rollback() {
    use crate::store::{PageRequest, Store};
    #[cfg(feature = "legacy-ui")]
    use smallthingz_native_ui::mail::inbox_row::ATTACHMENT;
    let f = Profile::new();
    let raw = "Subject: Fixture\r\nContent-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nBody\r\n--b\r\nContent-Type: application/pdf\r\n\r\n%PDF\r\n--b--\r\n";
    f.page_raw(7, 2, 1, raw).unwrap();
    let store = Store::open(&f.file).unwrap();
    let flags = || store.message_page(1, PageRequest::Newest).unwrap().rows.into_iter().map(|row| {
        #[cfg(feature = "legacy-ui")]
        assert_eq!(row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", false).plan & ATTACHMENT != 0, row.2.has_attachments);
        (row.0, row.2.has_attachments)
    }).collect::<Vec<_>>();
    let db = Db::open(&f.file).unwrap();
    let old = flags()[0].0;
    assert_eq!(flags(), [(old,true)]);
    db.exec(c"BEGIN IMMEDIATE; ALTER TABLE imap_messages DROP COLUMN has_attachments; PRAGMA user_version=4; COMMIT").unwrap();
    let before = fs::read(&f.file).unwrap();
    assert_eq!(flags(), [(old,false)]); // Old complete raw is not re-parsed on list open.
    assert_eq!(fs::read(&f.file).unwrap(), before);
    assert!(!f.page_raw(8, 34, 1, raw).unwrap().caught_up);
    let staged = super::scalar(&db, c"SELECT id FROM imap_messages WHERE epoch=8 AND uid=1 AND has_attachments=1").unwrap();
    assert_ne!(staged, old);
    assert_eq!(flags(), [(old,false)]);
    // Header-only probe, even when the literal prefix looks like an attachment.
    let header = "Subject: Partial\r\nContent-Type: application/pdf\r\n\r\n";
    let partial = format!("{header}{}", "a".repeat((1 << 20) + 1 - header.len()));
    db.exec(c"CREATE TRIGGER reject_switch BEFORE UPDATE OF active ON remote
        WHEN NEW.active=8 BEGIN SELECT RAISE(ABORT,'synthetic rollback'); END").unwrap();
    assert!(f.page_raw(8, 34, 33, &partial).is_err());
    assert_eq!(flags(), [(old,false)]);
    assert_eq!(super::scalar(&db, c"SELECT count(*) FROM imap_messages WHERE uid=33").unwrap(), 0);
    db.exec(c"DROP TRIGGER reject_switch").unwrap();
    assert!(f.page_raw(8, 34, 33, &partial).unwrap().caught_up);
    let incomplete = super::scalar(&db, c"SELECT id FROM imap_messages WHERE uid=33 AND complete=0 AND has_attachments IS NULL").unwrap();
    assert_eq!(flags(), [(incomplete,false),(staged,true)]);
    assert_eq!(super::scalar(&db, c"SELECT count(*) FROM imap_messages WHERE epoch=7").unwrap(), 0);
    db.exec(c"UPDATE imap_messages SET has_attachments=CASE uid WHEN 33 THEN 1 ELSE x'31' END").unwrap();
    assert_eq!(flags(), [(incomplete,false),(staged,false)]);
}

#[test]
fn v4_with_noncanonical_physical_payload_is_not_adopted_for_attachment_ingest() {
    let f = Profile::new();
    let db = Db::open(&f.file).unwrap();
    db.exec(c"BEGIN IMMEDIATE; ALTER TABLE imap_messages DROP COLUMN has_attachments;
        ALTER TABLE imap_messages ADD COLUMN foreign_metadata INTEGER; PRAGMA user_version=4; COMMIT").unwrap();
    let before = fs::read(&f.file).unwrap();
    assert!(f.page(1, 2, 1, "Someone <sender@example.invalid>").is_err());
    assert_eq!(fs::read(&f.file).unwrap(), before);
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
fn multiple_list_post_destinations_follow_the_selected_complete_message_only() {
    let f = Profile::new();
    let raw = "From: Writer <writer@example.invalid>\r\nSubject: Discussion\r\nList-Post: <mailto:a@example.invalid>\r\nList-Post: <mailto:b%2Bgroup%40example.invalid?subject=Not%20this&bcc=blind%40example.invalid>\r\nMessage-ID: <list@original>\r\n\r\nList-Post: <mailto:body@example.invalid>";
    f.page_raw(7, 2, 1, raw).unwrap();
    let mut app = crate::App::open(&f.file);
    app.select_message(app.messages[0].0);
    let drawn = app.drawn_reply().unwrap();
    let edit = app.reply_draft(drawn).unwrap();
    assert_eq!(edit.fields().to, "a@example.invalid, b+group@example.invalid");
    assert!(edit.fields().cc.is_empty() && edit.fields().bcc.is_empty());
    assert_eq!(edit.fields().subject, "Re: Discussion");
    assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().message_id(), "<list@original>");
    assert!(edit.key().is_none());
    // The next mailbox epoch can reuse the UID but must not inherit this list.
    f.page_raw(8, 2, 1, &raw.replace("b%2Bgroup", "other")).unwrap();
    assert!(app.reply_draft(drawn).is_none());
    app.reload();
    app.select_message(app.messages[0].0);
    assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().to,
        "a@example.invalid, other@example.invalid");
}

#[test]
fn only_complete_active_inbox_source_can_seed_a_direct_reply() {
    let f = Profile::new();
    f.page(7, 2, 1, "From <author@example.invalid>\r\nReply-To: West Desk <west@example.invalid>,\r\n Reply <reply@example.invalid>\r\nBcc: private@example.invalid\r\nReferences: <root@epoch7>\r\nMessage-ID: <epoch7@source>").unwrap();
    let mut app = crate::App::open(&f.file);
    let id = app.messages[0].0;
    app.select_message(id);
    let drawn = app.drawn_reply().unwrap();
    let edit = app.reply_draft(drawn).unwrap();
    assert_eq!(edit.fields().to, "west@example.invalid, reply@example.invalid");
    assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().message_id(), "<epoch7@source>");
    assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().references().as_deref(), Some("<root@epoch7> <epoch7@source>"));
    assert!(edit.fields().bcc.is_empty() && edit.fields().cc.is_empty());
    assert_eq!(edit.fields().body, "\n\n>Body.");
    assert!(f.page(8, 2, 1, "Next <next@example.invalid>").unwrap().caught_up);
    assert!(app.reply_draft(drawn).is_none());
    app.reload();
    app.select_message(app.messages[0].0);
    let next = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(next.fields().to, "next@example.invalid");
    assert!(next.fields().in_reply_to.is_none());
}

#[test]
fn active_complete_imap_quotes_all_original_authors_and_only_unambiguous_wire_date() {
    let f = Profile::new();
    let source = "From: =?utf-8?Q?=C3=89lodie?= <a@example.invalid>, Field Desk <b@example.invalid>\r\nReply-To: alternate@example.invalid\r\nBcc: private@example.invalid\r\nDate: Thu, 1 Jan 1970 01:00:00 +0100\r\nSubject: Report\r\n\r\nLine";
    f.page_raw(7,2,1,source).unwrap();
    let mut app = crate::App::open(&f.file);
    let id = app.messages[0].0;
    app.select_message(id);
    let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |names, ms| {
        assert_eq!(ms, Some(0)); // Not a row timestamp, filesystem mtime or inferred time zone.
        assert_eq!(names, "\"Élodie\" <a@example.invalid>, Field Desk <b@example.invalid>");
        Some(format!("{names} wrote:"))
    }).unwrap();
    assert_eq!(edit.fields().to, "alternate@example.invalid");
    assert_eq!(edit.fields().body, "\n\n\"Élodie\" <a@example.invalid>, Field Desk <b@example.invalid> wrote:\n>Line");

    let ambiguous = source.replace("Subject:", "Date: Fri, 2 Jan 1970 00:00:00 +0000\r\nSubject:");
    f.page_raw(8,2,1,&ambiguous).unwrap();
    app.reload();
    app.select_message(app.messages[0].0);
    let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |names, ms| {
        assert_eq!(ms, None);
        Some(format!("{names}:"))
    }).unwrap();
    assert!(edit.fields().body.ends_with("Field Desk <b@example.invalid>:\n>Line"));
}
