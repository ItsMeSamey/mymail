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
fn replying_to_groups_flattens_only_the_explicit_recipients_in_order() {
    let f = Fixture::new();
    populate(&f);
    f.exec(c"UPDATE message_parts SET header=CAST('From: writer@example.invalid'||char(13,10)||
        'Reply-To: Nobody:;, Team: \"West, desk\" <west@example.invalid>,'||char(13,10)||
        ' east@example.invalid;, west@example.invalid'||char(13,10)||
        'To: inbox@example.invalid'||char(13,10)||'Bcc: private@example.invalid'||char(13,10)||
        'List-Post: <mailto:list@example.invalid>'||char(13,10)||
        'Message-ID: <thread@example.invalid>'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    let fields = draft.fields();
    assert_eq!(fields.to, "west@example.invalid, east@example.invalid, west@example.invalid");
    assert!(fields.cc.is_empty() && fields.bcc.is_empty());
    assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<thread@example.invalid>");
}

#[test]
fn direct_reply_keeps_all_original_authors_without_becoming_reply_all() {
    let f = Fixture::new();
    populate(&f);
    // The Inbox's packed sender hint is not the authoritative From list.
    f.exec(c"UPDATE message_parts SET header=CAST('From: \"Desk, West\" <west@example.invalid>,'||char(13,10)||
        ' east@example.invalid, west@example.invalid'||char(13,10)||
        'Sender: announcer@example.invalid'||char(13,10)||'List-Post: NO'||char(13,10)||
        'To: inbox@example.invalid'||char(13,10)||'Cc: other@example.invalid'||char(13,10)||
        'Message-ID: <multi@original>'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().to, "west@example.invalid, east@example.invalid, west@example.invalid");
    assert!(draft.fields().cc.is_empty() && draft.fields().bcc.is_empty());
    assert_eq!(draft.fields().in_reply_to.as_ref().unwrap().message_id(), "<multi@original>");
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
    let fake = SenderOffer { address: "passive@example.invalid", name: None };
    assert!(app.sender_copy(key, fake, SenderCopy::Address).is_none());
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
    let offered = SenderOffer { address: FROM, name: Some("Sender") };
    assert_eq!(app.sender_copy(key, offered, SenderCopy::Address).as_deref(), Some(FROM));
    std::fs::rename(replacement.path(), f.path()).unwrap();
    assert_eq!(app.sender_address(key), Some(FROM));
    assert!(app.sender_draft(key, FROM).is_none());
    assert!(app.sender_copy(key, offered, SenderCopy::Address).is_none());
    app.reload();
    app.select_message(10);
    assert!(app.sender_draft(app.reader_header_key().unwrap(), FROM).is_some());
    assert!(app.sender_draft(key, FROM).is_none());
}

#[test]
fn copy_uses_the_first_typed_from_and_never_another_participant_with_the_same_mailbox() {
    let f = Fixture::new();
    populate(&f);
    f.exec(c"UPDATE messages SET sender_list='\"West,  desk\"@example.invalid;'||char(1)||'Téa, North,'||char(1)||
            '\"West,  desk\"@example.invalid;'||char(1)||'Other';
        UPDATE message_parts SET header=CAST('From: =?utf-8?Q?T=C3=A9a=2C_North?= <\"West,  desk\"@example.invalid>, Other <\"West,  desk\"@example.invalid>'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    let offered = SenderOffer { address: FROM, name: Some("Téa, North") };
    assert_eq!(app.sender_offer(key), Some(offered));
    assert_eq!(app.sender_copy(key, offered, SenderCopy::Address).as_deref(), Some(FROM));
    assert_eq!(app.sender_copy(key, offered, SenderCopy::NameAndAddress).as_deref(),
        Some(r#""Téa, North" <"West,  desk"@example.invalid>"#));
    let other = SenderOffer { name: Some("Other"), ..offered };
    assert!(app.sender_copy(key, other, SenderCopy::NameAndAddress).is_none());
    let again = app.begin_reader(10).unwrap();
    assert_ne!(key, again);
    assert!(app.sender_copy(key, offered, SenderCopy::Address).is_none());
    f.exec(c"UPDATE messages SET deleted=1 WHERE id=10");
    assert!(app.sender_copy(again, offered, SenderCopy::NameAndAddress).is_none());
}

#[test]
fn clipboard_trims_a_verified_personal_without_changing_the_quote_or_mailbox() {
    let f = Fixture::new();
    populate(&f);
    f.exec(c"UPDATE messages SET sender_list='a@example.invalid;'||char(1)||'  A.B  ';
        UPDATE message_parts SET header=CAST('From: \"  A.B  \" <a@example.invalid>'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    let envelope = app.reader_details(key).unwrap();
    let first = envelope.groups.into_iter().next().unwrap().into_iter().next().unwrap();
    let offer = SenderOffer::new(&first.address, &first.name).unwrap();
    assert_eq!(offer.name, Some("  A.B  "));
    assert_eq!(app.sender_copy(key, offer, SenderCopy::NameAndAddress).as_deref(), Some("\"A.B\" <a@example.invalid>"));
    assert_eq!(first.quote_address(), "\"  A.B  \" <a@example.invalid>");
}

#[test]
fn compact_address_fallback_is_not_a_personal_name() {
    let f = Fixture::new();
    populate(&f);
    f.exec(c"UPDATE messages SET sender_list='owner@example.invalid';
        UPDATE message_parts SET header=CAST('From: owner@example.invalid'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let key = app.reader_header_key().unwrap();
    let offer = app.sender_offer(key).unwrap();
    assert_eq!(offer.name, None);
    assert_eq!(app.sender_copy(key, offer, SenderCopy::Address).as_deref(), Some(offer.address));
    assert!(app.sender_copy(key, offer, SenderCopy::NameAndAddress).is_none());
    assert!(app.sender_copy(key, SenderOffer { name: Some("From"), ..offer }, SenderCopy::NameAndAddress).is_none());
}

#[test]
fn name_copy_follows_address_to_string_not_mime_header_encoding() {
    for (name, text) in [
        ("Desk Agents! #1", "Desk Agents! #1 <a@b>"),
        ("Team.Name", r#""Team.Name" <a@b>"#),
        ("隊 列", r#""隊 列" <a@b>"#),
        (r#""already quoted""#, r#""already quoted" <a@b>"#),
        (r#"A "B", C\D"#, r#""A "B", C\D" <a@b>"#),
        ("\"", "\"\"\" <a@b>"),
        ("  ", "a@b"),
        (" A.B ", "\" A.B \" <a@b>"),
        ("\u{1c}\u{1f}\u{a0}", "a@b"),
        ("\u{85}", "\u{85} <a@b>"),
        ("A\u{202f}B", "A\u{202f}B <a@b>"),
        ("A\u{1f}B", "\"A\u{1f}B\" <a@b>"),
        ("\"A\tB\"", "\"A\tB\" <a@b>"),
    ] {
        let participant = Participant { name: name.into(), address: "a@b".into() };
        let mut header = String::from("From: ");
        participant.append_quote_address(&mut header);
        assert_eq!(&header[6..], text);
        assert_eq!(participant.quote_address(), text);
    }
    for end in ['\r', '\n', '\x0b', '\x0c', '\u{85}', '\u{2028}', '\u{2029}'] {
        let personal = format!("\"A{end}B\"");
        assert_eq!(name_and_address(&personal, "a@b".into()), format!("\"{personal}\" <a@b>"));
    }
}
