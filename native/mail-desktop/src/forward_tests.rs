//! Forward from the same published reader as the native action, using complete local messages.
use crate::{
    App, catalog::StockLabel, reader_load::{ReadRequest, ReadResult, ReaderLoader},
    reader_navigation::ReaderVisit, store::PageRequest, tests::Fixture,
};
use std::{fs, sync::mpsc, time::Duration};

const MESSAGE: i64 = 10;
const BODY: &str = "Keep this line.\n-- \nSignature.";

fn complete_message() -> Fixture {
    populate_complete(Fixture::new())
}

fn populate_complete(fixture: Fixture) -> Fixture {
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN flags TEXT;
        ALTER TABLE messages ADD COLUMN attachment_count INTEGER;
        ALTER TABLE messages ADD COLUMN mime_type TEXT;
        ALTER TABLE messages ADD COLUMN message_id TEXT;
        ALTER TABLE message_parts ADD COLUMN decoded_body_size INTEGER;
        UPDATE messages SET flags='X_DOWNLOADED_FULL', attachment_count=0, mime_type='text/plain', date=0,
            message_id='<original@example.invalid>' WHERE id=10;
        UPDATE message_parts SET data=CAST('Keep this line.'||char(10)||'-- '||char(10)||'Signature.' AS BLOB),
            header=CAST('From: Writer <writer@example.invalid>'||char(13,10)||
                'Reply-To: first@example.invalid'||char(13,10)||
                'Reply-To: second@example.invalid'||char(13,10)||
                'Date: Thu, 1 Jan 1970 00:00:00 +0000'||char(13,10)||
                'To: Old recipient <old@example.invalid>'||char(13,10)||
                'Cc: copied@example.invalid'||char(13,10)||
                'Bcc: private@example.invalid'||char(13,10)||
                'Subject: Fixture subject'||char(13,10)||
                'Message-ID: <original@example.invalid>'||char(13,10)||
                'In-Reply-To: <parent@example.invalid>'||char(13,10)||
                'References: <ancestor@example.invalid> <parent@example.invalid>'||char(13,10)||
                'Content-Type: text/plain; charset=UTF-8'||char(13,10) AS BLOB) WHERE id=20;
        UPDATE message_parts SET decoded_body_size=length(data) WHERE id=20");
    fixture
}

fn read(app: &App, request: ReadRequest) -> ReadResult {
    let (notify, ready) = mpsc::channel();
    let mut loader = ReaderLoader::new(app.profile.clone(), move || { let _ = notify.send(()); });
    loader.request(request).unwrap();
    ready.recv_timeout(Duration::from_secs(8)).expect("reader delivery");
    let result = loader.take().expect("published reader result");
    assert_eq!(result.request, request);
    result
}

fn publish_selected(app: &mut App) -> ReaderVisit {
    let request = app.begin_reader(MESSAGE).unwrap();
    assert!(app.drawn_forward_visit().is_none());
    let result = read(app, request);
    assert!(app.finish_reader(result));
    app.drawn_forward_visit().expect("eligible selected message")
}

fn format_date(millis: i64) -> Option<String> {
    assert_eq!(millis, 0);
    Some("fixture date".into())
}

#[test]
fn forward_opens_an_unsaved_editor_with_only_the_original_message_id() {
    let fixture = complete_message();
    let profile = fixture.path();
    let before = fs::read(&profile).unwrap();
    let mut app = App::open(&profile);
    let visit = publish_selected(&mut app);
    // Two Reply-To fields cannot authorize Reply. Forward needs no reply route.
    assert!(app.drawn_reply().is_none());
    assert_eq!(app.body_text(), BODY);
    let draft = app.forward_draft(&visit, &[], format_date).unwrap();
    assert!(matches!(draft.title(), StockLabel::ForwardTitle));
    assert!(draft.key().is_none() && !draft.is_dirty() && !draft.was_autosaved());
    let fields = draft.fields();
    assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty());
    assert_eq!(fields.subject, "Fwd: Fixture subject");
    assert_eq!(fields.body, concat!(
        "\n-------- Original Message --------\n",
        "From: Writer <writer@example.invalid>\n",
        "Sent: fixture date\n",
        "To: Old recipient <old@example.invalid>\n",
        "Cc: copied@example.invalid\n",
        "Subject: Fixture subject\n\n",
        "Keep this line.\n-- \nSignature.",
    ));
    let thread = fields.in_reply_to.as_ref().unwrap();
    assert_eq!(thread.message_id(), "<original@example.invalid>");
    assert_eq!(thread.references().as_deref(), Some("<original@example.invalid>"));
    drop(draft);
    assert_eq!(fs::read(profile).unwrap(), before);
}

#[test]
fn stored_plain_format_reaches_the_unsent_forward_without_changing_the_original() {
    for (parameters, expected) in [
        (r#"format="fl\owed"; DelSp="y\es""#, "twowords"),
        (r#"format="fl\owed"; DelSp="n\o""#, "two words"),
        (r#"format="fi\xed""#, " two \nwords"),
    ] {
        let f = complete_message();
        let path = f.path();
        {
            let db = crate::sync::sqlite::Db::open(&path).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),
                'text/plain; charset=UTF-8',?1) AS BLOB), data=?2, decoded_body_size=length(?2) WHERE id=20").unwrap();
            q.bind_text(1, &format!("text/plain; charset=UTF-8; {parameters}")).unwrap();
            q.bind_blob(2, b" two \r\nwords").unwrap();
            assert!(!q.row().unwrap());
        }
        let before = fs::read(&path).unwrap();
        let mut app = App::open(&path);
        let visit = publish_selected(&mut app);
        let draft = app.forward_draft(&visit, &[], format_date).unwrap();
        assert_eq!(app.body_text(), expected, "{parameters}");
        assert!(draft.fields().body.ends_with(&format!("\n\n{expected}")));
        assert!(draft.key().is_none() && draft.fields().to.is_empty());
        assert_eq!(fs::read(&path).unwrap(), before);
    }
}

#[test]
fn legacy_forward_keeps_the_exact_selected_text_and_requires_matching_metadata() {
    for (declared, stored, wire, expected, eligible) in [
        ("ISO-2022-JP", "iso-2022-jp", b"\x1b$BF|K\\\x1b(B".as_slice(), "日本", true),
        ("", "iso-2022-jp", b"\x1b$BF|K\\\x1b(B", "日本", false),
        ("us-ascii", "iso-2022-jp", b"\x1b$BF|K\\\x1b(B", "日本", false),
        ("windows-1256", "WINDOWS-1256", b"\xd1\xd3\xc7\xe1\xc9 \x81\xd3\xca".as_slice(), "رسالة پست", true),
        ("macintosh", "macintosh", b"R\x8esum\x8e", "Résumé", true),
        ("windows-1254", "WINDOWS-1254", b"\xddleti \x80", "İleti €", true),
        ("ISO-8859-9", "windows-1254", b"same", "same", false),
        ("windows-1254", "ISO-8859-9", b"same", "same", false),
        ("windows-1255", "windows-1255", b"A\xcaB", "A�B", false),
        ("windows-1250", "windows-1250", b"A\x81B", "A�B", false),
        ("greek8", "ISO-8859-7", b"\xc3\xf1\xdc\xec\xec\xe1", "Γράμμα", true),
        ("l9", "LATIN9", b"Prix \xa4", "Prix €", true),
        ("hebrew", "hebrew", b"A\xffB", "A�B", false),
        ("arabic", "windows-1256", b"same", "same", false),
        ("CsIbM866", "cp866", b"\x8f\xe0\xa8\xa2\xa5\xe2", "Привет", true),
        ("866", "IBM866", b"\xdb", "█", true),
        ("CP1254", "windows-1254", b"\xddleti", "İleti", true),
        ("CP1254", "ISO-8859-9", b"same", "same", false),
        ("Cp1255", "windows-1255", b"A\xcaB", "A�B", false),
        ("KOI8-U", "koi8-u", b"\xae\xbe", "╝╬", true),
        // Even if this byte displays identically in both tables, the source
        // and the selected reader must agree about the declared encoding.
        ("ISO-8859-15", "ISO-8859-2", b"A", "A", false),
    ] {
        let f = complete_message();
        let path = f.path();
        {
            let db = crate::sync::sqlite::Db::open(&path).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),
                'text/plain; charset=UTF-8',?1||char(13,10)||'Content-Transfer-Encoding: 8bit') AS BLOB),
                charset=?2,data=?3,decoded_body_size=length(?3) WHERE id=20").unwrap();
            let media = if declared.is_empty() { "text/plain".to_owned() } else { format!("text/plain; charset={declared}") };
            q.bind_text(1, &media).unwrap();
            q.bind_text(2, stored).unwrap();
            q.bind_blob(3, wire).unwrap();
            assert!(!q.row().unwrap());
        }
        let before = fs::read(&path).unwrap();
        let mut app = App::open(&path);
        let request = app.begin_reader(MESSAGE).unwrap();
        let result = read(&app, request);
        assert!(app.finish_reader(result));
        assert_eq!(app.body_text(), expected, "{declared}");
        let draft = app.drawn_forward_visit().and_then(|v| app.forward_draft(&v, &[], format_date));
        assert_eq!(draft.is_some(), eligible);
        if let Some(draft) = draft {
            let fields = draft.fields();
            assert!(fields.body.ends_with(&format!("\n\n{expected}")));
            assert!(draft.key().is_none() && fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty());
        }
        assert_eq!(fs::read(&path).unwrap(), before);
    }
}

