// Exercise the UI reply publication from actual read-only Maildir imports.
use crate::{sync, tests::Fixture, App};
use std::{
    fs,
    path::{Path, PathBuf},
};

fn register(profile: &Path) -> PathBuf {
    let source = profile.with_file_name("maildir");
    for sub in ["cur", "new", "tmp"] {
        fs::create_dir_all(source.join(sub)).unwrap();
    }
    sync::configure_maildir(profile, &source).unwrap();
    source.join("new")
}

fn refresh(profile: &Path, added: usize, updated: usize, removed: usize) {
    assert_eq!(
        sync::run_pending(profile).unwrap(),
        sync::Outcome::Synced {
            added,
            updated,
            removed
        }
    );
}

fn message(subject: &str, routing: &str, text: &str) -> String {
    format!("Subject: {subject}\r\n{routing}To: inbox@example.invalid\r\nCc: other@example.invalid\r\nBcc: private@example.invalid\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>{text}</p>")
}

fn select(app: &mut App, subject: &str) -> i64 {
    let id = app.messages.iter().find(|row| row.1 == subject).unwrap().0;
    app.select_message(id);
    assert_eq!(app.message_id, Some(id));
    id
}

#[test]
fn maildir_reply_uses_the_verified_recipients_and_only_the_published_text() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let new = register(&profile);
    const FROM: &str = "From: Writer <writer@example.invalid>\r\n";
    let cases = [
        (
            "Directed",
            "Reply-To: Replies <desk@example.invalid>\r\nFrom: Writer <writer@example.invalid>\r\n"
                .into(),
            Some("desk@example.invalid"),
        ),
        (
            "Re: Source",
            FROM.to_owned(),
            Some("writer@example.invalid"),
        ),
        (
            "Original sender",
            "Sender: Posting service\r\n <relay@example.invalid>\r\nMessage-ID: <delegated@id>\r\n".into(),
            Some("relay@example.invalid"),
        ),
        (
            "Empty author",
            "From: \r\n \t\r\nSender: relay@example.invalid\r\nReply-To: desk@example.invalid\r\n".into(),
            Some("desk@example.invalid"),
        ),
        ("Reply desk without author", "Reply-To: desk@example.invalid\r\n".into(), Some("desk@example.invalid")),
        ("List without author", "From:\r\nList-Post: <mailto:list@example.invalid>\r\n".into(), Some("list@example.invalid")),
        ("One group member", format!("{FROM}Reply-To: Desk: desk@example.invalid;\r\n"), Some("desk@example.invalid")),
        ("Two group members", format!("{FROM}Reply-To: Desk: a@example.invalid, b@example.invalid;\r\n"), Some("a@example.invalid, b@example.invalid")),
        ("Empty reply group", format!("{FROM}Reply-To: Desk:;\r\nList-Post: <mailto:list@example.invalid>\r\n"), Some("list@example.invalid")),
        ("No original destination", "List-Post: NO\r\n".into(), None),
        (
            "Author before relay",
            format!("Sender: relay@example.invalid\r\n{FROM}"),
            Some("writer@example.invalid"),
        ),
        (
            "Broken author",
            "From: broken <\r\nSender: relay@example.invalid\r\n".into(),
            None,
        ),
        (
            "Malformed",
            format!("{FROM}Reply-To: not a mailbox\r\n"),
            None,
        ),
        (
            "Duplicate",
            format!("{FROM}Reply-To: one@example.invalid\r\nReply-To: two@example.invalid\r\n"),
            None,
        ),
        (
            "Two targets",
            format!("{FROM}Reply-To: one@example.invalid, two@example.invalid\r\n"),
            Some("one@example.invalid, two@example.invalid"),
        ),
        (
            "Two authors",
            "From: one@example.invalid, two@example.invalid\r\n".into(),
            Some("one@example.invalid, two@example.invalid"),
        ),
        (
            "List",
            format!("{FROM}List-Post: <mailto:list%2Bteam%40example.invalid?subject=Unrelated&bcc=hidden%40example.invalid&body=Other&in-reply-to=%3Cspoof%40uri%3E>\r\nMessage-ID: <original@list>\r\n"),
            Some("list+team@example.invalid"),
        ),
        (
            "List with alternate sites",
            format!("{FROM}List-Post: <https://lists.example.invalid/archive>,\r\n <mailto:group%2Bnews%40example.invalid?subject=Ignore&bcc=private%40example.invalid>, <http://lists.example.invalid/submit> (moderated)\r\nMessage-ID: <original@list>\r\n"),
            Some("group+news@example.invalid"),
        ),
        (
            "Two posting mailboxes",
            format!("{FROM}List-Post: <mailto:a@example.invalid>, <https://lists.example.invalid>, <mailto:b@example.invalid>\r\n"),
            None,
        ),
        (
            "List with direct reply",
            format!("{FROM}List-Post: <mailto:list@example.invalid>\r\nReply-To: direct@example.invalid\r\n"),
            Some("direct@example.invalid"),
        ),
        (
            "Repeated List-Post fields",
            format!("{FROM}List-Post: <mailto:a@example.invalid>\r\nList-Post: <mailto:b@example.invalid>\r\n"),
            Some("a@example.invalid, b@example.invalid"),
        ),
        (
            "Announcements",
            format!("{FROM}List-Post: NO\r\n (posting not allowed on this list)\r\n"),
            Some("writer@example.invalid"),
        ),
    ];
    let mut originals = Vec::new();
    for (i, (subject, routing, _)) in cases.iter().enumerate() {
        let path = new.join(format!("item-{i}"));
        let eml = message(subject, routing, "Only <b>visible</b> text.");
        fs::write(&path, eml.as_bytes()).unwrap();
        originals.push((path, eml));
    }
    refresh(&profile, cases.len(), 0, 0);
    let mut app = App::open(&profile);
    for (subject, _, expected) in cases {
        select(&mut app, subject);
        assert_eq!(app.body_text(), "Only visible text.");
        let key = app.reader_header_key().unwrap();
        if matches!(subject, "Original sender" | "Empty author") {
            let row = &app.messages.iter().find(|row| row.0 == key.id).unwrap().2;
            assert_eq!(row.sender, if subject == "Original sender" { "Posting service" } else { "relay@example.invalid" });
            assert!(app.sender_offer(key).is_none(), "a Sender label is not a From action");
        }
        let offer = app.reply_offer(key);
        assert_eq!(offer.is_some(), expected.is_some(), "{subject}");
        assert!(
            app.drawn_reply() == offer.as_ref(),
            "{subject}: stale command"
        );
        if let Some(address) = expected {
            let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
            assert!(draft.key().is_none() && !draft.is_dirty() && !draft.was_autosaved());
            assert_eq!(draft.fields().to, address);
            assert!(draft.fields().cc.is_empty() && draft.fields().bcc.is_empty());
            assert_eq!(
                draft.fields().subject,
                if subject.starts_with("Re:") {
                    subject.to_string()
                } else {
                    format!("Re: {subject}")
                }
            );
            assert_eq!(draft.fields().body, "\n\n>Only visible text.");
            if subject == "Original sender" {
                assert_eq!(draft.fields().in_reply_to.as_ref().unwrap().message_id(), "<delegated@id>");
            }
            if matches!(subject, "List" | "List with alternate sites") {
                assert_eq!(draft.fields().in_reply_to.as_ref().unwrap().message_id(), "<original@list>");
            }
        }
    }
    for (path, eml) in originals {
        assert_eq!(fs::read(path).unwrap(), eml.as_bytes());
    }
}

