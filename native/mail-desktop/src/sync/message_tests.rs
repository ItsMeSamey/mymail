use super::{parse, parse_complete, parse_historical, parse_maildir};

#[test]
fn sender_only_rows_have_a_passive_label_not_a_from_identity() {
    for (header, expected) in [
        ("Sender: Relay <r@example.invalid>", Some("Relay")),
        ("From: \t\r\nSender: =?UTF-8?Q?Post=C3=A9?=\r\n <r@example.invalid>", Some("Posté")),
        ("sEnDeR: \"other@example.invalid\" <r@example.invalid>", Some("r@example.invalid")),
        ("Sender: a@example.invalid, b@example.invalid", None),
        ("Sender: a@example.invalid\r\nSender: b@example.invalid", None),
        ("From: \r\nFrom: \r\nSender: r@example.invalid", None),
        ("From: bad\x01\r\nSender: r@example.invalid", None),
        ("Sender: group: r@example.invalid;", None),
        ("To: r@example.invalid", None),
    ] {
        let raw = format!("{header}\r\n\r\nBody");
        for row in [parse(raw.as_bytes()), parse_complete(raw.as_bytes()), parse_maildir(raw.as_bytes()).0] {
            assert_eq!(row.sender.as_deref(), expected, "{header}");
            assert!(row.authors.is_empty(), "{header}");
        }
        assert!(parse_historical(raw.as_bytes()).sender.is_none(), "{header}");
    }
    let from = parse(b"Sender: Relay <r@example.invalid>\r\nFrom: A <a@example.invalid>\r\n\r\nBody");
    assert_eq!(from.authors[0].address, "a@example.invalid");
    assert!(parse(b"Sender: Relay <r@example.invalid>\r\n").sender.is_none());
}

#[test]
fn complete_sources_use_the_same_envelope_and_body_without_inferring_from_prefixes() {
    let raw = b"Subject: Project\r\nFrom: Desk <desk@example.invalid>\r\nContent-Type: multipart/mixed;boundary=m\r\n\r\n\
        --m\r\nContent-Type: text/plain\r\n\r\nBrief\r\n--m\r\nContent-Type: application/pdf\r\n\r\nfile\r\n--m\r\nContent-Type: image/png\r\n\r\nother\r\n--m--\r\n";
    assert_eq!(mail_backend::mime_structure::Root::complete(raw).unwrap().attachment_count, Some(2));
    // Both mirror formats publish a boolean; two attachments still set the same Inbox flag.
    let (maildir, images) = super::parse_maildir(raw);
    let complete = super::parse_complete(raw);
    let prefix = parse(raw);
    assert!(images.is_empty());
    for parsed in [&maildir, &complete, &prefix] {
        assert_eq!(parsed.subject, "Project");
        assert_eq!(parsed.sender.as_deref(), Some("Desk <desk@example.invalid>"));
        assert_eq!(parsed.text.as_deref(), Some("Brief"));
    }
    assert_eq!((maildir.attachment_presence, complete.attachment_presence, prefix.attachment_presence),
        (Some(true), Some(true), None));
}

#[test]
fn defaults_an_untyped_message_to_plain_text() {
    let message = parse(b"Subject: A short message\r\n\r\nMeet at noon.");
    assert_eq!(message.subject, "A short message");
    assert_eq!(message.text.as_deref(), Some("Meet at noon."));
    assert!(message.html.is_none());
}

#[test]
fn unfolds_subject_and_decodes_encoded_words() {
    let folded = parse(b"Subject: Revised\r\n schedule\r\n\r\nHello");
    assert_eq!(folded.subject, "Revised schedule");

    let encoded = parse(b"Subject: =?UTF-8?B?Q2Fmw6k=?=\r\n\r\nHello");
    assert_eq!(encoded.subject, "Café");
}

#[test]
fn selected_reader_and_draft_keep_separate_complete_subject_bounds() {
    use mail_backend::mime_structure::{MAX_FROM, MAX_HEADERS};
    for size in [MAX_FROM, MAX_FROM + 1, MAX_HEADERS, MAX_HEADERS + 1] {
        let input = "a".repeat(size);
        assert_eq!(super::reader_subject(input.clone()).as_deref(), (size <= MAX_HEADERS).then_some(input.as_str()));
        assert_eq!(super::forward_subject(input.clone()).as_deref(), (size <= MAX_FROM).then_some(input.as_str()));
    }
    assert_eq!(super::reader_subject("First\tLast".into()).as_deref(), Some("First Last"));
    assert!(super::forward_subject("First\tLast".into()).is_none());
    for wire in ["bad=?UTF-8?Q?=09?=", "bad=?UTF-8?Q?=C3?=", "bad\rraw"] {
        assert!(super::reader_subject(wire.into()).is_none());
    }
}

#[test]
fn complete_prefix_and_maildir_keep_spaces_from_the_original_folded_subject() {
    let raw = b"Subject:  first   \r\n  second\r\n\tthird  \r\nFrom: writer@example.invalid\r\n\r\nBody";
    let (maildir, _) = super::parse_maildir(raw);
    for message in [maildir, super::parse_complete(raw), parse(raw)] {
        assert_eq!(message.subject, "first     second third");
        assert_eq!(message.text.as_deref(), Some("Body"));
    }
    assert_eq!(super::direct_reply(raw, true).as_deref(), Some("writer@example.invalid"));
}

#[test]
fn inbox_titles_join_split_utf8_without_changing_the_reply_route() {
    for (subject, want) in [
        ("=?UTF-8?B?4g==?= =?utf-8?B?gqw=?=", "€"),
        ("=?utf-8?Q?A=F0?=\r\n\t=?UTF-8?Q?=9F?= =?utf-8?Q?=92?= =?utf-8?Q?=8C_B?=", "A💌 B"),
        ("=?utf-8?Q?=C3?= =?utf-8?Q?=A9=E2?= =?utf-8?Q?=82=AC?=", "é€"),
        ("before =?utf-8*fr?Q?caf=C3?=  =?UTF-8*en?Q?=A9?= after", "before café after"),
        ("=?Shift_JIS*ja?Q?=95=F1=8D=90?=", "報告"),
    ] {
        let raw = format!("Subject: {subject}\r\nFrom: Sender <one@example.invalid>\r\n\r\nbody");
        assert_eq!(parse(raw.as_bytes()).subject, want);
        assert_eq!(super::direct_reply(raw.as_bytes(), true).as_deref(), Some("one@example.invalid"));
    }
}