#[test]
fn physical_forward_quotes_sender_only_when_from_is_absent_and_sender_is_unambiguous() {
    for (authorship, expected) in [
        ("Sender: Dispatch Desk <dispatch@example.invalid>", Some("Dispatch Desk <dispatch@example.invalid>")),
        ("Sender: Dispatch Desk <dispatch@example.invalid>\r\nFrom: Writer <writer@example.invalid>",
            Some("Writer <writer@example.invalid>")),
        (r#"From: "Desk; West" <desk@example.invalid>"#, Some(r#""Desk; West" <desk@example.invalid>"#)),
        (r#"Sender: "Desk; West" <desk@example.invalid>"#, Some(r#""Desk; West" <desk@example.invalid>"#)),
        (r#"From: "A; B" <a@example.invalid>, b@example.invalid"#, Some(r#""A; B" <a@example.invalid>, b@example.invalid"#)),
        (r#"From: "one;two"@example.invalid"#, None),
        ("From: Team: a@example.invalid;", None),
        ("Sender: undisclosed:;", None),
        ("Sender: dispatch@example.invalid\r\nSender: other@example.invalid", None),
    ] {
        let fixture = complete_message();
        let profile = fixture.path();
        {
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),
                'From: Writer <writer@example.invalid>',?1) AS BLOB) WHERE id=20").unwrap();
            q.bind_text(1, authorship).unwrap();
            assert!(!q.row().unwrap());
        }
        let mut app = App::open(&profile);
        let key = app.begin_reader(MESSAGE).unwrap();
        let result = read(&app, key);
        assert!(app.finish_reader(result));
        assert_eq!(app.body_text(), BODY); // Refused attribution must not break the ordinary reader.
        let visit = app.drawn_forward_visit();
        let Some(author) = expected else { assert!(visit.is_none(), "{authorship}"); continue };
        let draft = app.forward_draft(&visit.expect(authorship), &[], format_date).unwrap();
        assert!(matches!(draft.title(), StockLabel::ForwardTitle));
        assert!(draft.key().is_none() && !draft.is_dirty());
        let fields = draft.fields();
        assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
        assert_eq!(fields.subject, "Fwd: Fixture subject");
        assert_eq!(fields.body, format!("\n-------- Original Message --------\nFrom: {author}\nSent: fixture date\n\
            To: Old recipient <old@example.invalid>\nCc: copied@example.invalid\nSubject: Fixture subject\n\n{BODY}"));
        assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<original@example.invalid>");
    }
}

#[test]
fn forward_preserves_the_verified_parent_when_it_cannot_fit_in_references() {
    for (length, mismatch, admitted) in [(985, false, true), (986, false, true),
        (4096, false, true), (986, true, false), (4097, false, false)] {
        let fixture = complete_message();
        let profile = fixture.path();
        let parent = format!("<{}@x>", "a".repeat(length - 4));
        {
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE messages SET message_id=?1 WHERE id=10").unwrap();
            q.bind_text(1, &parent).unwrap();
            assert!(!q.row().unwrap());
            let q = db.prepare(c"UPDATE message_parts SET header=CAST(replace(CAST(header AS TEXT),
                '<original@example.invalid>',?1) AS BLOB) WHERE id=20").unwrap();
            q.bind_text(1, if mismatch { "<different@x>" } else { &parent }).unwrap();
            assert!(!q.row().unwrap());
        }
        let mut app = App::open(&profile);
        let key = app.begin_reader(MESSAGE).unwrap();
        let result = read(&app, key);
        assert!(app.finish_reader(result));
        assert_eq!(app.body_text(), BODY);
        let visit = app.drawn_forward_visit();
        assert_eq!(visit.is_some(), admitted);
        if let Some(visit) = visit {
            let draft = app.forward_draft(&visit, &[], format_date).unwrap();
            let fields = draft.fields();
            assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty());
            let target = fields.in_reply_to.as_ref().unwrap();
            assert_eq!(target.message_id(), parent);
            assert_eq!(target.references().as_deref(), (length <= 985).then_some(parent.as_str()));
        }
    }
}

#[test]
fn forwarded_header_quotes_group_members_but_never_the_group_or_blind_recipient() {
    for (to, cc, quoted) in [
        ("Empty:;", "Undisclosed:;", Some("")),
        ("Desk: a@example.invalid, b@example.invalid;, a@example.invalid", "Empty:;",
            Some("To: a@example.invalid, b@example.invalid, a@example.invalid\n")),
        ("Undisclosed:;", "Desk: b@example.invalid;", Some("Cc: b@example.invalid\n")),
        ("Desk: a@example.invalid;", "Broken: valid@example.invalid, unfinished <;", None),
        ("a@example.invalid; b@example.invalid", "Empty:;", None),
    ] {
        let fixture = complete_message();
        let profile = fixture.path();
        {
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET header=CAST(replace(replace(CAST(header AS TEXT),
                'To: Old recipient <old@example.invalid>',?1),'Cc: copied@example.invalid',?2) AS BLOB) WHERE id=20").unwrap();
            q.bind_text(1, &format!("To: {to}")).unwrap();
            q.bind_text(2, &format!("Cc: {cc}")).unwrap();
            assert!(!q.row().unwrap());
        }
        let mut app = App::open(&profile);
        let request = app.begin_reader(MESSAGE).unwrap();
        let result = read(&app, request);
        assert!(app.finish_reader(result));
        assert_eq!(app.body_text(), BODY);
        let offer = app.drawn_forward_visit();
        let Some(lines) = quoted else { assert!(offer.is_none(), "{to} / {cc}"); continue };
        let draft = app.forward_draft(&offer.unwrap(), &[], format_date).unwrap();
        let fields = draft.fields();
        assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty());
        assert_eq!(fields.body, format!("\n-------- Original Message --------\nFrom: Writer <writer@example.invalid>\n\
            Sent: fixture date\n{lines}Subject: Fixture subject\n\n{BODY}"));
    }
}

#[test]
fn identical_keys_in_different_physical_files_cannot_share_forward_authority() {
    let first = complete_message();
    let second = complete_message();
    let mut a = App::open(&first.path());
    let mut b = App::open(&second.path());
    let a_visit = publish_selected(&mut a);
    let b_visit = publish_selected(&mut b);
    assert_eq!(a_visit.key, b_visit.key);
    assert_ne!(a_visit, b_visit);
    assert!(a.forward_draft(&b_visit, &[], format_date).is_none());
    assert!(b.forward_draft(&a_visit, &[], format_date).is_none());
    assert!(a.forward_draft(&a_visit, &[], format_date).is_some());
    assert!(b.forward_draft(&b_visit, &[], format_date).is_some());

    let a_req = a.begin_reader(MESSAGE).unwrap();
    let b_req = b.begin_reader(MESSAGE).unwrap();
    assert_eq!(a_req, b_req);
    let foreign = read(&b, b_req);
    assert_eq!(foreign.scene.as_ref().unwrap().text, BODY);
    assert!(foreign.forward.is_some());
    a.finish_reader(foreign);
    assert!(a.drawn_forward_visit().is_none());
}

