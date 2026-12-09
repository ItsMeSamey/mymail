//! Read a normal Maildir import offline. Seed individual published rows for
//! focused scope, revision and cancellation behavior.
use crate::{store::Store, sync, tests::Fixture};
use std::fs;

fn registered() -> Fixture {
    let f = Fixture::new();
    let source = f.path().with_file_name("synthetic-maildir");
    for sub in ["new", "cur", "tmp"] {
        fs::create_dir_all(source.join(sub)).unwrap();
    }
    sync::configure_maildir(&f.path(), &source).unwrap();
    f.exec(c"INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject)
        VALUES(101,x'61',0,1,0,400,'First letter'),(202,x'62',0,2,0,400,'Second letter');
        INSERT INTO maildir_bodies(id,html,body) VALUES
        (101,1,CAST('<p>First letter</p><img src=\"cid:badge@local\" alt=\"Mark A\">' AS BLOB)),
        (202,1,CAST('<p>Second letter</p><img src=\"cid:badge@local\" alt=\"Mark B\">' AS BLOB));");
    seed_media(&f);
    f
}

fn read(s: &Store, id: i64) -> Vec<(String,Vec<u8>)> {
    let (doc, plan) = s.read_scene_with_cids(1,id).unwrap();
    assert_eq!(doc.inline_cids.len(),1);
    assert_eq!(doc.inline_cids[0].cid,"badge@local");
    let mut out=Vec::new();
    if let Some(plan) = plan {
        s.read_cids(plan, || true, |cid,_encoding,data| {
            out.push((cid.to_owned(),data.to_vec()));
        }).unwrap();
    }
    out
}

#[test]
fn both_messages_can_use_the_same_cid_without_sharing_a_resource() {
    let f=registered();
    let s=Store::open(&f.path()).unwrap();
    assert!(s.read_scene_with_cids(2,101).is_err());
    assert_eq!(read(&s,101),[("badge@local".to_owned(),FIRST.to_vec())]);
    assert_eq!(read(&s,202),[("badge@local".to_owned(),SECOND.to_vec())]);
}

#[test]
fn update_between_selection_and_deferred_image_never_paints_old_plan() {
    let f=registered();
    let s=Store::open(&f.path()).unwrap();
    let (_,plan)=s.read_scene_with_cids(1,101).unwrap();
    // Preserve the primary key but select a different message body.
    f.exec(c"UPDATE maildir_bodies SET body=CAST('<p>Replacement</p>' AS BLOB) WHERE id=101");
    assert!(s.read_cids(plan.expect("published optional graphic"),|| true,
        |_,_,_| panic!("message publication changed")).is_err());
    let (next, no_media) = s.read_scene_with_cids(1,101).unwrap();
    assert_eq!(next.text,"Replacement");
    assert!(no_media.is_none());
}

#[test]
fn removing_registration_keeps_the_text_and_discards_image_authority() {
    let f=registered();
    f.exec(c"DELETE FROM mirror");
    assert!(read(&Store::open(&f.path()).unwrap(),101).is_empty());
}

const FIRST: &[u8] = b"encoded first";
const SECOND: &[u8] = b"encoded second";

fn seed_media(f: &Fixture) {
    f.exec(c"INSERT INTO maildir_cids(message_id,cid,encoding,wire) VALUES
        (101,'badge@local','binary',CAST('encoded first' AS BLOB)),
        (202,'badge@local','binary',CAST('encoded second' AS BLOB)),
        (101,'BADGE@local','binary',CAST('different id' AS BLOB));
        UPDATE maildir_cid_usage SET records=3,wire_bytes=(SELECT sum(length(wire)) FROM maildir_cids) WHERE slot=1;");
}

#[test]
fn canceled_or_plain_selection_does_not_deliver_even_a_present_resource() {
    let f=registered();
    let s=Store::open(&f.path()).unwrap();
    let (_,plan)=s.read_scene_with_cids(1,101).unwrap();
    assert!(s.read_cids(plan.unwrap(),|| false,|_,_,_| panic!("canceled")).is_err());
    f.exec(c"UPDATE maildir_bodies SET html=0 WHERE id=101");
    let (plain, plan)=s.read_scene_with_cids(1,101).unwrap();
    assert!(plain.text.contains("<img"));
    assert!(plan.is_none());
}

#[test]
fn imap_html_with_a_cid_label_without_a_related_image_is_still_readable() {
    let f=Fixture::new();
    // Registration creates a local synthetic mirror only.
    sync::configure_imap(&f.path(),"mail.example.invalid",993,"reader","INBOX").unwrap();
    f.exec(c"UPDATE remote SET epoch=1,active=1,through_uid=1 WHERE id=1;
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded)
        VALUES(101,1,1,0,'IMAP letter',CAST('Subject: IMAP letter
Content-Type: text/html

<p>IMAP letter</p><img src=\"cid:badge@local\" alt=\"Mark\">' AS BLOB),1,1,
            CAST('<p>IMAP letter</p><img src=\"cid:badge@local\" alt=\"Mark\">' AS BLOB));
        INSERT INTO imap_dates(id,date_ms) VALUES(101,NULL);");
    let s=Store::open(&f.path()).unwrap();
    assert!(read(&s,101).is_empty());
}

#[test]
fn reopened_registered_reader_uses_image_from_the_imported_related_message() {
    const PNG: &str = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMDgAAAFUAQGOs9cCAAAAAElFTkSuQmCC";
    let f=Fixture::new();
    let path=f.path();
    let source=path.with_file_name("one-letter");
    for sub in ["cur","new","tmp"] {
        fs::create_dir_all(source.join(sub)).unwrap();
    }
    let mail=source.join("new/fixture");
    let raw=format!(concat!(
        "Subject: Receipt\r\nMIME-Version: 1.0\r\n",
        "Content-Type: multipart/related; boundary=letter\r\n\r\n",
        "--letter\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
        "<p>Receipt body</p><img src=\"cid:badge@local\" alt=\"Badge\">\r\n",
        "--letter\r\nContent-Type: image/png\r\nContent-ID: <badge@local>\r\n",
        "Content-Transfer-Encoding: base64\r\nContent-Disposition: inline\r\n\r\n",
        "{}\r\n--letter--\r\n"),PNG);
    fs::write(&mail,&raw).unwrap();
    sync::configure_maildir(&path,&source).unwrap();
    assert_eq!(sync::run_pending(&path).unwrap(),
               sync::Outcome::Synced { added:1,updated:0,removed:0 });
    assert_eq!(fs::read(&mail).unwrap(),raw.as_bytes());
    // The local projection must remain usable when the selected Maildir is offline.
    fs::remove_dir_all(&source).unwrap();
    let reader=Store::open(&path).unwrap();
    let page=reader.message_page(1,crate::store::PageRequest::Newest).unwrap();
    assert_eq!(page.rows.len(),1);
    let id=page.rows[0].0;
    assert_eq!(page.rows[0].1,"Receipt");
    let (doc,plan)=reader.read_scene_with_cids(1,id).unwrap();
    assert!(doc.text.contains("Receipt body"));
    assert_eq!(doc.inline_cids.len(),1);
    let mut received=false;
    reader.read_cids(plan.expect("imported image"),|| true,|cid,encoding,data| {
        assert!(!received);
        received=true;
        assert_eq!(cid,"badge@local");
        assert_eq!(encoding,"base64");
        // MIME framing can retain a final transport CRLF; the encoded bytes
        // themselves must match the part that was in the imported message.
        assert_eq!(data.strip_suffix(b"\r\n").unwrap_or(data),PNG.as_bytes());
    }).unwrap();
    assert!(received);
}

#[test]
fn noncanonical_resource_table_cannot_supply_images_for_otherwise_registered_mail() {
    let f=registered();
    f.exec(c"ALTER TABLE maildir_cids ADD COLUMN unrelated TEXT");
    assert!(read(&Store::open(&f.path()).unwrap(),101).is_empty());
}

#[test]
fn reused_message_and_cid_do_not_resurrect_an_older_publication() {
    let f = registered();
    let store = Store::open(&f.path()).unwrap();
    let (_, old) = store.read_scene_with_cids(1,101).unwrap();
    // Same message, CID, CTE, HTML and encoded length; only artwork changed.
    f.exec(c"UPDATE maildir_cids SET wire=CAST('encoded other' AS BLOB)
             WHERE message_id=101 AND cid='badge@local'");
    assert!(store.read_cids(old.unwrap(), || true, |_,_,_| panic!("stale artwork")).is_err());
    assert_eq!(read(&store,101), [("badge@local".to_owned(),b"encoded other".to_vec())]);
}

#[test]
fn accepted_maildir_body_and_disclosure_share_only_this_offline_recipient_publication() {
    use crate::{App, reader_load::ReaderLoader};
    use std::{sync::mpsc, time::Duration};

    let fixture = Fixture::new();
    let profile = fixture.path();
    let source = profile.with_file_name("maildir");
    let parked = profile.with_file_name("disconnected-maildir");
    for dir in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(dir)).unwrap(); }
    let mail = source.join("new/fixed-key");
    let raw = |recipients: &str, body: &str| format!(
        "From: Dispatch <dispatch@example.invalid>\r\nSubject: Transit\r\nMessage-ID: <transit@fixture.invalid>\r\n\
         Date: Tue, 8 Dec 2026 07:00:00 +0000\r\n{recipients}Content-Type: text/plain; charset=utf-8\r\n\r\n{body}");
    fs::write(&mail, raw(concat!(
        "To: Pier <pier@example.invalid>, Dock <dock@example.invalid>\r\n",
        "Cc: Pier <pier@example.invalid>, City <city@example.invalid>\r\n",
        "Bcc: Bell <bell@example.invalid>, Tail <tail@example.invalid>\r\n"
    ), "Offline original.")).unwrap();
    sync::configure_maildir(&profile, &source).unwrap();
    assert_eq!(sync::run_pending(&profile).unwrap(), sync::Outcome::Synced { added: 1, updated: 0, removed: 0 });
    fs::rename(&source, &parked).unwrap();

    let mut app = App::open(&profile);
    assert_eq!(app.folder_id, Some(1));
    assert_eq!(app.messages.len(), 1);
    let id = app.messages[0].0;
    let (signal, wake) = mpsc::channel();
    let mut loader = ReaderLoader::new(profile.clone(), move || { let _ = signal.send(()); });
    let mut open = |app: &mut App| {
        let key = app.begin_reader(id).unwrap();
        assert!(app.compact_reader_recipients().is_none());
        loader.request(key).unwrap();
        wake.recv_timeout(Duration::from_secs(8)).unwrap();
        let read = loader.take().unwrap();
        assert_eq!(read.request, key);
        assert!(app.finish_reader(read));
        assert_eq!((app.reader_header_key(), app.message_id), (Some(key), Some(id)));
        key
    };
    let original = open(&mut app);
    assert_eq!(app.body_text(), "Offline original.");
    let compact = app.compact_reader_recipients().unwrap();
    assert_eq!(compact.total(), 6);
    assert_eq!(compact.names(true, "me").collect::<Vec<_>>(), ["Pier", "Dock", "Pier", "City", "Bell"]);
    let details = app.reader_details(original).unwrap();
    let addresses = |role: usize| details.groups[role].iter().map(|p| p.address.as_str()).collect::<Vec<_>>();
    assert_eq!(addresses(0), ["dispatch@example.invalid"]);
    assert!(details.date_header.is_none(), "recipient-only projection does not own the Date field");
    assert_eq!(addresses(3), ["pier@example.invalid", "dock@example.invalid"]);
    assert_eq!(addresses(4), ["pier@example.invalid", "city@example.invalid"]);
    assert_eq!(addresses(5), ["bell@example.invalid", "tail@example.invalid"]);

    // Same Maildir key, sender, subject and thread ID. A real explicit scan
    // publishes a different body and replaces all three previous roles.
    fs::rename(&parked, &source).unwrap();
    fs::write(&mail, raw("To: New <new@example.invalid>\r\n", "Offline replacement.")).unwrap();
    assert_eq!(sync::run_pending(&profile).unwrap(), sync::Outcome::Synced { added: 0, updated: 1, removed: 0 });
    fs::rename(&source, &parked).unwrap();
    app.reload();
    assert!(app.compact_reader_recipients().is_none() && app.reader_details(original).is_err());
    let replacement = open(&mut app);
    assert_ne!(replacement, original);
    assert_eq!(app.body_text(), "Offline replacement.");
    let current = app.compact_reader_recipients().unwrap();
    assert_eq!(current.total(), 1);
    assert_eq!(current.names(false, "me").collect::<Vec<_>>(), ["new@example.invalid"]);
    let details = app.reader_details(replacement).unwrap();
    assert_eq!(details.groups[3].len(), 1);
    assert_eq!(details.groups[3][0].address, "new@example.invalid");
    assert!(details.groups[4].is_empty() && details.groups[5].is_empty());
}

#[test]
fn historical_maildir_body_remains_readable_without_inventing_recipients_after_upgrade() {
    let f = Fixture::new();
    let profile = f.path();
    let source = profile.with_file_name("history");
    let parked = profile.with_file_name("offline");
    for dir in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(dir)).unwrap(); }
    fs::write(source.join("new/letter"), b"From: author@example.invalid\r\nTo: actual@example.invalid\r\n\
        Message-ID: <old@fixture.invalid>\r\nSubject: History\r\n\r\nHistoric body.").unwrap();
    sync::configure_maildir(&profile, &source).unwrap();
    sync::run_pending(&profile).unwrap();
    let fresh_version = {
        let db = sync::sqlite::Db::open_readonly(&profile).unwrap();
        let row = db.prepare(c"PRAGMA user_version").unwrap();
        assert!(row.row().unwrap());
        row.integer(0)
    };
    // Reconstruct the actual v11 body-table shape. That writer kept the
    // author and the body, not the original recipient fields.
    f.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; PRAGMA user_version=11; COMMIT;"));
    fs::rename(&source, &parked).unwrap();
    let read_offline = || {
        let mut app = crate::App::open(&profile);
        assert_eq!(app.messages.len(), 1);
        let id = app.messages[0].0;
        app.select_message(id);
        assert_eq!(app.body_text(), "Historic body.");
        assert!(app.compact_reader_recipients().is_none());
        let original = app.reader_details(app.reader_header_key().unwrap()).unwrap();
        assert!(original.groups[3..].iter().all(Vec::is_empty));
        id
    };
    let id = read_offline();
    fs::rename(&parked, &source).unwrap();
    sync::run_pending(&profile).unwrap(); // explicit migration; no changed source message
    fs::rename(&source, &parked).unwrap();
    let db = sync::sqlite::Db::open_readonly(&profile).unwrap();
    let row = db.prepare(c"SELECT (SELECT user_version FROM pragma_user_version), recipient_headers IS NULL
        FROM maildir_bodies WHERE id=?1").unwrap();
    row.bind_int(1, id).unwrap();
    assert!(row.row().unwrap());
    assert_eq!((row.integer(0), row.integer(1)), (fresh_version, 1));
    assert_eq!(read_offline(), id);
}