#[test]
fn inbox_and_forward_use_the_stock_stateful_subject_not_a_per_word_guess() {
    for (wire, expected) in [
        ("=?ISO-2022-JP?Q?=1B$BF|?=  =?iso-2022-jp?Q?K\\=1B(B?=", "日本"),
        ("a(=?UTF-16BE?B?2D0=?==?utf-16be?B?3Iw=?=)b", "a(💌)b"),
        ("=?CP932?Q?=95?=\t=?Shift_JIS?Q?=F1=8D=90?=", "報告"),
        ("Cost =?windows-1252?Q?=80?=", "Cost €"),
        ("=?UTF-8?Q?Example_=3D=3Fnot_a_word?=", "Example =?not a word"),
        ("=?US-ASCII?Q?=3D=3FUTF-8=3FQ=3Fhello=3F=3D?=", "=?UTF-8?Q?hello?="),
    ] {
        assert_eq!(super::subject(wire.into()), expected);
        assert_eq!(super::forward_subject(wire.into()).as_deref(), Some(expected));
    }
    // The Inbox can still display the undecodable original; it cannot seed Forward.
    for wire in ["=?UTF-8?Q?valid?= or =?unfinished", "=?US-ASCII?Q?=E9?=", "=?UTF-16?B?AA==?=", "=?UTF-8?B?YR?=",
        "=?windows-1252?Q?bad=XY?=", "=?x-unknown?Q?what?=", "=?UTF-16LE?Q?=0A=00?=",
        "=?UTF-8?Q?=C3?= =?UTF-8?B?qQ==?=", "=?Shift_JIS?Q?A=00B?="] {
        assert!(super::forward_subject(wire.into()).is_none(), "{wire}");
    }
}

#[test]
fn broken_encoded_titles_keep_the_literal_and_do_not_steal_a_neighbour() {
    for (raw, want) in [
        ("=?utf-8?Q?x=C3?=  =?utf-8?Q?valid?=", "=?utf-8?Q?x=C3?=  valid"),
        ("=?utf-8?Q?=F0?=    =?utf-8?Q?=9F?=", "=?utf-8?Q?=F0?=    =?utf-8?Q?=9F?="),
        ("=?utf-8?Q?=C3?= =?utf-8?B?qQ==?=", "=?utf-8?Q?=C3?= =?utf-8?B?qQ==?="),
        ("=?utf-8?Q?=C3?= =?latin1?Q?=A9?=", "=?utf-8?Q?=C3?= ©"),
        ("=?*de?Q?ASCII?=", "=?*de?Q?ASCII?="),
    ] {
        assert_eq!(super::subject(raw.into()), want);
    }
}

#[test]
fn inbox_preserves_intact_runs_next_to_damaged_physical_subject_words() {
    for (wire, expected) in [
        ("=?UTF-16BE?B?2D0=?=  =?utf-16be?B?3Iw=?=  =?UTF-8?Q?bad=GG?=",
         "💌  =?UTF-8?Q?bad=GG?="),
        ("=?UTF-8?B?YR?= : (=?CP932?Q?=95?= =?Shift_JIS?Q?=F1=8D=90?=)",
         "=?UTF-8?B?YR?= : (報告)"),
        ("=?x-unmapped?Q?text?=  =?ISO-2022-JP?Q?=1B$BF|?= =?iso-2022-jp?Q?K\\=1B(B?=",
         "=?x-unmapped?Q?text?=  日本"),
    ] {
        let message = format!("Subject: {wire}\r\nFrom: A <a@example.invalid>\r\n\r\nbody");
        assert_eq!(parse(message.as_bytes()).subject, expected);
        assert!(super::forward_subject(wire.into()).is_none());
        assert_eq!(super::direct_reply(message.as_bytes(), true).as_deref(), Some("a@example.invalid"));
    }
}

#[test]
fn base64_import_requires_full_quartets_while_stored_bodies_accept_missing_padding() {
    for (encoded, text, complete) in [
        ("YR==", "a", true), ("YR", "a", false),
        ("YWL=", "ab", true), ("YWL", "ab", false), ("YWJj", "abc", true),
    ] {
        let word = format!("=?UTF-8?B?{encoded}?=");
        let raw = format!("Subject: {word}\r\nFrom: {word} <sender@example.invalid>\r\nContent-Transfer-Encoding: base64\r\n\r\n{encoded}");
        let message = parse(raw.as_bytes());
        let label = if complete { text } else { word.as_str() };
        assert_eq!(message.subject, label);
        assert_eq!(message.authors[0].label.as_deref(), Some(label));
        assert_eq!(message.text.as_deref(), complete.then_some(text));
        assert_eq!(crate::body_decode::decode_owned("base64", "utf-8", false, encoded.as_bytes().to_vec()).unwrap(), text);
    }
}

#[test]
fn quoted_printable_retains_wire_and_cached_body_rules() {
    for (word, body, label, wire, stored) in [
        ("A_b=5Fc", "A_b=5Fc \t\r\n", "A b_c", Some("A_b_c \t\r\n"), "A_b_c\r\n"),
        ("A=3db", "A=3db=\r\n_B=\n", "A=b", Some("A=b_B"), "A=b_B"),
        ("bad=Z_", "bad=Z_=", "=?utf-8?Q?bad=Z_?=", None, "bad=Z_="),
        ("_", "a= \r\nb", " ", None, "ab"),
    ] {
        let raw = format!("Subject: =?utf-8?Q?{word}?=\r\n\
            Content-Transfer-Encoding: quoted-printable\r\n\r\n{body}");
        let imported = parse(raw.as_bytes());
        assert_eq!(imported.subject, label);
        assert_eq!(imported.text.as_deref(), wire);
        let cached = crate::body_decode::decode_owned("quoted-printable", "utf-8", false, body.as_bytes().to_vec());
        assert_eq!(cached.unwrap(), stored);
    }
}

#[test]
fn subject_preserves_malformed_words_and_their_separators() {
    for word in ["=??Q?text?=", "=??B?QQ==?=", "=?utf-8?Q??=", "=?utf-8?B??="] {
        let raw = format!("=?utf-8?Q?Caf=C3=A9?=  {word}   =?utf-8?B?Qg==?=");
        assert_eq!(super::subject(raw), format!("Café  {word}   B"));
    }
}

#[test]
fn maildir_and_imap_titles_decode_folded_words_but_leave_routing_fields_alone() {
    let wire = b"Subject: Ticket =?Shift_JIS?Q?=95=F1=8D=90?=\r\n\t=?Big5?B?wWPF6Q==?= done\r\n\
        From: =?windows-1251?Q?name=0D=0Aline?= <sender@example.invalid>\r\n\r\nbody";
    let message = parse(wire);
    assert_eq!(message.subject, "Ticket 報告繁體 done");
    assert_eq!(message.authors[0].label.as_deref(), Some("=?windows-1251?Q?name=0D=0Aline?="));
    assert_eq!(super::direct_reply(wire, true).as_deref(), Some("sender@example.invalid"));

    let root = crate::sync::integration_tests::Fixture::new();
    let mail = root.0.join("mail");
    for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(mail.join(dir)).unwrap(); }
    let path = mail.join("new").join("letter");
    std::fs::write(&path, wire).unwrap();
    let profile = root.0.join("mirror.db");
    crate::sync::configure_maildir(&profile, &mail).unwrap();
    crate::sync::run_pending(&profile).unwrap();
    let store = crate::store::Store::open(&profile).unwrap();
    let rows = store.messages(store.folders().unwrap()[0].0).unwrap();
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].1, message.subject);
    assert_eq!(std::fs::read(path).unwrap(), wire.as_slice());
}