#[test]
fn reload_and_source_edits_retire_forward_for_the_same_selected_row() {
    let fixture = complete_message();
    let mut app = App::open(&fixture.path());
    let original = publish_selected(&mut app);
    let delayed = read(&app, original.key);
    assert!(delayed.forward.is_some());

    app.reload();
    assert_eq!(app.message_id, Some(MESSAGE));
    assert!(app.drawn_forward_visit().is_none());
    assert!(app.forward_draft(&original, &[], format_date).is_none());
    assert!(!app.finish_reader(delayed));
    let reloaded = publish_selected(&mut app);
    assert_ne!(original, reloaded);
    assert!(app.forward_draft(&reloaded, &[], format_date).is_some());

    fixture.exec(c"UPDATE messages SET message_id=NULL WHERE id=10;
        UPDATE message_parts SET data=CAST('Updated source.' AS BLOB),
            decoded_body_size=length('Updated source.'),
            header=CAST(replace(CAST(header AS TEXT),
                'Message-ID: <original@example.invalid>'||char(13,10), '') AS BLOB) WHERE id=20");
    assert!(app.forward_draft(&reloaded, &[], format_date).is_none());
    app.reload();
    assert_eq!(app.message_id, Some(MESSAGE));
    let updated = publish_selected(&mut app);
    let draft = app.forward_draft(&updated, &[], format_date).unwrap();
    assert!(draft.fields().body.ends_with("\n\nUpdated source."));
    assert!(draft.fields().in_reply_to.is_none()); // Ancestors are still present in the source.
}

#[test]
fn same_key_and_current_feed_revision_cannot_authorize_an_older_forward() {
    let fixture = complete_message();
    let mut app = App::open(&fixture.path());
    let visit = publish_selected(&mut app);
    assert!(app.forward_draft(&visit, &[], format_date).is_some());

    fixture.exec(c"UPDATE message_parts SET data=CAST('New snapshot.' AS BLOB),
        decoded_body_size=length('New snapshot.') WHERE id=20");
    let store = app.store.as_ref().unwrap();
    assert!(store.check_page_version().is_err());
    // Navigation normally changes the reader key. Use the real Store page
    // publication here to exercise a new revision with the same mounted reader.
    let page = store.ordered_page(visit.key.folder, PageRequest::Newest, app.inbox_sort()).unwrap();
    assert!(store.check_page_version().is_ok());
    app.messages = page.rows;
    assert_eq!(app.reader_header_key(), Some(visit.key));
    assert_eq!(app.body_text(), BODY);
    assert!(app.forward_draft(&visit, &[], format_date).is_none());

    let fresh = publish_selected(&mut app);
    let draft = app.forward_draft(&fresh, &[], format_date).unwrap();
    assert!(draft.fields().body.ends_with("\n\nNew snapshot."));
}

#[test]
fn forward_requires_a_formatted_source_date_and_rechecks_after_the_formatter() {
    let fixture = complete_message();
    let mut app = App::open(&fixture.path());
    let visit = publish_selected(&mut app);
    assert!(app.forward_draft(&visit, &[], |_| None).is_none());
    assert!(app.forward_draft(&visit, &[], format_date).is_some());

    let draft = app.forward_draft(&visit, &[], |millis| {
        fixture.exec(c"UPDATE messages SET attachment_count=1 WHERE id=10");
        format_date(millis)
    });
    // The edit invalidated the real Store revision, proving the formatter ran.
    assert!(app.store.as_ref().unwrap().check_page_version().is_err());
    assert!(draft.is_none());
}

#[test]
fn physical_empty_subject_and_stock_line_endings_survive_forward() {
    let fixture = complete_message();
    fixture.exec(c"UPDATE messages SET subject=NULL WHERE id=10;
        UPDATE message_parts SET data=CAST('Hi'||char(13,10)||'-- '||char(13,10)||'signature'||char(13,10) AS BLOB);
        UPDATE message_parts SET decoded_body_size=length(data)");
    let mut app = App::open(&fixture.path());
    let visit = publish_selected(&mut app);
    let draft = app.forward_draft(&visit, &[], format_date).unwrap();
    assert_eq!(draft.fields().subject, "Fwd: ");
    assert!(draft.fields().body.ends_with("Subject: \n\nHi\n-- \nsignature\n"));

    fixture.exec(c"UPDATE message_parts SET data=CAST('x'||char(13)||'y' AS BLOB), decoded_body_size=3");
    app.reload();
    app.select_message(MESSAGE);
    assert_eq!(app.body_text(), "x\ny");
    assert!(app.drawn_forward_visit().is_none());
    fixture.exec(c"UPDATE message_parts SET data=CAST('x'||char(13) AS BLOB), decoded_body_size=2");
    app.reload();
    app.select_message(MESSAGE);
    assert_eq!(app.body_text(), "x\n");
    assert!(app.drawn_forward_visit().is_none());
}

#[test]
fn reopened_offline_imap_forwards_the_selected_complete_original_not_a_display_row_or_retired_epoch() {
    let f = Fixture::new();
    let profile = f.path();
    // Registration and synthetic local cache only. Never run a sync or open a transport.
    crate::sync::configure_imap(&profile, "cache.invalid", 993, "fixture", "INBOX").unwrap();
    f.exec(c"UPDATE remote SET active=7,epoch=8,through_uid=3 WHERE id=1;
        WITH rows(id,epoch,uid,subj,kind,complete,own,body) AS (VALUES
            (10,7,1,'Local tide report','text/plain',1,'original','Original body.'||char(13,10)||'-- '||char(13,10)||'Harbor'),
            (11,7,2,'Cached rich text','text/html',1,'html','<p>Rich body.</p>'),
            (12,7,3,'Partial message','text/plain',0,'partial',''),
            (20,8,1,'Later epoch','text/plain',1,'replacement','New body.')),
        wire AS (SELECT *, 'From: Harbor <harbor@example.invalid>'||char(13,10)||
            'To: Old receiver <old@example.invalid>'||char(13,10)||'Cc: copy@example.invalid'||char(13,10)||
            'Bcc: hidden@example.invalid'||char(13,10)||'Date: Thu, 1 Jan 1970 00:00:00 +0000'||char(13,10)||
            'Subject: '||subj||char(13,10)||'Message-ID: <'||own||'@fixture.invalid>'||char(13,10)||
            'References: <ancestor@fixture.invalid>'||char(13,10)||'Content-Type: '||kind||'; charset=us-ascii'||
            char(13,10)||'Content-Transfer-Encoding: 7bit'||char(13,10,13,10) AS h FROM rows)
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,text_start,has_attachments)
            SELECT id,epoch,uid,0,CASE WHEN id=10 THEN 'Indexed caption' ELSE subj END,CAST(h||body AS BLOB),complete,kind='text/html',
                CASE WHEN complete=1 THEN length(h)+1 END,0 FROM wire;
        INSERT INTO imap_dates(id,date_ms) SELECT id,123000 FROM imap_messages;");
    let before = fs::read(&profile).unwrap();
    let first_visit = publish_selected(&mut App::open(&profile));
    let mut app = App::open(&profile);
    let reopened = publish_selected(&mut app);
    assert_eq!(app.messages.iter().find(|row| row.0 == MESSAGE).unwrap().1, "Indexed caption");
    // Forward's subject and sent instant below come from the original, not its list projections.
    assert_eq!(first_visit.key, reopened.key);
    assert!(app.forward_draft(&first_visit, &[], format_date).is_none());
    let mut draft = app.forward_draft(&reopened, &[], format_date).unwrap();
    assert!(draft.key().is_none() && matches!(draft.title(), StockLabel::ForwardTitle));
    let fields = draft.fields();
    assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
    assert_eq!(fields.subject, "Fwd: Local tide report");
    assert_eq!(fields.body, concat!("\n-------- Original Message --------\nFrom: Harbor <harbor@example.invalid>\n",
        "Sent: fixture date\nTo: Old receiver <old@example.invalid>\nCc: copy@example.invalid\n",
        "Subject: Local tide report\n\nOriginal body.\n-- \nHarbor"));
    let thread = fields.in_reply_to.as_ref().unwrap();
    assert_eq!(thread.message_id(), "<original@fixture.invalid>");
    assert_eq!(thread.references().as_deref(), Some("<original@fixture.invalid>"));
    draft.set(crate::draft::Field::To, "new-receiver@example.invalid".into());
    assert_eq!(draft.fields().to, "new-receiver@example.invalid");
    assert!(draft.key().is_none());
    for id in [11, 12] {
        let request = app.begin_reader(id).unwrap();
        assert!(app.forward_draft(&reopened, &[], format_date).is_none());
        let result = read(&app, request);
        if id == 11 { assert!(result.scene.as_ref().unwrap().text.contains("Rich body.")); }
        assert!(result.forward.is_none());
        assert!(app.finish_reader(result));
        assert!(app.drawn_forward_visit().is_none());
    }
    assert_eq!(fs::read(&profile).unwrap(), before); // Opening/forwarding didn't repair or update the cache.

    let request = app.begin_reader(MESSAGE).unwrap();
    let late = read(&app, request);
    assert!(late.forward.is_some());
    f.exec(c"UPDATE remote SET active=8 WHERE id=1");
    assert!(app.finish_reader(late)); // handled delivery, not an accepted Forward
    assert!(app.drawn_forward_visit().is_none());
    app.reload();
    assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(), [20]);
    let replacement = app.begin_reader(20).unwrap();
    let result = read(&app, replacement);
    assert!(app.finish_reader(result));
    let visit = app.drawn_forward_visit().unwrap();
    let draft = app.forward_draft(&visit, &[], format_date).unwrap();
    assert_eq!(draft.fields().subject, "Fwd: Later epoch");
    assert!(draft.fields().body.ends_with("\n\nNew body."));
    assert_eq!(draft.fields().in_reply_to.as_ref().unwrap().message_id(), "<replacement@fixture.invalid>");
}

#[test]
fn offline_imap_reply_uses_the_original_subject_for_both_editor_and_header_quote() {
    use crate::{reply::QuoteStyle, sync::sqlite::Db};
    let f = Fixture::new();
    let profile = f.path();
    crate::sync::configure_imap(&profile, "cache.invalid", 993, "fixture", "INBOX").unwrap();
    f.exec(c"UPDATE remote SET active=1,epoch=1,through_uid=1 WHERE id=1");
    let db = Db::open(&profile).unwrap();
    let first = "a".repeat(600);
    let second = "b".repeat(600);
    let wire = |suffix: &str| format!(
        "From: writer@example.invalid\r\nReply-To: desk@example.invalid\r\nMessage-ID: <original@fixture.invalid>\r\n\
         Subject: {first}  \r\n   {second} {suffix}\r\nContent-Type: text/plain\r\n\r\nBody");
    let title = format!("{first}     {second} café");
    let indexed: String = title.chars().take(1024).collect();
    let q = db.prepare(c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded,has_attachments)
        VALUES(10,1,1,0,?1,?2,1,0,x'426f6479',0)").unwrap();
    q.bind_text(1, &indexed).unwrap();
    q.bind_blob(2, wire("=?UTF-8?Q?caf=C3=A9?=").as_bytes()).unwrap();
    assert!(!q.row().unwrap());
    drop(q);
    db.exec(c"INSERT INTO imap_dates(id,date_ms) VALUES(10,0)").unwrap();
    let mut app = App::open(&profile);
    let visit = publish_selected(&mut app);
    assert_eq!(app.messages[0].1, indexed);
    assert_eq!(app.reader_subject_for_copy(&visit, "No subject").as_deref(), Some(title.as_str()));
    let offer = app.drawn_reply().unwrap();
    let draft = app.reply_draft_styled(offer, QuoteStyle::Header, &[], |_| None).unwrap();
    let fields = draft.fields();
    assert_eq!(fields.subject, format!("Re: {title}"));
    assert!(fields.body.contains(&format!("\nSubject: {title}\n")));
    assert_eq!(fields.to, "desk@example.invalid");
    assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<original@fixture.invalid>");
    assert_eq!(app.forward_draft(&visit, &[], |_| None).unwrap().fields().subject, format!("Fwd: {title}"));
    // Change only the retained wire suffix, not the id, indexed label or decoded body.
    let replace = db.prepare(c"UPDATE imap_messages SET raw=?1 WHERE id=10").unwrap();
    replace.bind_blob(1, wire("replacement").as_bytes()).unwrap();
    assert!(!replace.row().unwrap());
    drop(replace);
    assert!(app.reply_draft(offer).is_none());
    assert!(app.forward_draft(&visit, &[], |_| None).is_none());
    app.reload();
    publish_selected(&mut app);
    assert_eq!(app.messages[0].1, indexed);
    assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().subject,
        format!("Re: {first}     {second} replacement"));
    // A different original can have the exact same indexed prefix. Qualify both
    // draft actions from its intact MIME words, never the retained display row.
    let previous = app.drawn_forward_visit().unwrap();
    let replace = db.prepare(c"UPDATE imap_messages SET raw=?1 WHERE id=10").unwrap();
    replace.bind_blob(1, wire("=?L2?Q?=BF=F3=B3=E6?= =?KOI8-U?Q?=AE=BE?=").as_bytes()).unwrap();
    assert!(!replace.row().unwrap());
    drop(replace);
    assert!(app.forward_draft(&previous, &[], |_| None).is_none());
    app.reload();
    let fresh = publish_selected(&mut app);
    let decoded = format!("{first}     {second} żółć╝╬");
    assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().subject, format!("Re: {decoded}"));
    let forward = app.forward_draft(&fresh, &[], |_| None).unwrap();
    assert_eq!(forward.fields().subject, format!("Fwd: {decoded}"));
    assert!(forward.fields().to.is_empty() && forward.fields().cc.is_empty() && forward.fields().bcc.is_empty());
    // Win-1255 CA is undefined in the original codec. Even if display can
    // render a replacement character, that word and the previous decoded title
    // cannot become editable text. Reply retains its separate indexed fallback.
    let replace = db.prepare(c"UPDATE imap_messages SET raw=?1 WHERE id=10").unwrap();
    replace.bind_blob(1, wire("=?cp1255?Q?=CA?=").as_bytes()).unwrap();
    assert!(!replace.row().unwrap());
    drop(replace);
    assert!(app.forward_draft(&fresh, &[], |_| None).is_none());
    app.reload();
    let request = app.begin_reader(MESSAGE).unwrap();
    let result = read(&app, request);
    assert!(app.finish_reader(result));
    assert!(app.drawn_forward_visit().is_none());
    let reply = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(reply.fields().subject, format!("Re: {indexed}"));
}