#[test]
fn reply_retains_authored_pre_line_breaks_from_the_visible_maildir_message() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let original = register(&profile).join("agenda");
    let wire = message("Agenda", "From: writer@example.invalid\r\n",
        "<span style='white-space:pre-line'>Agenda:   one  \r\n\t two  \n\n  <b>三</b></span>");
    fs::write(&original, wire.as_bytes()).unwrap();
    refresh(&profile, 1, 0, 0);
    let mut app = App::open(&profile);
    select(&mut app, "Agenda");
    assert_eq!(app.body_text(), "Agenda: one\ntwo\n\n三");
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().body, "\n\n>Agenda: one\n>two\n>\n>三");
    assert_eq!(draft.fields().to, "writer@example.invalid");
    assert!(draft.key().is_none());
    assert_eq!(fs::read(original).unwrap(), wire.as_bytes());
}

#[test]
fn imported_fixed_and_flowed_quotes_style_the_same_text_used_for_reply() {
    use mail_reader_document::InlineStyle;
    let fixture = Fixture::new();
    let profile = fixture.path();
    let new = register(&profile);
    let cases = [
        ("Fixed", "", "🙋 a > b\r\n >  昨日\r\n>> 💌\r\nend\r\n> last\r\n> ",
         "🙋 a > b\n >  昨日\n>> 💌\nend\n> last\n> ", " >  昨日\n>> 💌\n"),
        ("Flowed", "; format=flowed; delsp=yes", "🙋 a > b\r\n> 昨 \r\n> 日\r\n>> 💌\r\nend\r\n> last\r\n> ",
         "🙋 a > b\n> 昨日\n>> 💌\nend\n> last\n> ", "> 昨日\n>> 💌\n"),
    ];
    for (subject, format, body, _, _) in cases {
        fs::write(new.join(subject), format!("From: writer@example.invalid\r\nTo: me@example.invalid\r\nSubject: {subject}\r\nContent-Type: text/plain; charset=UTF-8{format}\r\nContent-Transfer-Encoding: 8bit\r\n\r\n{body}")).unwrap();
    }
    refresh(&profile, 2, 0, 0);
    let mut app = App::open(&profile);
    for (subject, _, _, visible, first_quote) in cases {
        select(&mut app, subject);
        assert_eq!(app.body_text(), visible);
        let quoted: Vec<_> = app.reader.runs().filter_map(|(line, style)|
            style.contains(InlineStyle::QUOTE).then_some(line)).collect();
        assert_eq!(quoted, [first_quote, "> last\n"]);
        let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
        assert_eq!(draft.fields().body, format!("\n\n>{}", visible.replace('\n', "\n>")));
        assert!(draft.key().is_none());
    }
}