#[test]
fn malformed_subject_words_stay_literal_between_newly_decodable_neighbors() {
    for bad in ["=?Big5?B?pA==?=", "=?GBK?Q?=Z1?=", "=?EUC-KR?B?x9G?=",
                "=?Shift_JIS?Q?A=00B?=", "=?unknown?Q?text?="] {
        let raw = format!("Subject: =?GBK?Q?=D6=D0=CE=C4?=  {bad}   =?EUC-KR?B?vK2/7w==?=\r\n\r\nbody");
        assert_eq!(parse(raw.as_bytes()).subject, format!("中文  {bad}   서울"));
    }
    let subject = parse(b"Subject: =?windows-1251?Q?A=0D=0A=09B?=\r\n\r\nbody").subject;
    assert_eq!(subject, "AB");
}

#[test]
fn japanese_message_keeps_the_original_subject_and_rejects_divergent_units() {
    let word = "=?EUC-JP?Q?=C6=FC=CB?= =?EUC-JP?Q?=DC=B8=EC?=";
    let mut raw = format!("Subject: {word}\r\nContent-Type: text/plain; charset=EUC-JP\r\n\r\n").into_bytes();
    raw.extend_from_slice(b"\xc6\xfc\xcb\xdc\xb8\xec");
    let message = parse(&raw);
    assert_eq!(message.subject, "日本語");
    assert_eq!(message.text.as_deref(), Some("日本語"));
    assert_eq!(super::forward_subject(word.into()).as_deref(), Some("日本語"));
    for octets in ["=AD=A1", "=F9=A1", "=A1=C1", "=8F=A1", "=8E=E0", "=C6"] {
        let word = format!("=?EUC-JP?Q?{octets}?=");
        assert_eq!(parse(format!("Subject: {word}\r\n\r\nx").as_bytes()).subject, word);
        assert!(super::forward_subject(word).is_none());
    }
}

#[test]
fn korean_subject_cannot_seed_a_draft_with_a_windows_only_syllable() {
    let word = "=?eUc-Kr?Q?=81A?=";
    let raw = format!("Subject: {word} done\r\n\r\nbody");
    assert_eq!(parse(raw.as_bytes()).subject, format!("{word} done"));
    assert!(super::forward_subject(word.into()).is_none());
    // The grouper may split one valid Korean character across adjacent encoded words.
    assert_eq!(super::forward_subject("=?EUC-KR?Q?=BC?= =?EUC-KR?Q?=AD?=".into()).as_deref(), Some("서"));
}

#[test]
fn subject_reuses_short_plain_text_but_still_filters_and_limits_display() {
    let raw = "Réunion  demain".to_owned();
    let storage = raw.as_ptr();
    let display = super::subject(raw);
    assert_eq!(display, "Réunion  demain");
    assert_eq!(display.as_ptr(), storage);
    assert_eq!(super::subject("a\tb\u{0085}c".into()), "a bc");
    assert_eq!(super::subject("💌".repeat(1025)), "💌".repeat(1024));
}

#[test]
fn subject_word_policy_does_not_widen_direct_reply_eligibility() {
    let wire = b"Subject: =??Q?bad=0D=0Aline?=\r\nFrom: =??Q?bad=0D=0Aline?= <one@example.invalid>\r\n\r\nbody";
    let message = parse(wire);
    assert_eq!(message.subject, "=??Q?bad=0D=0Aline?=");
    assert_eq!(message.sender.as_deref(), Some("=??Q?bad=0D=0Aline?= <one@example.invalid>"));
    assert!(message.authors.is_empty());
    assert!(super::direct_reply(wire, true).is_none());
    assert_eq!(message.text.as_deref(), Some("body"));
}

#[test]
fn unfolds_the_top_level_from_field_without_decoding_its_source() {
    let message = parse(b"From: =?UTF-8?Q?Ren=C3=A9?=\r\n <owner@example.invalid>\r\nReply-To: Support <support@example.invalid>\r\n\r\nHello");
    assert_eq!(
        message.sender.as_deref(),
        Some("=?UTF-8?Q?Ren=C3=A9?= <owner@example.invalid>")
    );
}

#[test]
fn missing_from_does_not_fall_back_to_reply_to_or_body_lines() {
    let message = parse(
        b"Reply-To: Support <support@example.invalid>\r\n\r\nFrom: Body <body@example.invalid>",
    );
    assert!(message.sender.is_none());
    assert_eq!(
        message.text.as_deref(),
        Some("From: Body <body@example.invalid>")
    );
}

#[test]
fn invalid_from_does_not_discard_other_message_fields() {
    let overlong = format!("From: {} <owner@example.invalid>", "A".repeat(16 * 1024));
    for header in [
        overlong.as_str(),
        "From: A\u{1b}B <owner@example.invalid>",
        "From: One <one@example.invalid>\r\nfRoM: Two <two@example.invalid>",
    ] {
        let raw = format!("Subject: Preserved\r\n{header}\r\n\r\nOriginal body");
        let message = parse(raw.as_bytes());
        assert!(message.sender.is_none());
        assert_eq!(message.subject, "Preserved");
        assert_eq!(message.text.as_deref(), Some("Original body"));
    }
}

#[test]
fn decodes_plain_utf8_transfer_encodings() {
    let base64 = parse(b"Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\nQ2Fm\r\nw6k=");
    assert_eq!(base64.text.as_deref(), Some("Café"));

    let quoted = parse(b"Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\nCaf=\r\n=C3=A9");
    assert_eq!(quoted.text.as_deref(), Some("Café"));
}

#[test]
fn leaves_unlabelled_binary_and_invalid_utf8_opaque() {
    for raw in [
        &b"Subject: Binary\r\n\r\nabc\0def"[..],
        &b"Subject: Invalid bytes\r\n\r\n\xff\xfe"[..],
        &b"Content-Type: text/plain; charset=utf-8\r\n\r\n\xc3("[..],
    ] {
        let message = parse(raw);
        assert!(message.text.is_none());
        assert!(message.html.is_none());
    }
}

