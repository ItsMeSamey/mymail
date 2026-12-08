use super::*;
use crate::tests::Fixture;

const FROM: &str = r#""West,  desk"@example.invalid"#;

fn populate(f: &Fixture) {
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET sender_list='\"West,  desk\"@example.invalid;'||char(1)||'Sender,'||char(1)||'second@example.invalid';
        UPDATE message_parts SET header=CAST('From: Sender <\"West,  desk\"@example.invalid>, second@example.invalid'||char(13,10)||
            'Reply-To: replies@example.invalid'||char(13,10)||'Cc: cc@example.invalid'||char(13,10)||
            'Message-ID: <thread@example.invalid>'||char(13,10) AS BLOB)");
}

#[test]
fn selected_first_from_opens_an_unrelated_unsaved_draft_not_a_reply() {
    let f = Fixture::new();
    populate(&f);
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    let address = app.sender_address(key).unwrap();
    assert_eq!(address, FROM);
    let draft = app.sender_draft(key, address).unwrap();
    assert_eq!(draft.fields(), &DraftFields { to: FROM.into(), ..Default::default() });
    assert!(draft.key().is_none() && !draft.is_dirty());
    let reply = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(reply.fields().to, "replies@example.invalid");
    assert!(reply.fields().in_reply_to.is_some() && !reply.fields().body.is_empty());
    for other in ["Sender", "replies@example.invalid", "second@example.invalid", "cc@example.invalid",
        r#""West, desk"@example.invalid"#, r#""West,  desk"@EXAMPLE.INVALID"#] {
        assert!(app.sender_draft(key, other).is_none(), "{other}");
    }

    app.select_folder(2);
    assert!(app.sender_address(key).is_none() && app.sender_draft(key, FROM).is_none());
    app.select_folder(1);
    app.select_message(10);
    let next = app.reader_header_key().unwrap();
    assert_ne!(next, key);
    assert!(app.sender_draft(key, FROM).is_none() && app.sender_draft(next, FROM).is_some());
    f.exec(c"UPDATE messages SET subject='Changed revision' WHERE id=10");
    assert_eq!(app.sender_address(next), Some(FROM)); // drawn hint, no store query
    assert!(app.sender_draft(next, FROM).is_none());
}

#[test]
fn original_from_takes_priority_over_the_packed_hint_even_when_absent_or_invalid() {
    let f = Fixture::new();
    populate(&f);
    f.exec(c"UPDATE messages SET sender_list='packed@example.invalid' WHERE id=10");
    let open = || { let mut app = App::open(&f.path()); app.select_message(10); app };
    let app = open();
    let key = app.reader_header_key().unwrap();
    assert_eq!(app.sender_address(key), Some("packed@example.invalid"));
    assert!(app.sender_draft(key, "packed@example.invalid").is_none());
    let original = app.reader_details(key).unwrap();
    assert!(app.sender_draft(key, &original.groups[0][0].address).is_some());
    drop(app);
    for change in [
        c"UPDATE message_parts SET header=CAST('Reply-To: replies@example.invalid'||char(13,10) AS BLOB)",
        c"UPDATE message_parts SET header=CAST('From: invalid <broken>, second@example.invalid'||char(13,10) AS BLOB)",
    ] {
        f.exec(change);
        let app = open();
        let key = app.reader_header_key().unwrap();
        for address in ["packed@example.invalid", "replies@example.invalid", "second@example.invalid", ""] {
            assert!(app.sender_draft(key, address).is_none());
        }
    }
}

#[test]
fn address_like_display_text_is_not_a_compose_offer() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages RENAME TO source_rows;
        ALTER TABLE source_rows ADD COLUMN sender_list TEXT;
        UPDATE source_rows SET sender_list='passive@example.invalid';
        CREATE VIEW messages AS SELECT * FROM source_rows");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    assert_eq!(app.messages[0].2.sender, "passive@example.invalid");
    assert!(app.sender_address(key).is_none() && app.sender_draft(key, "passive@example.invalid").is_none());
}

#[cfg(unix)] // Replace a live database with another one at the same path.
#[test]
fn replacement_with_identical_ids_and_author_invalidates_the_selected_sender() {
    let f = Fixture::new();
    let replacement = Fixture::new();
    populate(&f);
    populate(&replacement);
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    assert!(app.sender_draft(key, FROM).is_some());
    std::fs::rename(replacement.path(), f.path()).unwrap();
    assert_eq!(app.sender_address(key), Some(FROM));
    assert!(app.sender_draft(key, FROM).is_none());
    app.reload();
    app.select_message(10);
    assert!(app.sender_draft(app.reader_header_key().unwrap(), FROM).is_some());
    assert!(app.sender_draft(key, FROM).is_none());
}