#[test]
fn replying_to_a_digest_uses_the_outer_sender_and_cover_not_an_inner_letter() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let file = register(&profile).join("digest");
    let raw = concat!("From: editor@example.invalid\r\nSubject: Daily digest\r\n",
        "Content-Type: multipart/digest; boundary=d\r\n\r\n",
        "--d\r\n\r\nFrom: member@example.invalid\r\nReply-To: inner@example.invalid\r\n",
        "Subject: Member letter\r\n\r\nNested body.\r\n",
        "--d\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n",
        "Résumé of today's mail.\r\n--d--\r\n");
    fs::write(&file, raw.as_bytes()).unwrap();
    refresh(&profile, 1, 0, 0);
    let mut app = App::open(&profile);
    select(&mut app, "Daily digest");
    assert_eq!(app.body_text(), "Résumé of today's mail.");
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().to, "editor@example.invalid");
    assert_eq!(draft.fields().body, "\n\n>Résumé of today's mail.");
    assert!(draft.key().is_none());
    assert_eq!(fs::read(file).unwrap(), raw.as_bytes());
}

#[test]
fn fixed_and_flowed_literal_links_use_the_current_reader_and_unsaved_compose_route() {
    use crate::reader_link_copy::ReaderLinkAction;
    let fixture = Fixture::new();
    let profile = fixture.path();
    let new = register(&profile);
    let address = "mailto:desk%2B1@example.invalid?subject=Local%20note";
    let url = "https://example.invalid/check?q=42";
    let fixed = format!("é💌 <{address}>\r\n> Visit {url}.");
    let flowed = format!("é💌 <{address}>\r\n> Visit https://example.invalid/che \r\n> ck?q=42.");
    for (subject, format, body) in [("Fixed links", "", &fixed), ("Flowed links", "; format=flowed; delsp=yes", &flowed)] {
        fs::write(new.join(subject), format!("From: writer@example.invalid\r\nSubject: {subject}\r\nContent-Type: text/plain; charset=utf-8{format}\r\nContent-Transfer-Encoding: 8bit\r\n\r\n{body}")).unwrap();
    }
    refresh(&profile, 2, 0, 0);
    let mut app = App::open(&profile);
    let mut previous = None;
    for subject in ["Fixed links", "Flowed links", "Fixed links"] {
        select(&mut app, subject);
        assert_eq!(app.body_text(), fixed.replace("\r\n", "\n"));
        use mail_reader_document::InlineStyle;
        let ink: Vec<_> = app.reader.runs().filter(|(_, s)| s.contains(InlineStyle::UNDERLINE)).collect();
        assert_eq!(ink, [(address, InlineStyle::UNDERLINE), (url, InlineStyle::QUOTE | InlineStyle::UNDERLINE)]);
        if let Some(old) = previous.take() {
            assert!(app.reader_link_action(&old).is_none());
            assert!(app.link_to_copy(&old).is_none());
        }
        let mail = app.offer_reader_link_at(app.body_text().find(address).unwrap()).unwrap();
        assert_eq!(app.link_to_copy(&mail).as_deref(), Some("desk+1@example.invalid"));
        let Some(ReaderLinkAction::Compose(draft)) = app.reader_link_action(&mail) else { panic!("expected local draft") };
        assert_eq!(draft.fields().to, "desk+1@example.invalid");
        assert_eq!(draft.fields().subject, "Local note");
        assert!(draft.key().is_none() && !draft.is_dirty());
        let web = app.offer_link_copy(1).unwrap();
        assert_eq!(app.link_to_copy(&web).as_deref(), Some(url));
        assert!(matches!(app.reader_link_action(&web), Some(ReaderLinkAction::Web(ref uri)) if uri == url));
        assert!(app.offer_reader_link_at(app.body_text().len()-1).is_none(), "period is not actionable");
        previous = Some(mail);
    }
}