#[test]
fn selected_offline_imap_heading_can_outgrow_the_forward_budget_without_offering_forward() {
    use crate::sync::sqlite::Db;
    let f = Fixture::new();
    let profile = f.path();
    crate::sync::configure_imap(&profile, "cache.invalid", 993, "fixture", "INBOX").unwrap();
    f.exec(c"UPDATE remote SET active=1,epoch=1,through_uid=1 WHERE id=1");
    let db = Db::open(&profile).unwrap();
    let line = "郵".repeat(250);
    let folded = format!("{line}\r\n\t").repeat(8);
    let title = format!("{line} ").repeat(8) + "café";
    let prefix: String = title.chars().take(crate::store::FEED_SUBJECT_CHARS).collect();
    let bytes = |end: &str| format!("Subject: {folded}{end}\r\nContent-Type: text/plain\r\n\r\nBody");
    let q = db.prepare(c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded,has_attachments)
        VALUES(10,1,1,0,?1,?2,1,0,x'426f6479',0)").unwrap();
    q.bind_text(1, &prefix).unwrap();
    q.bind_blob(2, bytes("=?UTF-8?Q?caf=C3=A9?=").as_bytes()).unwrap();
    assert!(!q.row().unwrap());
    drop(q);
    db.exec(c"INSERT INTO imap_dates(id,date_ms) VALUES(10,0)").unwrap();
    let mut app = App::open(&profile);
    app.select_message(MESSAGE);
    let first = app.drawn_reader_visit().unwrap();
    assert_eq!(app.messages[app.open_reader_row().unwrap()].1, prefix);
    assert_eq!(app.reader_subject_for_copy(&first, "No subject").as_deref(), Some(title.as_str()));
    assert!(app.drawn_forward_visit().is_none() && app.drawn_reply().is_none());

    // Same page ID and prefix, but the new tail cannot produce a complete single-line header.
    let q = db.prepare(c"UPDATE imap_messages SET raw=?1 WHERE id=10").unwrap();
    q.bind_blob(1, bytes("=?UTF-8?Q?bad=09tail?=").as_bytes()).unwrap();
    assert!(!q.row().unwrap());
    drop(q);
    assert!(app.reader_subject_for_copy(&first, "No subject").is_none());
    app.reload();
    app.select_message(MESSAGE);
    let second = app.drawn_reader_visit().unwrap();
    assert_eq!(app.reader_subject_for_copy(&second, "No subject").as_deref(), Some(prefix.as_str()));
    assert!(app.drawn_forward_visit().is_none() && app.drawn_reply().is_none());
}

