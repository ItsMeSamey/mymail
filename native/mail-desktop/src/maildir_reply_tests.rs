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
fn maildir_reply_uses_one_verified_recipient_and_only_the_published_text() {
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
            None,
        ),
        (
            "Two authors",
            "From: one@example.invalid, two@example.invalid\r\n".into(),
            None,
        ),
        (
            "List",
            format!("{FROM}List-Post: <mailto:list@example.invalid>\r\n"),
            None,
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
        let offer = app.reply_offer(app.reader_header_key().unwrap());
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
            assert_eq!(draft.fields().body, "\n\n> Only visible text.");
        }
    }
    for (path, eml) in originals {
        assert_eq!(fs::read(path).unwrap(), eml.as_bytes());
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
    assert_eq!(draft.fields().body, "\n\n> New publication.");
    assert!(draft.key().is_none() && !draft.is_dirty());
    assert_eq!(fs::read(&source).unwrap(), new.as_bytes());
    fs::remove_file(&source).unwrap();
    refresh(&profile, 0, 0, 1);
    assert!(app.reply_offer(key).is_none() && app.reply_draft(&current).is_none());
    app.reload();
    assert!(app.messages.is_empty() && app.drawn_reply().is_none());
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