#[test]
fn localized_imported_subject_reaches_reader_and_unsent_reply() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let original = register(&profile).join("localized");
    let wire = message("=?utf-8*de?Q?=C3?=\r\n\t=?UTF-8*de?Q?=9Cberblick?=",
        "From: Writer <writer@example.invalid>\r\n", "Body.");
    fs::write(&original, wire.as_bytes()).unwrap();
    refresh(&profile, 1, 0, 0);
    let mut app = App::open(&profile);
    select(&mut app, "Überblick");
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().subject, "Re: Überblick");
    assert_eq!(draft.fields().to, "writer@example.invalid");
    assert!(draft.key().is_none() && !draft.is_dirty());
    assert_eq!(fs::read(original).unwrap(), wire.as_bytes());
}

#[test]
fn maildir_reply_revalidates_after_same_key_replacement_and_removal() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let source = register(&profile).join("retained-key");
    let old = message("Notice", "From: initial@example.invalid\r\n", "Original.");
    fs::write(&source, old.as_bytes()).unwrap();
    refresh(&profile, 1, 0, 0);
    let mut app = App::open(&profile);
    let id = select(&mut app, "Notice");
    let key = app.reader_header_key().unwrap();
    let offer = app.reply_offer(key).unwrap();
    assert_eq!(
        app.reply_draft(&offer).unwrap().fields().to,
        "initial@example.invalid"
    );
    assert_eq!(fs::read(&source).unwrap(), old.as_bytes());

    // The local row ID and source key do not change; the sync replaces content.
    // Change size as well as bytes, independent of filesystem timestamp resolution.
    let new = message(
        "Notice",
        "From: replacement@example.invalid\r\n",
        "New publication.",
    );
    fs::write(&source, new.as_bytes()).unwrap();
    refresh(&profile, 0, 1, 0);
    assert!(app.reply_offer(key).is_none() && app.reply_draft(&offer).is_none());
    app.reload();
    assert_eq!(select(&mut app, "Notice"), id);
    assert!(app.reply_draft(&offer).is_none());
    let key = app.reader_header_key().unwrap();
    let current = app.reply_offer(key).unwrap();
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().to, "replacement@example.invalid");
    // Address-only mirrors must not fabricate a parent when a local row is reused.
    assert!(draft.fields().in_reply_to.is_none());
    assert_eq!(draft.fields().body, "\n\n>New publication.");
    assert!(draft.key().is_none() && !draft.is_dirty());
    assert_eq!(fs::read(&source).unwrap(), new.as_bytes());
    fs::remove_file(&source).unwrap();
    refresh(&profile, 0, 0, 1);
    assert!(app.reply_offer(key).is_none() && app.reply_draft(&current).is_none());
    app.reload();
    assert!(app.messages.is_empty() && app.drawn_reply().is_none());
}