#[test]
fn welcome_maildir_forwards_only_a_proved_original_even_with_the_source_offline() {
    use crate::sync;
    let f = Fixture::new();
    let profile = f.path();
    let source = profile.with_file_name("maildir");
    let parked = profile.with_file_name("disconnected");
    for name in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(name)).unwrap(); }
    fs::write(source.join("new/plain"), concat!(
        "From: Harbor <harbor@example.invalid>\r\nTo: Pier <pier@example.invalid>\r\n",
        "Cc: copy@example.invalid\r\nBcc: hidden@example.invalid\r\n",
        "Subject: Harbor\r\n   report\r\nDate: Thu, 1 Jan 1970 00:00:00 +0000\r\n",
        "Message-ID: <own@fixture.invalid>\r\nReferences: <ancestor@fixture.invalid>\r\n",
        "In-Reply-To: <ancestor@fixture.invalid>\r\nContent-Type: text/plain; charset=us-ascii\r\n",
        "Content-Transfer-Encoding: 7bit\r\n\r\nLow tide.\r\n-- \r\nHarbor office."
    )).unwrap();
    fs::write(source.join("new/mixed"), concat!(
        "From: harbor@example.invalid\r\nSubject: With enclosure\r\nMessage-ID: <mixed@fixture.invalid>\r\n",
        "Content-Type: multipart/mixed; boundary=part\r\n\r\n",
        "--part\r\nContent-Type: text/plain\r\n\r\nReadable preview.\r\n",
        "--part\r\nContent-Type: text/plain\r\nContent-Disposition: attachment; filename=note.txt\r\n\r\n",
        "Enclosed text.\r\n--part--\r\n"
    )).unwrap();
    // The same captured selection used by the Welcome Maildir button, not direct cache inserts.
    let outcome = sync::refresh_selected(&profile, Some(&source), |chosen| chosen.unwrap().scan(&profile))
        .map_err(|e| e.message).unwrap();
    assert_eq!(outcome, sync::Outcome::Synced { added: 2, updated: 0, removed: 0 });
    fs::rename(&source, &parked).unwrap();

    let missing = Fixture::new();
    let welcome = App::open(&missing.path());
    assert!(welcome.can_choose_initial_account());
    let open = || welcome.open_existing_account(&profile).unwrap();
    let mut app = open();
    assert_eq!(app.messages.len(), 2);
    let mixed = app.messages.iter().find(|r| r.1 == "With enclosure").unwrap().0;
    let plain = app.messages.iter().find(|r| r.0 != mixed).unwrap().0;
    let key = app.begin_reader(plain).unwrap();
    assert!(app.drawn_forward_visit().is_none());
    let result = read(&app, key);
    assert!(app.finish_reader(result));
    assert_eq!(app.message_id, Some(plain));
    assert_eq!(app.body_text(), "Low tide.\n-- \nHarbor office.");
    let visit = app.drawn_forward_visit().unwrap();
    let mut draft = app.forward_draft(&visit, &[], format_date).unwrap();
    assert!(draft.key().is_none() && !draft.is_dirty() && matches!(draft.title(), StockLabel::ForwardTitle));
    let fields = draft.fields();
    assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
    assert_eq!(fields.subject, "Fwd: Harbor   report");
    assert_eq!(fields.body, concat!(
        "\n-------- Original Message --------\nFrom: Harbor <harbor@example.invalid>\nSent: fixture date\n",
        "To: Pier <pier@example.invalid>\nCc: copy@example.invalid\nSubject: Harbor   report\n\n",
        "Low tide.\n-- \nHarbor office."
    ));
    let thread = fields.in_reply_to.as_ref().unwrap();
    assert_eq!(thread.message_id(), "<own@fixture.invalid>");
    assert_eq!(thread.references().as_deref(), Some("<own@fixture.invalid>"));
    draft.set(crate::draft::Field::To, "chosen@example.invalid".into());
    assert_eq!(draft.fields().to, "chosen@example.invalid");
    assert!(draft.key().is_none() && draft.fields().cc.is_empty() && draft.fields().bcc.is_empty());

    let key = app.begin_reader(mixed).unwrap();
    assert!(app.forward_draft(&visit, &[], format_date).is_none());
    let result = read(&app, key);
    assert!(app.finish_reader(result));
    assert!(app.body_text().contains("Readable preview."));
    assert!(app.drawn_forward_visit().is_none());
    drop(app);

    // Restore the historical v12 schema: body, dates, thread and recipient headers
    // remain intact, but that writer did not witness a complete forwardable original.
    f.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "PRAGMA user_version=12; COMMIT"));
    let read_history = || {
        let mut app = open();
        let key = app.begin_reader(plain).unwrap();
        let result = read(&app, key);
        assert!(app.finish_reader(result));
        assert_eq!(app.message_id, Some(plain));
        assert_eq!(app.body_text(), "Low tide.\n-- \nHarbor office.");
        assert_eq!(app.compact_reader_recipients().unwrap().total(), 3);
        assert!(app.drawn_forward_visit().is_none());
        assert!(app.forward_draft(&visit, &[], format_date).is_none());
    };
    read_history();
    fs::rename(&parked, &source).unwrap();
    assert_eq!(sync::run_pending(&profile).unwrap(), sync::Outcome::Synced { added: 0, updated: 0, removed: 0 });
    fs::rename(&source, &parked).unwrap();
    read_history();
}

#[test]
fn offline_forward_and_inbox_agree_on_complete_split_subject_words() {
    use crate::sync;
    let fixture = Fixture::new();
    let profile = fixture.path();
    let maildir = profile.with_file_name("maildir");
    for name in ["new", "cur", "tmp"] { fs::create_dir_all(maildir.join(name)).unwrap(); }
    let wire = concat!(
        "From: A <a@example.invalid>\r\nBcc: private@example.invalid\r\n",
        "Subject: Ticket (=?CP932?Q?=95?=\r\n =?Shift_JIS?Q?=F1=8D=90?=)\r\n",
        "Content-Type: text/plain; charset=us-ascii\r\n\r\nBody");
    fs::write(maildir.join("new/item"), wire).unwrap();
    sync::refresh_selected(&profile, Some(&maildir), |chosen| chosen.unwrap().scan(&profile)).map_err(|e| e.message).unwrap();
    fs::rename(&maildir, profile.with_file_name("offline")).unwrap();
    let mut app = App::open(&profile);
    assert_eq!(app.messages.len(), 1);
    assert_eq!(app.messages[0].1, "Ticket (報告)");
    let id = app.messages[0].0;
    let request = app.begin_reader(id).unwrap();
    assert!(app.finish_reader(read(&app, request)));
    let visit = app.drawn_forward_visit().unwrap();
    let draft = app.forward_draft(&visit, &[], |_| unreachable!("no sent date")).unwrap();
    let fields = draft.fields();
    assert_eq!(fields.subject, "Fwd: Ticket (報告)");
    assert!(fields.body.contains("\nSubject: Ticket (報告)\n\nBody"));
    assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty());
    assert!(!fields.body.contains("private@example.invalid"));
    app.dismiss_reader();
    assert!(app.forward_draft(&visit, &[], |_| None).is_none());
}

