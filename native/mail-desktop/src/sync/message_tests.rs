use super::parse;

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
        assert_eq!(crate::body_decode::decode_owned("base64", "utf-8", encoded.as_bytes().to_vec()).unwrap(), text);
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
        let cached = crate::body_decode::decode_owned("quoted-printable", "utf-8", body.as_bytes().to_vec());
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
fn subject_reuses_short_plain_text_but_still_filters_and_limits_display() {
    let raw = "Réunion  demain".to_owned();
    let storage = raw.as_ptr();
    let display = super::subject(raw);
    assert_eq!(display, "Réunion  demain");
    assert_eq!(display.as_ptr(), storage);
    assert_eq!(super::subject("a\tb\u{0085}c".into()), "abc");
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