#[test]
fn maildir_reply_uses_only_the_thread_published_with_the_displayed_message() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let path = register(&profile).join("same-file");
    let before = message("A", "From: reply@example.invalid\r\nMessage-ID: <first@id>\r\nReferences: <root@id>\r\n", "One");
    let after = message("A", "From: reply@example.invalid\r\nMessage-ID: <second@id>\r\nReferences: <new@id>\r\n", "Replacement");
    fs::write(&path,&before).unwrap();
    refresh(&profile,1,0,0);
    let mut app = App::open(&profile);
    let id = select(&mut app,"A");
    let original = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    fs::write(&path,&after).unwrap(); // Changed source, but not yet published.
    let draft = app.reply_draft(&original).unwrap();
    assert_eq!(draft.fields().in_reply_to.as_ref().unwrap().references().as_deref(),Some("<root@id> <first@id>"));
    refresh(&profile,0,1,0);
    assert!(app.reply_draft(&original).is_none());
    app.reload();
    assert_eq!(select(&mut app,"A"),id);
    let updated = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(updated.fields().in_reply_to.as_ref().unwrap().references().as_deref(),Some("<new@id> <second@id>"));
    fs::write(&path,message("A","From: reply@example.invalid\r\n","No original id.")).unwrap();
    refresh(&profile,0,1,0);
    app.reload(); assert_eq!(select(&mut app,"A"),id);
    assert!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().in_reply_to.is_none());
}

#[test]
fn maildir_reply_list_survives_reopen_but_not_source_replacement() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let file = register(&profile).join("letter");
    let raw = message("Route", concat!("From: sender@example.invalid\r\n",
        "Reply-To: Desk: \"Local, Desk\" <\"a,b\"@example.invalid>,\r\n",
        " repeat@example.invalid, repeat@example.invalid;\r\nMessage-ID: <first@id>\r\n"), "First.");
    fs::write(&file, raw).unwrap();
    refresh(&profile, 1, 0, 0);
    fs::remove_file(&file).unwrap(); // A reply must not need a live Maildir.
    let mut app = App::open(&profile);
    let id = select(&mut app, "Route");
    let before = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    let fields = app.reply_draft(&before).unwrap();
    assert_eq!(fields.fields().to, r#""a,b"@example.invalid, repeat@example.invalid, repeat@example.invalid"#);
    assert!(fields.fields().cc.is_empty() && fields.fields().bcc.is_empty());
    assert_eq!(fields.fields().in_reply_to.as_ref().unwrap().message_id(), "<first@id>");
    fs::write(&file, message("Route", "From: replacement@example.invalid\r\n", "Second.")).unwrap();
    refresh(&profile, 0, 1, 0);
    assert!(app.reply_draft(&before).is_none());
    app.reload();
    assert_eq!(select(&mut app, "Route"), id);
    let replacement = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(replacement.fields().to, "replacement@example.invalid");
    assert!(replacement.fields().in_reply_to.is_none());
}