#[test]
fn reopened_maildir_reply_quotes_the_full_retained_subject_without_reopening_the_source() {
    use crate::reply::QuoteStyle;
    let f = Fixture::new();
    let profile = f.path();
    let mail = profile.with_file_name("mail");
    for name in ["cur", "new", "tmp"] { fs::create_dir_all(mail.join(name)).unwrap(); }
    let first = "a".repeat(700);
    let tail = "x".repeat(600);
    let title = format!("{first}   {tail}");
    fs::write(mail.join("new/letter"), format!(
        "From: author@example.invalid\r\nReply-To: team@example.invalid\r\nMessage-ID: <m@fixture.invalid>\r\n\
         Subject: {first}\r\n   {tail}\r\nContent-Type: text/plain\r\n\r\nBody")).unwrap();
    crate::sync::configure_maildir(&profile, &mail).unwrap();
    crate::sync::run_pending(&profile).unwrap();
    fs::rename(&mail, profile.with_file_name("offline")).unwrap();
    let mut app = App::open(&profile);
    assert_eq!(app.messages[0].1, title.chars().take(1024).collect::<String>());
    let req = app.begin_reader(app.messages[0].0).unwrap();
    assert!(app.finish_reader(read(&app, req)));
    let heading = app.drawn_reader_visit().unwrap();
    assert_eq!(app.reader_subject_for_copy(&heading, "No subject").as_deref(), Some(title.as_str()));
    let stale = app.drawn_reply().unwrap();
    let draft = app.reply_draft_styled(stale, QuoteStyle::Header, &[], |_| None).unwrap();
    assert_eq!(draft.fields().to, "team@example.invalid");
    assert_eq!(draft.fields().subject, format!("Re: {title}"));
    assert!(draft.fields().body.contains(&format!("\nSubject: {title}\n")));
    f.exec(c"UPDATE maildir_bodies SET forward_headers=NULL");
    assert!(app.reply_draft(stale).is_none());
    app.reload();
    app.select_message(req.id);
    assert!(app.reader_subject_for_copy(&heading, "No subject").is_none());
    assert_eq!(app.reader_subject_for_copy(&app.drawn_reader_visit().unwrap(), "No subject").as_deref(),
        Some(app.messages[0].1.as_str()));
    let fresh = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(fresh.fields().to, "team@example.invalid");
    assert_eq!(fresh.fields().subject, format!("Re: {}", app.messages[0].1));
}

#[test]
fn recovered_offline_title_is_visible_but_cannot_seed_a_forward() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let maildir = profile.with_file_name("maildir");
    for dir in ["new", "cur", "tmp"] { fs::create_dir_all(maildir.join(dir)).unwrap(); }
    fs::write(maildir.join("new/damaged"), concat!(
        "From: A <a@example.invalid>\r\n",
        "Subject: =?UTF-8?B?YR?= : (=?CP932?Q?=95?=\r\n =?Shift_JIS?Q?=F1=8D=90?=)\r\n",
        "Content-Type: text/plain; charset=us-ascii\r\n\r\nReadable")).unwrap();
    crate::sync::refresh_selected(&profile, Some(&maildir), |chosen| chosen.unwrap().scan(&profile))
        .map_err(|e| e.message).unwrap();
    fs::rename(&maildir, profile.with_file_name("offline")).unwrap();
    let mut app = App::open(&profile);
    assert_eq!(app.messages.len(), 1);
    let id = app.messages[0].0;
    let title = "=?UTF-8?B?YR?= : (報告)";
    assert_eq!(app.messages[0].1, title);
    let request = app.begin_reader(id).unwrap();
    assert!(app.finish_reader(read(&app, request)));
    assert_eq!(app.body_text(), "Readable");
    assert!(app.drawn_forward_visit().is_none());
    app.dismiss_reader();
    assert_eq!(app.messages[0].0, id);
    assert_eq!(app.messages[0].1, title);
}

#[test]
fn physical_subject_admission_is_independent_of_sqlite_text_encoding() {
    use crate::{reply::QuoteStyle, sync::sqlite::Db};
    let set = |db: &Db, subject: &str| {
        let q = db.prepare(c"UPDATE messages SET subject=?1 WHERE id=10").unwrap();
        q.bind_text(1, subject).unwrap();
        assert!(!q.row().unwrap());
    };
    for init in [c"PRAGMA encoding='UTF-8'; CREATE TABLE marker(id)",
                 c"PRAGMA encoding='UTF-16le'; CREATE TABLE marker(id)",
                 c"PRAGMA encoding='UTF-16be'; CREATE TABLE marker(id)"] {
        let f = Fixture::new();
        f.exec(init);
        let f = populate_complete(f);
        let profile = f.path();
        let db = Db::open(&profile).unwrap();
        // MIME BLOBs are real wire octets, not text cast to the database encoding.
        let q = db.prepare(c"UPDATE message_parts SET header=?1,data=?2,decoded_body_size=?3 WHERE id=20").unwrap();
        q.bind_blob(1, concat!("From: Writer <writer@example.invalid>\r\n",
            "To: Reader <reader@example.invalid>\r\nMessage-ID: <original@example.invalid>\r\n",
            "Content-Type: text/plain; charset=UTF-8\r\n").as_bytes()).unwrap();
        q.bind_blob(2, BODY.as_bytes()).unwrap();
        q.bind_int(3, BODY.len() as i64).unwrap();
        assert!(!q.row().unwrap());
        drop(q);
        for (title, admitted) in [("a".repeat(4096), true), ("界".repeat(2048), true),
            ("💌".repeat(1024), true), ("a".repeat(4097), false), ("界".repeat(2049), false),
            (String::from("left\0right"), false), (String::from("left\u{2028}right"), false)] {
            set(&db, &title);
            let mut app = App::open(&profile);
            let request = app.begin_reader(MESSAGE).unwrap();
            assert!(app.finish_reader(read(&app, request)));
            assert_eq!(app.body_text(), BODY);
            assert_eq!(app.drawn_reply().is_some(), admitted);
            assert_eq!(app.drawn_forward_visit().is_some(), admitted);
            if !admitted { continue; }
            let reply = app.drawn_reply().unwrap();
            let visit = app.drawn_forward_visit().unwrap();
            let draft = app.reply_draft_styled(reply, QuoteStyle::Header, &[], format_date).unwrap();
            assert_eq!(draft.fields().subject, format!("Re: {title}"));
            assert_eq!(draft.fields().to, "writer@example.invalid");
            assert!(draft.fields().body.contains(&format!("\nSubject: {title}\n")));
            let forward = app.forward_draft(&visit, &[], format_date).unwrap();
            assert_eq!(forward.fields().subject, format!("Fwd: {title}"));
            assert!(forward.fields().to.is_empty() && forward.fields().bcc.is_empty());
            // For long labels even the visible prefix is unchanged. The old
            // visit must never seed a draft from the replacement subject.
            let mut changed = title.clone();
            changed.pop();
            changed.push('Z');
            set(&db, &changed);
            assert!(app.reply_draft(reply).is_none());
            assert!(app.forward_draft(&visit, &[], format_date).is_none());
        }
    }
}

