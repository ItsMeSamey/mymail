use super::super::parse;

#[test]
fn typed_authors_use_only_wire_mailboxes_before_decoding_display_words() {
    for (wire, expected) in [
        ("=?utf-8?Q?Team=2C_East?= <team@example.invalid>",
         vec![("team@example.invalid", Some("Team, East"))]),
        ("=?utf-8?Q?Support_=3Cfake=40example.invalid=3E=2C_=22A=22?= <owner@example.invalid>",
         vec![("owner@example.invalid", Some("Support <fake@example.invalid>, \"A\""))]),
        ("=?utf-8?Q?broken=ZZ?= <one@example.invalid>",
         vec![("one@example.invalid", Some("=?utf-8?Q?broken=ZZ?="))]),
        (r#""Doe, \"A\"" <"team,two"@example.invalid>, b@example.invalid"#,
         vec![(r#""team,two"@example.invalid"#, Some(r#"Doe, "A""#)), ("b@example.invalid", None)]),
        ("\"=?utf-8?Q?literal=2Ctext?=\" <=?utf-8?Q?addr?=@example.invalid>",
         vec![("=?utf-8?Q?addr?=@example.invalid", Some("=?utf-8?Q?literal=2Ctext?="))]),
    ] {
        let raw = format!("From: {wire}\r\n\r\nFixture");
        let message = parse(raw.as_bytes());
        assert_eq!(message.sender.as_deref(), Some(wire));
        assert_eq!(
            message.authors.iter().map(|a| (a.address.as_str(), a.label.as_deref())).collect::<Vec<_>>(),
            expected
        );
    }
}

#[test]
fn unsupported_or_ambiguous_from_preserves_source_without_promoting_a_mailbox() {
    for wire in [
        "=?utf-8?Q?fake=40example.invalid?=",
        "invalid, Real <real@example.invalid>",
        "One <first@example.invalid>,",
        "One <first@example.invalid>, \"unfinished",
        "One (Comment, Other <fake@example.invalid>) <real@example.invalid>",
        "One <first@example.invalid> extra <second@example.invalid>",
        "=?utf-8?Q?bad=0D=0Aline?= <real@example.invalid>",
    ] {
        let raw = format!("From: {wire}\r\n\r\nFixture");
        let message = parse(raw.as_bytes());
        assert_eq!(message.sender.as_deref(), Some(wire));
        assert!(message.authors.is_empty());
        assert_eq!(message.text.as_deref(), Some("Fixture"));
    }
}

#[test]
fn oversized_list_never_publishes_only_its_first_mailboxes() {
    for n in [32, 33] {
        let wire = (0..n).map(|i| format!("a{i}@example.invalid")).collect::<Vec<_>>().join(",");
        let raw = format!("From: {wire}\r\n\r\nbody");
        let message = parse(raw.as_bytes());
        assert_eq!(message.sender.as_deref(), Some(wire.as_str()));
        assert_eq!(message.authors.len(), if n == 32 { 32 } else { 0 });
    }
}

#[test]
fn unfolding_preserves_spaces_that_identify_a_quoted_local_part() {
    for (wire, address) in [
        ("From: \"a\r\n  b\"@example.invalid\r\n\r\nbody", "\"a  b\"@example.invalid"),
        ("From: \"a\r\n b\"@example.invalid\r\n\r\nbody", "\"a b\"@example.invalid"),
    ] {
        let p = parse(wire.as_bytes());
        assert_eq!(p.sender.as_deref(), Some(address));
        assert_eq!(p.authors.len(), 1);
        assert_eq!(p.authors[0].address, address);
    }
}