#[test]
fn v13_refresh_never_reinterprets_a_legacy_string_as_multiple_recipients() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let dir = register(&profile);
    fs::write(dir.join("old"), message("Old", "From: author@example.invalid\r\n", "Old.")).unwrap();
    refresh(&profile, 1, 0, 0);
    fixture.exec(c"BEGIN; ALTER TABLE maildir_reply DROP COLUMN recipient_count;
        UPDATE maildir_reply SET address='a@example.invalid, b@example.invalid'; PRAGMA user_version=13; COMMIT");
    let mut app = App::open(&profile);
    let id = select(&mut app, "Old");
    assert!(app.drawn_reply().is_none());
    let directed = message("New", "Reply-To: a@example.invalid, b@example.invalid\r\n", "New.");
    fs::write(dir.join("new"), directed).unwrap();
    refresh(&profile, 1, 0, 0);
    app.reload();
    assert_eq!(select(&mut app, "Old"), id);
    assert!(app.drawn_reply().is_none());
    select(&mut app, "New");
    let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    assert_eq!(app.reply_draft(&offer).unwrap().fields().to, "a@example.invalid, b@example.invalid");
    fixture.exec(c"UPDATE maildir_reply SET recipient_count=3 WHERE recipient_count=2");
    assert!(app.reply_draft(&offer).is_none());
    app.reload();
    select(&mut app, "New");
    assert!(app.drawn_reply().is_none());
}

#[test]
fn v7_unchanged_reply_does_not_gain_thread_authority_by_upgrading() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let dir = register(&profile);
    let wire = message("Old","From: old@example.invalid\r\nMessage-ID: <present@file>\r\n","Historical");
    fs::write(dir.join("old"),&wire).unwrap();
    refresh(&profile,1,0,0);
    // Reproduce an actual old row: the original header was not saved with it.
    fixture.exec(crate::tests::pre_forward_maildir!("BEGIN;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; ALTER TABLE maildir_reply DROP COLUMN thread; PRAGMA user_version=7; COMMIT"));
    sync::run_automatic(&profile).unwrap();
    {
        let old = crate::sync::sqlite::Db::open_readonly(&profile).unwrap();
        assert!(old.prepare(c"SELECT thread FROM maildir_reply").is_err());
    }
    let mut app = App::open(&profile); let id = select(&mut app,"Old");
    assert!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().in_reply_to.is_none());
    let new = message("New","From: new@example.invalid\r\nMessage-ID: <published@id>\r\n","Brand new");
    fs::write(dir.join("newer"),&new).unwrap();
    refresh(&profile,1,0,0);
    app.reload();
    assert_eq!(select(&mut app,"Old"),id);
    assert!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().in_reply_to.is_none());
    select(&mut app,"New");
    assert_eq!(app.reply_draft(app.drawn_reply().unwrap()).unwrap().fields().in_reply_to.as_ref().unwrap().references().as_deref(),Some("<published@id>"));
    assert_eq!(fs::read(dir.join("old")).unwrap(),wire.as_bytes());
}

#[test]
fn incompatible_v7_mirror_is_not_adopted_based_only_on_its_version() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let dir = register(&profile);
    let raw = message("Original","From: original@example.invalid\r\n","Unchanged");
    fs::write(dir.join("mail"),&raw).unwrap();
    refresh(&profile,1,0,0);
    // A retained private desktop build used the same version number, but
    // owned a CID quota and a different repair table. Never drop those settings.
    fixture.exec(crate::tests::pre_forward_maildir!("BEGIN;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; ALTER TABLE maildir_reply DROP COLUMN thread; DROP TABLE maildir_repair;
        CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot IN (1,2)),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor));
        CREATE TABLE maildir_cid_settings(slot INTEGER PRIMARY KEY CHECK(slot=1),limit_bytes INTEGER NOT NULL CHECK(limit_bytes IN (0,1048576,4194304,16777216,33554432)),revision INTEGER NOT NULL CHECK(revision>=0));
        INSERT INTO maildir_cid_settings VALUES(1,1048576,3); PRAGMA user_version=7; COMMIT"));
    let previous = fs::read(&profile).unwrap();
    assert!(sync::run_pending(&profile).is_err());
    assert!(sync::run_automatic(&profile).is_err());
    assert_eq!(fs::read(&profile).unwrap(),previous);
    assert_eq!(fs::read(dir.join("mail")).unwrap(),raw.as_bytes());
}