struct TransferLetter {
    subject: &'static str,
    charset: &'static str,
    encoding: &'static str,
    wire_body: &'static [u8],
    decoded: &'static str, // After transfer/charset decoding, before RFC 3676 reconstruction.
    flowed: Option<(bool, &'static str)>, // DelSp and exact selected UTF-8 projection.
}

// The first QP transport fold splits the encoded é; subsequent escaped spaces
// are RFC 3676 flow markers, not transfer folds. Two leading spaces expose a
// second, incorrect unstuffing. Changing quote depth and "-- " stop continuation.
const FLOWED_QP: &[u8] = b"Caf=C3=\r\n=A9=20\r\nau port.\r\n  indented\r\n> Old=20\r\n> line=20\r\n>> Deeper\r\nSigned=20\r\n--=20\r\nCapitaine";
const FLOWED_DECODED: &str = "Café \r\nau port.\r\n  indented\r\n> Old \r\n> line \r\n>> Deeper\r\nSigned \r\n-- \r\nCapitaine";

const TRANSFERS: &[TransferLetter] = &[
    TransferLetter { subject: "Crew note", charset: "utf-8", encoding: "quoted-printable",
        wire_body: b"Fran=C3=A7ais =C3=A0=\r\n bord.\r\n--=20\r\n=C3=89quipage",
        decoded: "Français à bord.\r\n-- \r\nÉquipage", flowed: None },
    TransferLetter { subject: "Pier note", charset: "utf-8", encoding: "base64",
        wire_body: b"Q2Fmw6kgYXQgdGhlIHBp\r\nZXIuDQotLSANClJlbsOp",
        decoded: "Café at the pier.\r\n-- \r\nRené", flowed: None },
    TransferLetter { subject: "Harbor fare", charset: "windows-1252", encoding: "8bit",
        wire_body: b"Caf\xe9: \x805.\r\n-- \r\nAndr\xe9",
        decoded: "Café: €5.\r\n-- \r\nAndré", flowed: None },
    TransferLetter { subject: "Island note", charset: "iso-8859-1", encoding: "quoted-printable",
        wire_body: b"Cura=E7ao =E0 bord.\r\n--=20\r\nAm=E9lie",
        decoded: "Curaçao à bord.\r\n-- \r\nAmélie", flowed: None },
    TransferLetter { subject: "Spaces kept", charset: "utf-8", encoding: "quoted-printable",
        wire_body: FLOWED_QP, decoded: FLOWED_DECODED, flowed: Some((false,
            "Café au port.\r\n indented\r\n> Old line \r\n>> Deeper\r\nSigned \r\n-- \r\nCapitaine")) },
    TransferLetter { subject: "Spaces deleted", charset: "utf-8", encoding: "quoted-printable",
        wire_body: FLOWED_QP, decoded: FLOWED_DECODED, flowed: Some((true,
            "Caféau port.\r\n indented\r\n> Oldline\r\n>> Deeper\r\nSigned\r\n-- \r\nCapitaine")) },
    TransferLetter { subject: "Wide harbor", charset: "utf-16le", encoding: "base64",
        wire_body: b"SABhAHIAYgBvAHIAIAA82ArfDQAKAA1UDQAKAA0BIABiAGUAYQBjAG8AbgA=",
        decoded: "Harbor 🌊\r\n名\r\nč beacon", flowed: None },
    TransferLetter { subject: "Wide sail", charset: "utf-16", encoding: "base64",
        wire_body: b"gjkAIABhAHIAcgBpAHYAZQBzAA0ACgAtAC0AIAANAAoAQQB2AGUAcgB5",
        decoded: "船 arrives\r\n-- \r\nAvery", flowed: None },
    TransferLetter { subject: "Port letter", charset: "windows-1251", encoding: "base64",
        wire_body: b"z+jx/OzuIOjnIO/u8PLgDQrW5e3gOiA1IIg=",
        decoded: "Письмо из порта\r\nЦена: 5 €", flowed: None },
    TransferLetter { subject: "Deck letter", charset: "koi8-r", encoding: "base64",
        wire_body: b"8M/e1MEgzsEgws/S1NUNCrPW",
        decoded: "Почта на борту\r\nЁж", flowed: None },
    TransferLetter { subject: "Warsaw letter", charset: "latin2", encoding: "base64",
        wire_body: b"WmG/87PmIGfqtmyx", decoded: "Zażółć gęślą", flowed: None },
    TransferLetter { subject: "Izmir letter", charset: "l5", encoding: "base64",
        wire_body: b"3WxldGn+aW0g/fDe", decoded: "İletişim ığŞ", flowed: None },
    TransferLetter { subject: "Ocean postcard", charset: "utf-32", encoding: "base64",
        wire_body: b"//4AAG9wAADwUwAAIAAAAArzAQANAAAACgAAAC0AAAAtAAAAIAAAAA0AAAAKAAAAOYIAAOFUAAA=",
        decoded: "灯台 🌊\r\n-- \r\n船員", flowed: None },
    TransferLetter { subject: "Mountain postcard", charset: "utf-32be", encoding: "base64",
        wire_body: b"AABccQAAACAAAfX7AAAADQAAAAoAAAAtAAAALQAAACAAAAANAAAACgAAAEEAAAByAAAAaQ==",
        decoded: "山 🗻\r\n-- \r\nAri", flowed: None },
    TransferLetter { subject: "Island postcard", charset: "utf-32le", encoding: "base64",
        wire_body: b"zgAAAGwAAABlAAAAIAAAAPP2AQANAAAACgAAAC0AAAAtAAAAIAAAAA0AAAAKAAAAUgAAAGUAAABuAAAA6QAAAA==",
        decoded: "Île 🛳\r\n-- \r\nRené", flowed: None },
    TransferLetter { subject: "Seoul letter", charset: "euc-kr", encoding: "base64",
        wire_body: b"vK2/77+hvK0gv8Igxu3B9g0KLS0gDQq/7MO8sbk=",
        decoded: "서울에서 온 편지\r\n-- \r\n우체국", flowed: None },
];

impl TransferLetter {
    fn message_id(&self) -> String {
        format!("<{}@fixture.invalid>", self.subject.to_ascii_lowercase().replace(' ', "-"))
    }

    fn content_type(&self) -> String {
        let format = match self.flowed {
            None => "", Some((false, _)) => "; format=flowed; delsp=no", Some((true, _)) => "; format=flowed; delsp=yes",
        };
        format!("text/plain; charset={}{format}", self.charset)
    }

    fn selected(&self) -> &str {
        self.flowed.map_or(self.decoded, |(_, projected)| projected)
    }

    fn wire(&self) -> Vec<u8> {
        let mut wire = format!("From: harbor@example.invalid\r\nTo: lists@example.invalid\r\n\
            Cc: copied@example.invalid\r\nBcc: private@example.invalid\r\nSubject: {}\r\n\
            Message-ID: {}\r\nReferences: <ancestor@fixture.invalid>\r\n\
            Content-Type: {}\r\nContent-Transfer-Encoding: {}\r\n\r\n",
            self.subject, self.message_id(), self.content_type(), self.encoding).into_bytes();
        wire.extend_from_slice(self.wire_body);
        wire
    }

    fn original_octets(&self) -> usize {
        match self.charset {
            "utf-8" => self.decoded.len(),
            "utf-32" => 4 + 4 * self.decoded.chars().count(), // generic sample has a little-endian BOM
            "utf-32le" | "utf-32be" => 4 * self.decoded.chars().count(),
            "utf-16le" | "utf-16" => 2 * self.decoded.encode_utf16().count(), // no BOM in these samples
            "windows-1252" | "iso-8859-1" | "windows-1251" | "koi8-r" | "latin2" | "l5" => self.decoded.chars().count(),
            "euc-kr" => 29, // KS X 1001 octets in the Seoul fixture, not its UTF-8 length
            _ => unreachable!(),
        }
    }