#[test]
fn numbered_jis_import_decodes_the_body_without_extending_encoded_words() {
    let word = "=?ISO-2022-JP-0042?B?GyRCJCIbKEI=?=";
    let mail = format!("Subject: {word}\r\nFrom: {word} <sender@example.invalid>\r\n\
        Content-Type: text/plain; charset=ISO-2022-JP-0042\r\n\
        Content-Transfer-Encoding: base64\r\n\r\nGyRCJCIbKEI=");
    let (maildir, _) = super::parse_maildir(mail.as_bytes());
    for parsed in [maildir, super::parse_complete(mail.as_bytes())] {
        assert_eq!(parsed.text.as_deref(), Some("あ"));
        assert_eq!(parsed.subject, word);
        assert_eq!(parsed.authors[0].label.as_deref(), Some(word));
    }
    assert_eq!(super::direct_reply(mail.as_bytes(), true).as_deref(), Some("sender@example.invalid"));
    for (label, encoded) in [
        ("ISO-2022-JP-0042", "/w=="), // invalid byte
        ("ISO-2022-JP-1", "GyQoRDAhGyhC"), // JIS X 0212 escape outside base ISO-2022-JP
    ] {
        let message = format!("Content-Type: text/plain; charset={label}\r\n\
            Content-Transfer-Encoding: base64\r\n\r\n{encoded}");
        assert!(super::parse_complete(message.as_bytes()).text.is_none(), "{label}");
    }
}

#[test]
fn explicitly_declared_windows_1252_can_supply_the_preferred_body() {
    let plain = parse(b"Content-Type: text/plain; charset=Windows-1252\r\n\r\n\x93Price: \x805\x94");
    assert_eq!(plain.text.as_deref(), Some("“Price: €5”"));

    let alt = b"Content-Type: multipart/alternative; boundary=a\r\n\r\n\
        --a\r\nContent-Type: text/plain\r\n\r\nFallback\r\n\
        --a\r\nContent-Type: text/html; charset=cp1252\r\n\
        Content-Transfer-Encoding: quoted-printable\r\n\r\n<p>=93Price: =805=94</p>\r\n--a--";
    let selected = parse(alt);
    assert_eq!(selected.html.as_deref(), Some("<p>“Price: €5”</p>"));
    assert!(selected.text.is_none());

    for raw in [
        &b"Content-Type: text/plain; charset=windows-1252\r\n\r\na\x81b"[..],
        &b"Content-Type: text/plain; charset=windows-1252\r\n\r\na\0b"[..],
        &b"Content-Type: text/plain; charset=iso-8859-1\r\n\r\n\x93not smart quotes\x94"[..],
        &b"Content-Type: text/plain; charset=x-unknown\r\n\r\n\x80"[..],
        &b"Content-Type: text/plain; charset=windows-1252\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n=9Z"[..],
    ] {
        let rejected = parse(raw);
        assert!(rejected.text.is_none() && rejected.html.is_none());
    }
}

#[test]
fn returns_inline_html_separately_and_preserves_markup_and_spacing() {
    let expected = "<p>Café  </p>\r\n";
    for raw in [
        "Content-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n<p>Café  </p>\r\n".as_bytes(),
        &b"Content-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n<p>Caf=\r\n=C3=A9=20=20</p>\r\n"[..],
        &b"Content-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\nPHA+Q2Fm\r\nw6kgIDwvcD4NCg=="[..],
    ] {
        let message = parse(raw);
        assert!(message.text.is_none());
        assert_eq!(message.html.as_deref(), Some(expected));
    }
}

#[test]
fn preserves_subject_but_omits_opaque_or_attached_bodies() {
    for raw in [
        &b"Subject: Report\r\nContent-Type: multipart/mixed; boundary=a\r\n\r\n--a\r\nContent-Type: text/plain\r\nContent-Disposition: attachment\r\n\r\nAttachment\r\n--a--"[..],
        &b"Subject: Report\r\nContent-Type: text/plain\r\nContent-Disposition: attachment; filename=notes.txt\r\n\r\nPrivate attachment"[..],
        &b"Subject: Report\r\nContent-Type: application/pkcs7-mime\r\n\r\nMII"[..],
        &b"Subject: Report\r\nContent-Type: application/xhtml+xml\r\n\r\n<html/>"[..],
        &b"Subject: Report\r\nContent-Type: text/xml\r\n\r\n<body>Report</body>"[..],
        &b"Subject: Report\r\nContent-Type: text/html; name=report.html\r\n\r\n<h1>Report</h1>"[..],
        &b"Subject: Report\r\nContent-Type: text/html\r\nContent-Disposition: attachment\r\n\r\n<h1>Report</h1>"[..],
        &b"Subject: Report\r\nContent-Type: text/html\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n<p>=ZZ</p>"[..],
        &b"Subject: Report\r\nContent-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\nPHA"[..],
    ] {
        let message = parse(raw);
        assert_eq!(message.subject, "Report");
        assert!(message.text.is_none());
        assert!(message.html.is_none());
    }
}