#[test]
fn unrelated_route_table_on_a_mirror_is_not_reply_authority() {
    let f = Fixture::new();
    let profile = f.path();
    let new = register(&profile);
    fs::write(new.join("notice"), message("Notice", "From: writer@example.invalid\r\n", "A note.")).unwrap();
    refresh(&profile, 1, 0, 0);
    f.exec(c"DROP TABLE maildir_reply; CREATE TABLE maildir_reply(id INTEGER,address TEXT);
        INSERT INTO maildir_reply SELECT id,'other@example.invalid' FROM maildir_messages");
    let mut app = App::open(&profile);
    select(&mut app, "Notice");
    assert!(app.drawn_reply().is_none());
    assert!(app.reply_offer(app.reader_header_key().unwrap()).is_none());
}

#[test]
fn offline_reply_uses_the_registered_complete_from_group_not_its_mtime_or_reply_route() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let new = register(&profile);
    fs::write(new.join("attribution"), concat!(
        "From: \"wrong@example.invalid\" <real@example.invalid>, Second <b@example.invalid>\r\n",
        "Reply-To: route@example.invalid\r\nBcc: hidden@example.invalid\r\n",
        "Date: Thu, 1 Jan 1970 00:00:00 +0000\r\nSubject: Offline authors\r\n\r\nLine"
    )).unwrap();
    refresh(&profile, 1, 0, 0);
    fs::remove_file(new.join("attribution")).unwrap(); // Only the published mirror remains.
    let mut app = App::open(&profile);
    select(&mut app, "Offline authors");
    let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |authors, sent_ms| {
        assert_eq!(sent_ms, Some(0));
        // Details suppresses a spoofed email-looking personal, not its real mailbox.
        assert_eq!(authors, "real@example.invalid, Second <b@example.invalid>");
        Some(format!("{authors} wrote:"))
    }).unwrap();
    assert_eq!(edit.fields().to, "route@example.invalid");
    assert_eq!(edit.fields().body, "\n\nreal@example.invalid, Second <b@example.invalid> wrote:\n>Line");

    fixture.exec(c"UPDATE maildir_reply SET sent_ms='0 invalid'");
    app.reload();
    select(&mut app, "Offline authors");
    let undated = app.reply_draft_with(app.drawn_reply().unwrap(), |_, ms| {
        assert_eq!(ms, None); // SQLite coercion must not turn damaged text into the epoch.
        Some("Undated".into())
    }).unwrap();
    assert_eq!(undated.fields().body, "\n\nUndated\n>Line");

    fixture.exec(c"DELETE FROM mail_authors WHERE position=0"); // No partial group or later-author promotion.
    app.reload();
    select(&mut app, "Offline authors");
    let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |_,_| panic!("non-contiguous author list")).unwrap();
    assert_eq!(edit.fields().body, "\n\n>Line");
}

#[test]
fn only_same_publication_original_date_is_quoted_across_flags_and_replacements() {
    let f = Fixture::new();
    let profile = f.path();
    let new = register(&profile);
    let first = new.join("letter");
    let write = |path: &Path, date: &str, body: &str| fs::write(path, format!(
        "Subject: Notice\r\nFrom: Sender <s@example.invalid>\r\n{date}\r\n{body}")).unwrap();
    let expect = |app: &mut App, ms, body: &str| {
        select(app, "Notice");
        let mut called = false;
        let draft = app.reply_draft_with(app.drawn_reply().unwrap(), |author, date| {
            called = true;
            assert_eq!((author, date), ("Sender <s@example.invalid>", ms));
            Some("Attribution".into())
        }).unwrap();
        assert!(called);
        assert_eq!(draft.fields().body, format!("\n\nAttribution\n>{body}"));
    };
    write(&first, "Date: Fri, 2 Jan 1970 02:00:00 +0200\r\n", "One");
    refresh(&profile, 1, 0, 0);
    let mut app = App::open(&profile);
    expect(&mut app, Some(86_400_000), "One");
    let old = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    let moved = new.with_file_name("cur").join("letter!2,S");
    fs::rename(first, &moved).unwrap();
    refresh(&profile, 0, 1, 0);
    assert!(app.reply_draft_with(&old, |_,_| panic!("stale flag revision")).is_none());
    app.reload();
    expect(&mut app, Some(86_400_000), "One");
    for (date, body, ms) in [
        ("Date: Fri, 2 Jan 1970 00:00:00 +0100\r\n", "Changed.", Some(82_800_000)),
        ("Date: Thu, 1 Jan 1970 00:00:00 GMT\r\nDate: Thu, 1 Jan 1970 00:00:00 GMT\r\n", "Duplicate", None),
        ("Date: this was not a sent instant\r\n", "Malformed", None),
        ("", "Absent", None),
    ] {
        let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
        write(&moved, date, body);
        refresh(&profile, 0, 1, 0);
        assert!(app.reply_draft_with(&offer, |_,_| panic!("stale message revision")).is_none());
        app.reload();
        expect(&mut app, ms, body);
    }
}