    fn open_forward(&self, app: &mut App) -> ReaderVisit {
        let id = app.messages.iter().find(|row| row.1 == self.subject).unwrap().0;
        let request = app.begin_reader(id).unwrap();
        let result = read(app, request);
        assert!(app.finish_reader(result));
        let visible = self.selected().replace("\r\n", "\n");
        assert_eq!(app.body_text(), visible);
        let visit = app.drawn_forward_visit().unwrap();
        let draft = app.forward_draft(&visit, &[], |_| None).unwrap();
        assert!(draft.key().is_none() && !draft.is_dirty() && matches!(draft.title(), StockLabel::ForwardTitle));
        let fields = draft.fields();
        assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
        assert_eq!(fields.subject, format!("Fwd: {}", self.subject));
        assert_eq!(fields.body, format!("\n-------- Original Message --------\nFrom: harbor@example.invalid\n\
            To: lists@example.invalid\nCc: copied@example.invalid\nSubject: {}\n\n{}", self.subject, visible));
        let thread = fields.in_reply_to.as_ref().unwrap();
        let own_id = self.message_id();
        assert_eq!(thread.message_id(), own_id.as_str());
        assert_eq!(thread.references().as_deref(), Some(own_id.as_str()));
        visit
    }
}

fn readable_without_forward(app: &mut App, id: i64, expected: &str) {
    app.reload();
    let request = app.begin_reader(id).unwrap();
    let result = read(app, request);
    assert!(app.finish_reader(result));
    assert_eq!(app.body_text(), expected);
    assert!(app.drawn_forward_visit().is_none());
}

#[test]
fn account_forwards_the_rendered_decoded_part_only_with_its_original_size_and_encoding() {
    for letter in TRANSFERS {
        let f = complete_message();
        let profile = f.path();
        {
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET data=?1,decoded_body_size=?2,encoding=?3,charset=?4,
                header=CAST(replace(CAST(header AS TEXT),'text/plain; charset=UTF-8',?5)||
                    'Content-Transfer-Encoding: '||?3||char(13,10) AS BLOB)
                WHERE id=20").unwrap();
            q.bind_blob(1, letter.wire_body).unwrap();
            q.bind_int(2, letter.original_octets() as i64).unwrap();
            q.bind_text(3, letter.encoding).unwrap();
            q.bind_text(4, letter.charset).unwrap();
            q.bind_text(5, &letter.content_type()).unwrap();
            assert!(!q.row().unwrap());
        }
        let mut app = App::open(&profile);
        let visit = publish_selected(&mut app);
        let visible = letter.selected().replace("\r\n", "\n");
        assert_eq!(app.body_text(), visible);
        let draft = app.forward_draft(&visit, &[], format_date).unwrap();
        let fields = draft.fields();
        assert!(draft.key().is_none() && !draft.is_dirty() && matches!(draft.title(), StockLabel::ForwardTitle));
        assert_eq!(fields.subject, "Fwd: Fixture subject");
        assert_eq!(fields.body, format!("\n-------- Original Message --------\nFrom: Writer <writer@example.invalid>\n\
            Sent: fixture date\nTo: Old recipient <old@example.invalid>\nCc: copied@example.invalid\n\
            Subject: Fixture subject\n\n{visible}"));
        assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
        let thread = fields.in_reply_to.as_ref().unwrap();
        assert_eq!(thread.message_id(), "<original@example.invalid>");
        assert_eq!(thread.references().as_deref(), Some("<original@example.invalid>"));

        // Android stores both the original wire BLOB and the number of decoded
        // octets. Mistaking the wire length for the latter must retire Forward
        // without pretending the ordinary reader can no longer decode the body.
        if letter.encoding == "8bit" {
            // A direct part's wire length IS correct; instead substitute the UTF-8 editor length.
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE message_parts SET decoded_body_size=?1 WHERE id=20").unwrap();
            q.bind_int(1, letter.decoded.len() as i64).unwrap();
            assert!(!q.row().unwrap());
        } else {
            f.exec(c"UPDATE message_parts SET decoded_body_size=length(data) WHERE id=20");
        }
        assert!(app.forward_draft(&visit, &[], format_date).is_none());
        readable_without_forward(&mut app, MESSAGE, &visible);

        if letter.encoding == "8bit" {
            // Correct octet count, unchanged bytes and charset; only the original
            // transfer header is gone. Do not let the cached 8bit label upgrade it.
            f.exec(c"UPDATE message_parts SET decoded_body_size=length(data),header=CAST(replace(
                CAST(header AS TEXT),'Content-Transfer-Encoding: 8bit'||char(13,10),'') AS BLOB) WHERE id=20");
            readable_without_forward(&mut app, MESSAGE, &visible);
            f.exec(c"UPDATE message_parts SET data=X'4153434949',decoded_body_size=5 WHERE id=20");
            app.reload();
            let visit = publish_selected(&mut app);
            assert!(app.forward_draft(&visit, &[], format_date).unwrap().fields().body.ends_with("\n\nASCII"));
        }
        if letter.charset == "windows-1251" {
            // Correct encoding and byte count; the sole bad octet is recoverable
            // in the read-only view, not an authentic character for an unsent draft.
            f.exec(c"UPDATE message_parts SET data=CAST('QZhC' AS BLOB),decoded_body_size=3 WHERE id=20");
            readable_without_forward(&mut app, MESSAGE, "A�B");
        }
        if letter.charset == "iso-8859-1" {
            // Restore the correct original octet size and change ONLY the cache's
            // charset. Even identical displayed body text doesn't prove
            // that the physical header and cached part declared the same encoding.
            {
                let db = crate::sync::sqlite::Db::open(&profile).unwrap();
                let q = db.prepare(c"UPDATE message_parts SET decoded_body_size=?1,charset='windows-1252' WHERE id=20").unwrap();
                q.bind_int(1, letter.original_octets() as i64).unwrap();
                assert!(!q.row().unwrap());
            }
            readable_without_forward(&mut app, MESSAGE, &visible);
            // The reader preserves the ISO Latin-1 control, but a draft must refuse it.
            f.exec(c"UPDATE message_parts SET charset='iso-8859-1',data=CAST('Needs =80.' AS BLOB),
                decoded_body_size=8 WHERE id=20");
            readable_without_forward(&mut app, MESSAGE, "Needs \u{80}.");
        }
    }
}

#[test]
fn offline_maildir_forwards_complete_transfer_decoded_letters_including_signatures() {
    let f = Fixture::new();
    let profile = f.path();
    let source = profile.with_file_name("maildir");
    for dir in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(dir)).unwrap(); }
    for letter in TRANSFERS { fs::write(source.join("new").join(letter.subject), letter.wire()).unwrap(); }
    let import = crate::sync::refresh_selected(&profile, Some(&source), |chosen| chosen.unwrap().scan(&profile))
        .map_err(|e| e.message).unwrap();
    assert_eq!(import, crate::sync::Outcome::Synced { added: TRANSFERS.len(), updated: 0, removed: 0 });
    fs::rename(&source, profile.with_file_name("offline")).unwrap();
    let mut app = App::open(&profile);
    for letter in TRANSFERS { letter.open_forward(&mut app); }
}

#[test]
fn cached_imap_forwards_only_the_verified_transfer_decoded_selected_body() {
    let f = Fixture::new();
    let profile = f.path();
    crate::sync::configure_imap(&profile, "cache.invalid", 993, "fixture", "INBOX").unwrap();
    {
        let db = crate::sync::sqlite::Db::open(&profile).unwrap();
        let state = db.prepare(c"UPDATE remote SET active=1,epoch=1,through_uid=?1 WHERE id=1").unwrap();
        state.bind_int(1, TRANSFERS.len() as i64).unwrap();
        assert!(!state.row().unwrap());
        for (index, letter) in TRANSFERS.iter().enumerate() {
            let q = db.prepare(c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded,has_attachments)
                VALUES(?1,1,?1,0,?2,?3,1,0,?4,0)").unwrap();
            q.bind_int(1, index as i64 + 1).unwrap();
            q.bind_text(2, letter.subject).unwrap();
            q.bind_blob(3, &letter.wire()).unwrap();
            q.bind_blob(4, letter.selected().as_bytes()).unwrap();
            assert!(!q.row().unwrap());
        }
        db.exec(c"INSERT INTO imap_dates(id,date_ms) SELECT id,0 FROM imap_messages").unwrap();
    }
    let mut app = App::open(&profile);
    for letter in TRANSFERS.iter().filter(|letter| letter.flowed.is_none()) {
        letter.open_forward(&mut app);
    }
    for letter in TRANSFERS.iter().filter(|letter| letter.flowed.is_some()) {
        let visit = letter.open_forward(&mut app);
        let late = read(&app, visit.key);
        assert!(late.forward.is_some());
        // Same complete original, folder, UID and signature. The selected cache
        // now holds the pre-deflow transfer instead of the displayed projection.
        {
            let db = crate::sync::sqlite::Db::open(&profile).unwrap();
            let q = db.prepare(c"UPDATE imap_messages SET decoded=?1 WHERE id=?2").unwrap();
            q.bind_blob(1, letter.decoded.as_bytes()).unwrap();
            q.bind_int(2, visit.key.id).unwrap();
            assert!(!q.row().unwrap());
        }
        assert!(app.forward_draft(&visit, &[], |_| None).is_none());
        readable_without_forward(&mut app, visit.key.id, &letter.decoded.replace("\r\n", "\n"));
        assert!(!app.finish_reader(late));
        assert!(app.drawn_forward_visit().is_none());
    }
    TRANSFERS[3].open_forward(&mut app);
    let cp1252 = &TRANSFERS[2];
    let original_cp = cp1252.open_forward(&mut app);
    let late = read(&app, original_cp.key);
    assert!(late.forward.is_some());
    // Replace the euro in the original while retaining its UTF-8 display
    // projection, epoch, UID, subject, signature, and thread identity.
    let mut replacement = cp1252.wire();
    *replacement.iter_mut().find(|b| **b == 0x80).unwrap() = b'$';
    {
        let db = crate::sync::sqlite::Db::open(&profile).unwrap();
        let q = db.prepare(c"UPDATE imap_messages SET raw=?1 WHERE id=?2").unwrap();
        q.bind_blob(1, &replacement).unwrap();
        q.bind_int(2, original_cp.key.id).unwrap();
        assert!(!q.row().unwrap());
    }
    assert!(app.forward_draft(&original_cp, &[], |_| None).is_none());
    readable_without_forward(&mut app, original_cp.key.id, &cp1252.decoded.replace("\r\n", "\n"));
    assert!(!app.finish_reader(late));
    assert!(app.drawn_forward_visit().is_none());
    TRANSFERS[0].open_forward(&mut app);
    let original = TRANSFERS[1].open_forward(&mut app);
    // Same active UID, original wire bytes and UTF-8 body prefix. An altered
    // signature is still readable but is no longer the complete decoded original.
    f.exec(c"UPDATE imap_messages SET decoded=CAST('Café at the pier.'||char(13,10)||'-- '||char(13,10)||'Someone else' AS BLOB)
        WHERE id=2");
    assert!(app.forward_draft(&original, &[], |_| None).is_none());
    app.reload();
    let request = app.begin_reader(original.key.id).unwrap();
    let result = read(&app, request);
    assert!(app.finish_reader(result));
    assert_eq!(app.body_text(), "Café at the pier.\n-- \nSomeone else");
    assert!(app.drawn_forward_visit().is_none());
}