#[test]
fn flowed_plain_uses_mime_parameters_after_transfer_and_charset_decoding() {
    for (parameters, expected) in [
        ("FORMAT=\"FlOwEd\"; delsp=YES", "Caféine"),
        ("format=flowed", "Café ine"),
        (r#"format="=?UTF-8?Q?flo?==?ISO-8859-15?Q?wed?=""#, "Café ine"),
        (r#"format="flow=?shift_jis?Q?ed?=""#, "Café ine"),
        ("format*=UTF-16''%00f%00l%00o%00w%00e%00d", "Café ine"),
        ("format*=UTF-16''%FE%FF%00f%00l%00o%00w%00e%00d", "Café ine"),
        ("format*=utf-32''%FF%FE%00%00f%00%00%00l%00%00%00o%00%00%00w%00%00%00e%00%00%00d%00%00%00", "Café ine"),
        (r#"format="=?UTF-32BE?B?AAAAZgA=?= =?utf-32be?B?AABsAAAAbwAAAHcAAABlAAAAZA==?="; delsp*=UTF-32LE''y%00%00%00e%00%00%00s%00%00%00"#, "Caféine"),
        ("format*=utf-32be''%00%00%00f%00; delsp=yes", "Café \r\nine"),
        ("format=flowed; delsp*=utf-32le''y%00%00%00e", "Café ine"),
        ("format*=X-Unknown''flowed", "Café \r\nine"),
        ("format*0=flow; format*1=ed; delsp*=us-ascii''%79es", "Caféine"),
        ("format*=utf-8''flo%77ed; delsp=yes; DELSP=yes", "Café ine"),
        ("format=flowed; FORMAT=flowed", "Café \r\nine"),
        ("format=fixed; delsp=yes", "Café \r\nine"),
        ("delsp=yes", "Café \r\nine"),
    ] {
        let wire = format!("Content-Type: text/plain; charset=iso-8859-1; {parameters}\r\n\
            Content-Transfer-Encoding: quoted-printable\r\n\r\nCaf=E9=20\r\nine");
        assert_eq!(parse(wire.as_bytes()).text.as_deref(), Some(expected), "{parameters}");
    }
    let html = parse(b"Content-Type: text/html; format=flowed; delsp=yes\r\n\r\n<p>a \r\nb</p>");
    assert_eq!(html.html.as_deref(), Some("<p>a \r\nb</p>"));
    let attached = parse(b"Content-Type: text/plain; format=flowed\r\nContent-Disposition: attachment\r\n\r\nAttachment \r\nonly");
    assert!(attached.text.is_none());
}

#[test]
fn flowed_import_checks_the_result_against_the_plain_body_limits() {
    let header = "Content-Type: text/plain; format=flowed; delsp=yes\r\n\r\n";
    let armored = format!("{header}-----BEGIN PGP MES \r\nSAGE-----");
    assert!(parse(armored.as_bytes()).text.is_none());
    // Each unstuffed quote gains a separator and each LF becomes CRLF.
    let mut expanded = header.to_owned();
    expanded.push_str(&">x\n".repeat(super::MAX_TEXT / 5 + 1));
    assert!(parse(expanded.as_bytes()).text.is_none());
}

#[test]
fn explicit_charsets_decode_the_body_and_subject_but_preserve_the_author_word() {
    for (label, wire, expected) in [
        ("Shift_JIS", "k/qWe4zqgsyO6I6G", "日本語の手紙"),
        ("CP932", "+kA=", "ⅰ"),
        ("windows-1251", "z/Do4uXy", "Привет"),
        ("CP1251", "77u/Qg==", "п»їB"),
        ("KOI8-R", "8MnT2M3P", "Письмо"),
        ("Big5-HKSCS", "rbu05KtIpfM=", "香港信件"),
        ("GBK", "1tDOxMC00MU=", "中文来信"),
        ("EUC-KR", "vK2/7w==", "서울"),
        ("ISO-2022-JP", "GyRCRnxLXDhsGyhC", "日本語"),
        ("UTF-16", "//5BAD7Y7d3lZQ==", "A🧭日"),
        ("UTF-16", "/v8AQdg+3e1l5Q==", "A🧭日"),
        ("UTF-16", "AEHYPt3tZeU=", "A🧭日"),
        ("UTF-16LE", "QQA+2O3d5WU=", "A🧭日"),
        ("UTF-16LE", "//5BAD7Y7d3lZQ==", "\u{feff}A🧭日"),
        ("UTF-16BE", "/v8AQdg+3e1l5Q==", "\u{feff}A🧭日"),
        ("UTF-16LE", "77u/ZQ==", "믯斿"),
        ("UTF-16BE", "AEHYPt3tZeU=", "A🧭日"),
    ] {
        let word = format!("=?{label}?B?{wire}?=");
        let raw = format!("Subject: {word}\r\nFrom: {word} <sender@example.invalid>\r\n\
            Content-Type: text/plain; charset={label}\r\nContent-Transfer-Encoding: base64\r\n\r\n{wire}");
        let message = parse(raw.as_bytes());
        assert_eq!(message.text.as_deref(), Some(expected), "{label}");
        assert_eq!(message.subject, expected, "{label}");
        assert_eq!(message.authors[0].label.as_deref(), Some(word.as_str()));
    }
}

#[test]
fn complete_legacy_subject_words_survive_inbox_reader_quote_and_header_disclosure() {
    for (label, a, b, first_text, expected) in [
        ("GrEeK8", "w/Hc", "7Ozh", "Γρά", "Γράμμα"),
        ("latin9", "UHJpeCA=", "pA==", "Prix ", "Prix €"),
        ("windows-1256", "0dPH4Q==", "ySCB08o=", "رسال", "رسالة پست"),
        ("utf-32le", "L24AACAAAADr9AEA", "IAAAAOAAAAAgAAAANwAAAA==", "港 📫", "港 📫 à 7"),
        ("macintosh", "Uo5zdW2OIA==", "gW5nc3Rymm0=", "Résumé ", "Résumé Ångström"),
        ("iso-8859-2", "WmG/87Pm", "IGfqtmyx", "Zażółć", "Zażółć gęślą"),
        ("iso-8859-15", "vHV2cmUg", "4CAxMCCk", "Œuvre ", "Œuvre à 10 €"),
        ("koi8-u", "7MnT1CCm2iDryaTXwQ==", "OiC9rSC0pCC2piC3pw==", "Лист із Києва", "Лист із Києва: Ґґ Єє Іі Її"),
    ] {
        let first = format!("=?{}?B?{a}?=", label.to_ascii_uppercase());
        let second = format!("=?{label}?b?{b}?=");
        let subject = format!("{first}\t{second}");
        let wire = format!("Subject: {first}\r\n\t{second}\r\nFrom: {first} <a@example.invalid>\r\n\r\nBody");
        let message = parse(wire.as_bytes());
        assert_eq!(message.subject, expected);
        assert_eq!(message.text.as_deref(), Some("Body"));
        assert_eq!(message.authors[0].label.as_deref(), Some(first.as_str()));
        assert_eq!(super::reader_subject(subject.clone()).as_deref(), Some(expected));
        assert_eq!(super::forward_subject(subject.replace('\t', " ")).as_deref(), Some(expected));
        assert_eq!(crate::reader_headers::display(wire.as_bytes(), false).unwrap(),
            format!("Subject: {expected}\n\nFrom: {first_text} <a@example.invalid>"));
    }
    // An untrusted word next to an intact one remains literal in the list.
    let bad = "=?x-unknown?Q?bad?=";
    let wire = format!("Subject: =?iso-8859-15?Q?=A4?=  {bad}\r\n\r\nBody");
    assert_eq!(parse(wire.as_bytes()).subject, format!("€  {bad}"));
    // Same two octets in Latin-2 are not box-drawing characters.
    for (label, glyphs) in [("koi8-u", "╝╬"), ("iso-8859-2", "Žž")] {
        let word = format!("=?{label}?Q?=AE=BE?=");
        assert_eq!(super::reader_subject(word.clone()).as_deref(), Some(glyphs));
        assert_eq!(super::forward_subject(word).as_deref(), Some(glyphs));
    }
    // Do not opt arbitrary Web aliases or control characters into header display.
    for word in ["=?x-unverified-latin2?Q?=A1?=", "=?iso-8859-15?Q?=85?="] {
        assert!(crate::reader_headers::display(format!("X: {word}").as_bytes(), true).is_none());
        assert!(super::reader_subject(word.into()).is_none());
    }
}

#[test]
fn imported_legacy_messages_show_the_same_subject_and_body_without_changing_reply_identity() {
    // Fixed original MIME bytes, not round trips through the implementation under test.
    for (charset, q, expected) in [
        ("ISO-8859-2", "Za=BF=F3=B3=E6", "Zażółć"), ("iso-8859-3", "=A1al=20Maltija", "Ħal Maltija"),
        ("iso-8859-4", "V=BAstule", "Vēstule"), ("iso-8859-5", "=BF=D8=E1=EC=DC=DE", "Письмо"),
        ("iso-8859-6", "=C8=D1=EA=CF", "بريد"), ("iso-8859-7", "=C3=F1=DC=EC=EC=E1", "Γράμμα"),
        ("iso-8859-8", "=E3=E5=E0=F8", "דואר"), ("ISO-8859-9", "=DDleti", "İleti"),
        ("iso-8859-10", "S=E1megiella", "Sámegiella"), ("iso-8859-13", "=DEinut=EB", "Žinutė"),
        ("iso-8859-14", "Llythyr=20=FE", "Llythyr ŷ"), ("iso-8859-15", "=BCuvre", "Œuvre"),
        ("KOI8-U", "=AE=BE", "╝╬"),
        ("CsIbM866", "=8F=E0=A8=A2=A5=E2", "Привет"),
        ("CP1254", "=DDleti", "İleti"),
        ("windows-1250", "Za=BF=F3=B3=E6", "Zażółć"), ("windows-1253", "=C3=F1=DC=EC=EC=E1", "Γράμμα"),
        ("Latin2", "Za=BF=F3=B3=E6", "Zażółć"), ("L2", "g=EA=B6l=B1", "gęślą"),
        ("latin5", "=DDleti=FEim", "İletişim"), ("L5", "=FD=F0=DE", "ığŞ"),
        ("windows-1254", "=DDleti=20=80", "İleti €"), ("windows-1255", "=E3=E5=E0=F8", "דואר"),
        ("windows-1257", "=DEinut=EB", "Žinutė"), ("windows-1258", "Vie=F2t", "Vie\u{0323}t"),
        ("windows-874", "=A8=B4=CB=C1=D2=C2", "จดหมาย"),
        ("arabic", "=D1=D3=C7=E4=C9", "رسالة"), ("hebrew", "=F9=EC=E5=ED", "שלום"),
        ("cyrillic", "=BF=D8=E1=EC=DC=DE", "Письмо"), ("L3", "=A1a=BF-=AFebbu=F5", "Ħaż-Żebbuġ"),
        ("LATIN4", "R=EFga", "Rīga"), ("L6", "S=E1mi", "Sámi"),
        ("windows-1256", "=D1=D3=C7=E1=C9=20=81=D3=CA", "رسالة پست"),
        ("macintosh", "R=8Esum=8E=20=81ngstr=9Am", "Résumé Ångström"),
    ] {
        let word = format!("=?{charset}?Q?{q}?=");
        let wire = format!("Subject: {word}\r\nFrom: {word} <one@example.invalid>\r\n\
            Content-Type: text/plain; charset={charset}\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n{q}");
        let (local, _) = super::parse_maildir(wire.as_bytes());
        for message in [local, super::parse_complete(wire.as_bytes())] {
            assert_eq!(message.subject, expected, "{charset}");
            assert_eq!(message.text.as_deref(), Some(expected), "{charset}");
            assert_eq!(message.authors[0].label.as_deref(), Some(word.as_str()));
        }
        assert_eq!(super::reader_subject(word.clone()).as_deref(), Some(expected));
        assert_eq!(super::forward_subject(word).as_deref(), Some(expected), "{charset}");
    }
}

#[test]
fn only_an_early_complete_http_equiv_in_unlabelled_html_changes_the_display_decoder() {
    const TAG: &str = r#"<META HTTP-EQUIV="Content-Type" CONTENT="text/html; CHARSET=windows-1251">"#;
    for (mime, prefix, expected) in [
        ("text/html", format!("{}{TAG}", " ".repeat(256 - TAG.len())), Some("Письмо")),
        ("text/html", format!("{}{TAG}", " ".repeat(257 - TAG.len())), None),
        ("text/plain", TAG.to_owned(), None),
        ("text/html; charset=ISO-8859-1", TAG.to_owned(), Some("Ïèñüìî")),
        ("text/html", r#"<meta charset="windows-1251">"#.to_owned(), None),
        ("text/html", format!("{}{}", TAG.replace("windows-1251", "not-a-codec"), TAG), None),
    ] {
        let mut raw = format!("Content-Type: {mime}\r\nContent-Transfer-Encoding: 8bit\r\n\r\n{prefix}<p>").into_bytes();
        raw.extend_from_slice(b"\xcf\xe8\xf1\xfc\xec\xee</p>");
        let (local, _) = super::parse_maildir(&raw);
        for message in [local, super::parse_complete(&raw)] {
            assert_eq!(message.html, expected.map(|text| format!("{prefix}<p>{text}</p>")), "{mime}");
            assert!(message.text.is_none());
        }
    }
}

#[test]
fn stored_and_imported_html_agree_on_mail_charsets_and_aliases() {
    for (label, bytes, text) in [
        ("windows-1256", b"\xd1\xd3\xc7\xe1\xc9 \x81\xd3\xca".as_slice(), "رسالة پست"),
        ("macintosh", b"R\x8esum\x8e \x81ngstr\x9am", "Résumé Ångström"),
        ("cP1251", b"\xcf\xe8\xf1\xfc\xec\xee".as_slice(), "Письмо"),
        ("windows-31J", b"\x91\xe6\x87\x40\x92\xca", "第①通"),
        ("Ms932", b"\x91\xe6\x87\x40\x92\xca", "第①通"),
        ("sJis", b"\x93\xfa\x96\x7b\x8c\xea", "日本語"),
        ("koi8_r", b"\xed\xcf\xd3\xcb\xd7\xc1", "Москва"),
    ] {
        let tag = format!("<meta http-equiv=Content-Type content=\"text/html; charset={label}\">");
        let body = [tag.as_bytes(), b"<p>", bytes, b"</p>"].concat();
        let expected = format!("{tag}<p>{text}</p>");
        for declared in ["", label] {
            let param = if declared.is_empty() { String::new() } else { format!("; charset={declared}") };
            let wire = [format!("Content-Type: text/html{param}\r\nContent-Transfer-Encoding: 8bit\r\n\r\n").as_bytes(),
                body.as_slice()].concat();
            let (local, _) = super::parse_maildir(&wire);
            for parsed in [local, super::parse_complete(&wire)] {
                assert_eq!(parsed.html.as_deref(), Some(expected.as_str()), "{label}/{declared}");
            }
            assert_eq!(crate::body_decode::decode_owned("8bit", declared, true, body.clone()).unwrap(),
                expected, "{label}/{declared}");
        }
    }
    // encoding_rs accepts l1 and trims ASCII whitespace in for_label. Neither
    // makes an in-band hint authoritative over an otherwise readable UTF-8 part.
    for label in ["l1", " cp1251 "] {
        let html = format!("<meta http-equiv=Content-Type content=\"text/html; charset={label}\">т");
        let msg = super::parse_complete(format!("Content-Type: text/html\r\n\r\n{html}").as_bytes());
        assert_eq!(msg.html.as_deref(), Some(html.as_str()));
    }
}

#[test]
fn invalid_declared_text_keeps_the_other_mime_alternative_available() {
    for (label, payload) in [
        ("CP932", &[0x82][..]),                     // Truncated double-byte character.
        ("UTF-16", &[0xfe, 0xff, 0xd8, 0x00]),      // Unpaired surrogate.
        ("UTF-16LE", &[0x41]),                      // Odd number of bytes.
        ("UTF-16BE", &[0xff, 0xfe, 0x41, 0x00]),    // Conflicting byte order.
        ("windows-1251", &[0x98]),                   // Unassigned in the Mail decoder.
        ("windows-1250", &[0x81]),
        ("Cp1255", &[0xca]),
        ("windows-1255", &[0xca]),                   // Defined only in the Web table.
        ("CP1251", &[0x00]),                        // Forbidden decoded control.
        ("Big5", &[0xa4]),                          // Missing trailing byte.
        ("GBK", &[0xb0]),
        ("EUC-KR", &[0xb0]),
        ("ASCII", &[0x80]),                         // Never reinterpret ASCII as Windows-1252.
        ("ANSI_X3.4-1968", &[0x80]),
        ("iso-8859-9", &[0x80]),                    // Web lookup otherwise yields a Euro.
        ("iso-8859-3", &[0xa5]),                    // Unassigned in the declared MIME table.
        ("iso-8859-6", &[0xdb]),
        ("iso-8859-7", &[0xd2]),
        ("iso-8859-8", &[0xc0]),
        ("latin5", &[0x91]),                         // Latin-5 C1 is not the Web table’s opening quote.
        ("tis-620", &[0x80]),
        ("cp1256", &[0x81]),                        // Verify the declared MIME name, not every Web alias.
        ("x-mac-roman", &[0x8e]),
        ("iso-2022-kr", b"ASCII"),                  // WHATWG replacement encoding.
        ("x-user-defined", &[0x80]),
        ("unspecified-encoding", b"plain ASCII"),   // No guessing unknown labels.
    ] {
        let mut raw = format!("Content-Type: multipart/alternative; boundary=m\r\n\r\n\
            --m\r\nContent-Type: text/plain\r\n\r\nFallback\r\n\
            --m\r\nContent-Type: text/html; charset={label}\r\n\r\n").into_bytes();
        raw.extend_from_slice(payload);
        raw.extend_from_slice(b"\r\n--m--");
        let message = parse(&raw);
        assert_eq!(message.text.as_deref(), Some("Fallback"), "{label}");
        assert!(message.html.is_none());
    }

    let html = parse(b"Content-Type: text/html; charset=windows-1251\r\n\
        Content-Transfer-Encoding: base64\r\n\r\nPHA+z+jx/OzuPC9wPg==");
    assert_eq!(html.html.as_deref(), Some("<p>Письмо</p>"));
    let mut armored = b"Content-Type: text/plain; charset=utf-16be\r\n\r\n\xfe\xff".to_vec();
    for unit in "-----BEGIN PGP MESSAGE-----".encode_utf16() {
        armored.extend_from_slice(&unit.to_be_bytes());
    }
    assert!(parse(&armored).text.is_none());
    let mut large = b"Content-Type: text/plain; charset=windows-1251\r\n\r\n".to_vec();
    large.resize(large.len() + super::MAX_TEXT / 2 + 1, 0xcf);
    assert!(parse(&large).text.is_none());
}

#[test]
fn disclosure_reads_only_the_ordered_root_roles_before_decoding_their_names() {
    use crate::reader_envelope::Envelope;
    let raw = b"From: ignored@example.invalid\r\nSender: =?Shift_JIS?Q?=95=F1=8D=90?= <sender@example.invalid>\r\n\
        Reply-To: =?UTF-8?Q?R=C3=A9ponse=2C_fake=40elsewhere?= <reply@example.invalid>\r\n\
        tO: \"Last, First\" <one@example.invalid>,\r\n\t\"a\r\n  b\"@example.invalid\r\n\
        Cc: =?UTF-8?Q?Ops=2C_EU?= <cc@example.invalid>\r\nBcc: \"HIDDEN@example.invalid\" <hidden@example.invalid>\r\n\r\nBcc: body@example.invalid\r\n";
    let mut out = Envelope::default();
    super::disclose_envelope(super::HeaderBlock::MessagePrefix(raw), 0xff, 6, &mut out);
    assert!(!out.incomplete);
    assert!(out.groups[0].is_empty());
    let people: Vec<_> = out.groups.iter().flatten().map(|p| (p.name.as_str(), p.address.as_str())).collect();
    assert_eq!(people, [
        ("報告", "sender@example.invalid"), ("", "reply@example.invalid"),
        ("Last, First", "one@example.invalid"), ("", "\"a  b\"@example.invalid"),
        ("Ops, EU", "cc@example.invalid"), ("", "hidden@example.invalid"),
    ]);
}

#[test]
fn disclosure_omits_a_whole_invalid_or_duplicate_role_and_respects_remaining_budget() {
    use crate::reader_envelope::Envelope;
    for invalid in [
        "To: one@example.invalid,\r\n",
        "To: one@example.invalid\r\ntO: two@example.invalid\r\n",
        "To: =?utf-8?Q?fake=40example.invalid?=\r\n",
        "To: Friends: one@example.invalid\r\n",
        "To: \"unfinished\r\n",
        "To: one@example.invalid, two@example.invalid\r\n",
    ] {
        let raw = format!("Sender: a@example.invalid, b@example.invalid\r\n{invalid}Cc: cc@example.invalid\r\nBcc: \t\r\n\r\n");
        let mut out = Envelope::default();
        super::disclose_envelope(super::HeaderBlock::MessagePrefix(raw.as_bytes()), 0x3e, 1, &mut out);
        assert!(out.incomplete);
        assert!(out.groups[1].is_empty() && out.groups[3].is_empty() && out.groups[5].is_empty());
        assert_eq!(out.groups[4][0].address, "cc@example.invalid");
    }
}

#[test]
fn disclosure_needs_a_complete_bounded_header_even_when_to_was_already_seen() {
    use crate::reader_envelope::{Envelope, Participant};
    let start = "To: one@example.invalid\r\nX-Pad: ";
    let complete = format!("{start}{}\r\n\r\n", "x".repeat(super::MAX_HEADERS - start.len() - 4));
    let mut out = Envelope::default();
    super::disclose_envelope(super::HeaderBlock::MessagePrefix(complete.as_bytes()), 1 << 3, 1, &mut out);
    assert_eq!(out.groups[3][0].address, "one@example.invalid");
    assert!(!out.incomplete);
    for wire in [complete.replace("X-Pad: ", "X-Pad: x"), start.to_owned(),
        "To: one@example.invalid\r\ninvalid header\r\n\r\n".to_owned()] {
        let mut out = Envelope::default();
        out.groups[0].push(Participant { name: "Original".into(), address: "from@example.invalid".into() });
        super::disclose_envelope(super::HeaderBlock::MessagePrefix(wire.as_bytes()), 1 << 3, 1, &mut out);
        assert!(out.incomplete && out.groups[3].is_empty());
        assert_eq!(out.groups[0][0].name, "Original");
    }
}

#[test]
fn disclosure_preserves_authoritative_fields_and_bounds_each_missing_group() {
    use crate::reader_envelope::{Envelope, Participant};
    let mut out = Envelope::default();
    out.groups[3].push(Participant { name: "Saved".into(), address: "saved@example.invalid".into() });
    let raw = b"To: broken extra data\r\nReply-To: ignored@example.invalid\r\nBcc: \t\r\n\r\n";
    super::disclose_envelope(super::HeaderBlock::MessagePrefix(raw), (1 << 3) | (1 << 5), 0, &mut out);
    assert!(!out.incomplete && out.groups[2].is_empty() && out.groups[5].is_empty());
    assert_eq!(out.groups[3][0].address, "saved@example.invalid");

    let addresses = (0..33).map(|n| format!("p{n}@example.invalid")).collect::<Vec<_>>().join(",");
    let oversize = format!("{} <x@example.invalid>", "a".repeat(super::MAX_FROM));
    for unpublishable in [addresses, oversize] {
        let raw = format!("Cc: {unpublishable}\r\nBcc: next@example.invalid\r\n\r\n");
        let mut out = Envelope::default();
        super::disclose_envelope(super::HeaderBlock::MessagePrefix(raw.as_bytes()), (1 << 4) | (1 << 5), 128, &mut out);
        assert!(out.incomplete && out.groups[4].is_empty());
        assert_eq!(out.groups[5][0].address, "next@example.invalid");
    }
}

#[test]
fn disclosure_flattens_named_groups_in_wire_order_without_inventing_a_mailbox_for_the_group() {
    use crate::reader_envelope::Envelope;
    let wire = b"From: Group: author@fixture.invalid;\r\nSender: sender@fixture.invalid\r\n\
        Reply-To: Replies: reply@fixture.invalid;\r\nTo: first@fixture.invalid, \"Team: A,B\":\r\n\
        \t\"Name; One\" <one@fixture.invalid>, one@fixture.invalid;, empty:;, last@fixture.invalid\r\n\
        Cc: Group: c1@fixture.invalid, c2@fixture.invalid;\r\nBcc: undisclosed-recipients:;\r\n\r\nBody";
    let mut out = Envelope::default();
    super::disclose_envelope(super::HeaderBlock::MessagePrefix(wire), 0x3e, 8, &mut out);
    assert!(!out.incomplete);
    assert_eq!(out.groups[1][0].address, "sender@fixture.invalid");
    assert_eq!(out.groups[2][0].address, "reply@fixture.invalid");
    let to: Vec<_> = out.groups[3].iter().map(|p| (p.name.as_str(), p.address.as_str())).collect();
    assert_eq!(to, [("", "first@fixture.invalid"), ("Name; One", "one@fixture.invalid"),
                    ("", "one@fixture.invalid"), ("", "last@fixture.invalid")]);
    let cc: Vec<_> = out.groups[4].iter().map(|p| p.address.as_str()).collect();
    assert_eq!(cc, ["c1@fixture.invalid", "c2@fixture.invalid"]);
    assert!(out.groups[5].is_empty());
    assert!(parse(wire).authors.is_empty());
    assert!(super::direct_reply(wire, true).is_none());
}

#[test]
fn malformed_or_nested_groups_do_not_publish_earlier_members_or_widen_sender_syntax() {
    use crate::reader_envelope::Envelope;
    for malformed in ["Group: sub: a@b;;", "Group: a@b,;", "Group: a@b", "Group:;,",
                      "Group:; a@b", ": a@b;", "Group: ,a@b;", "Group: a@b;;"] {
        let wire = format!("Cc: before@fixture.invalid, {malformed}\r\nSender: Group: single@fixture.invalid;\r\n\r\n");
        let mut out = Envelope::default();
        super::disclose_envelope(super::HeaderBlock::MessagePrefix(wire.as_bytes()), 0x3e, 128, &mut out);
        assert!(out.incomplete && out.groups[1].is_empty() && out.groups[4].is_empty(), "{malformed}");
    }
}

#[test]
fn inbox_offset_must_be_the_existing_inline_selection_not_a_wire_slice() {
    for (wire, body, html) in [
        ("Subject: Not in excerpt\r\nContent-Type: text/plain\r\n\r\nVisible", "Visible", false),
        ("Content-Type: text/html\n\n<p>✓</p>", "<p>✓</p>", true),
    ] {
        let raw = wire.as_bytes();
        assert_eq!(super::selected_imap_excerpt(raw, raw.len() - body.len(), 8192), Some((body.into(), html)));
        assert_eq!(super::selected_imap_excerpt(raw, 0, 8192), None);
        assert_eq!(super::selected_imap_excerpt(raw, raw.len() + 1, 8192), None);
    }
    for wire in [
        "Content-Type: text/plain\r\nContent-Disposition: attachment; filename=a.txt\r\n\r\nWithheld",
        "Content-Type: application/octet-stream\r\n\r\nWithheld",
        "Subject: incomplete\r\nX-Fixture: Withheld",
        "Content-Type: text/plain\r\n\r\n-----BEGIN PGP MESSAGE-----\r\nWithheld",
    ] {
        assert_eq!(super::selected_imap_excerpt(wire.as_bytes(), wire.len() - "Withheld".len(), 8192), None);
    }
}

#[test]
fn partial_imap_excerpts_preserve_utf8_and_require_the_exact_unencoded_plain_root() {
    let text = "abc💌def";
    for (fields, yes) in [
        ("Content-Type: text/plain; charset=utf-8", true),
        ("Content-Type: text/plain; charset=utf-8; format=flowed", false),
        ("Content-Type: text/html", false),
        ("Content-Type: multipart/mixed; boundary=b", false),
        ("Content-Type: text/plain; name=test.txt", false),
        ("Content-Type: text/plain\r\nContent-Disposition: attachment", false),
        ("Content-Transfer-Encoding: quoted-printable", false),
    ] {
        let msg = format!("{fields}\r\n\r\n{text}");
        let start = msg.len() - text.len();
        let frame = &msg.as_bytes()[..start + 6]; // 5 bytes of body plus one lookahead
        assert_eq!(super::selected_imap_excerpt(frame, start, 5), yes.then(|| ("abc".into(), false)));
        assert_eq!(super::selected_imap_excerpt(frame, start - 1, 5), None);
    }
}