#[test]
fn a_v10_first_scan_can_publish_and_refresh_but_never_invents_original_dates() {
    let f = Fixture::new();
    let profile = f.path();
    let new = register(&profile);
    f.exec(crate::tests::pre_forward_maildir!("", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; PRAGMA user_version=10"));
    let first = App::open(&profile).first_scan_target().unwrap();
    let path = new.join("old");
    for (i, body) in ["First", "Replacement"].into_iter().enumerate() {
        fs::write(&path, format!("From: sender@example.invalid\r\nSubject: Old\r\nDate: Thu, 1 Jan 1970 00:00:00 GMT\r\nMessage-ID: <v10@id>\r\n\r\n{body}")).unwrap();
        if i == 0 {
            assert_eq!(sync::retry_first_maildir_scan(&profile, &first).unwrap(), sync::Outcome::Synced {added:1, updated:0, removed:0});
        } else { refresh(&profile, 0, 1, 0); }
        let mut app = App::open(&profile);
        assert!(!app.maildir_first_scan_pending());
        select(&mut app, "Old");
        let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |authors, ms| {
            assert_eq!((authors, ms), ("sender@example.invalid", None));
            Some("Old attribution".into())
        }).unwrap();
        assert_eq!(edit.fields().body, format!("\n\nOld attribution\n>{body}"));
        assert!(edit.fields().in_reply_to.is_some());
    }
    let db = sync::sqlite::Db::open_readonly(&profile).unwrap();
    let version = db.prepare(c"PRAGMA user_version").unwrap();
    assert!(version.row().unwrap());
    assert_eq!(version.integer(0), 10);
    assert!(db.prepare(c"SELECT sent_ms FROM maildir_reply").is_err());
}

#[test]
fn a_historical_same_stamp_body_recovery_cannot_claim_either_files_sent_date() {
    let f = Fixture::new();
    let profile = f.path();
    let file = register(&profile).join("letter");
    let raw = |day, body| format!("From: Sender <s@example.invalid>\r\nSubject: Recovered\r\nDate: {day} Jan 1970 00:00:00 GMT\r\n\r\n{body}");
    fs::write(&file, raw(2, "First")).unwrap();
    refresh(&profile, 1, 0, 0);
    let modified = fs::metadata(&file).unwrap().modified().unwrap();
    f.exec(c"DELETE FROM maildir_bodies");
    let mut app = App::open(&profile);
    select(&mut app, "Recovered");
    let target = app.manual_refresh_target().unwrap();
    fs::write(&file, raw(3, "Other")).unwrap();
    fs::OpenOptions::new().write(true).open(&file).unwrap().set_modified(modified).unwrap();
    assert_eq!(sync::run_pending_selected(&profile, Some(&target)).unwrap(),
        sync::Outcome::Synced { added:0, updated:1, removed:0 });
    app.reload();
    select(&mut app, "Recovered");
    let edit = app.reply_draft_with(app.drawn_reply().unwrap(), |author, ms| {
        assert_eq!((author, ms), ("Sender <s@example.invalid>", None));
        Some("Undated".into())
    }).unwrap();
    assert_eq!(edit.fields().body, "\n\nUndated\n>Other");
}
