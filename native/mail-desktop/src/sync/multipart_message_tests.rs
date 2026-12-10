use super::parse;

const PLAIN: &str = "Content-Type: text/plain\r\n\r\nPlain";
const HTML: &str = "Content-Type: text/html\r\n\r\n<p>Rich</p>";
const ATTACHED: &str =
    "Content-Type: text/html\r\nContent-Disposition: attachment\r\n\r\n<p>Attachment</p>";

fn multipart(kind: &str, boundary: &str, params: &str, parts: &[&str]) -> String {
    let mut entity = format!("Content-Type: multipart/{kind}; boundary={boundary}{params}\r\n\r\n");
    for part in parts {
        entity.push_str(&format!("--{boundary}\r\n{part}\r\n"));
    }
    entity.push_str(&format!("--{boundary}--"));
    entity
}

fn expect(entity: &str, plain: Option<&str>, html: Option<&str>) {
    let raw = format!("Subject: Receipt\r\nFrom: author@example.invalid\r\n{entity}");
    let msg = parse(raw.as_bytes());
    assert_eq!(msg.subject, "Receipt");
    assert_eq!(msg.sender.as_deref(), Some("author@example.invalid"));
    assert_eq!(msg.text.as_deref(), plain);
    assert_eq!(msg.html.as_deref(), html);
}

#[test]
fn a_hidden_preheader_with_an_omitted_end_does_not_displace_reader_html() {
    let receipt = "<p hidden>Short preview<section><a href='https://receipt.invalid/'>Order 46</a></section>";
    for (markup, visible) in [(receipt.to_owned(), true), (format!("<div hidden>{receipt}</div>"), false)] {
        let rich = format!("Content-Type: text/html\r\n\r\n{markup}");
        expect(&multipart("alternative", "alt", "", &[PLAIN, &rich]),
            (!visible).then_some("Plain"), visible.then_some(markup.as_str()));
    }
}

#[test]
fn digests_select_only_the_first_outer_body_not_an_encapsulated_message() {
    let nested = "\r\nFrom: member@example.invalid\r\nSubject: Inside\r\n\r\nMember body.";
    let typed = format!("Content-Type: message/rfc822\r\n{nested}");
    for member in [nested, typed.as_str()] {
        expect(&multipart("DIGEST", "d", "", &[member, PLAIN, HTML]), Some("Plain"), None);
        expect(&multipart("digest", "d", "", &[member]), None, None);
        expect(&multipart("digest", "d", "", &[ATTACHED, HTML, member]), None, Some("<p>Rich</p>"));
        let alternatives = multipart("alternative", "a", "", &["\r\nUnlabelled plain",
            "Content-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\n!!!!"]);
        expect(&multipart("digest", "d", "", &[member, &alternatives]), Some("Unlabelled plain"), None);
        let unknown = "Content-Type: application/octet-stream\r\n\r\nopaque";
        expect(&multipart("digest", "d", "", &[member, unknown, PLAIN]), None, None);
    }
}

#[test]
fn windows_korean_extension_is_not_a_readable_euc_kr_alternative() {
    let part = "Content-Type: text/plain; charset=EUC-KR\r\nContent-Transfer-Encoding: base64\r\n\r\ngUE=";
    expect(part, None, None);
    expect(&multipart("alternative", "a", "", &[PLAIN, part]), Some("Plain"), None);
    expect(&multipart("alternative", "a", "", &[PLAIN, &part.replace("gUE=", "vK2/7w==")]), Some("서울"), None);
    // A separate, explicitly named Windows code page still accepts its own extension.
    expect(&part.replace("EUC-KR", "windows-949"), Some("갂"), None);
}

#[test]
fn mixed_reads_the_first_inline_alternative_not_the_attached_sibling() {
    for pair in [[HTML, PLAIN], [PLAIN, HTML]] {
        let alt = multipart("alternative", "alt", "", &pair);
        let mixed = multipart("mixed", "outer", "", &[&alt, ATTACHED]);
        expect(&mixed, None, Some("<p>Rich</p>"));
    }
    expect(&multipart("mixed", "m", "", &[ATTACHED, HTML]), None, Some("<p>Rich</p>"));
    expect(&multipart("mixed", "m", "", &[ATTACHED, ATTACHED, HTML]), None, Some("<p>Rich</p>"));
    expect(&multipart("mixed", "m", "", &[ATTACHED, ATTACHED]), None, None);
    // Later unmarked siblings never displace the first body, even with a richer type.
    expect(&multipart("mixed", "m", "", &[ATTACHED, PLAIN, HTML]), Some("Plain"), None);
    for opaque in ["Content-Type: application/octet-stream\r\n\r\nopaque",
        "Content-Type: text/plain\r\nContent-Disposition: attachment; bad=\r\n\r\nambiguous"] {
        expect(&multipart("mixed", "m", "", &[ATTACHED, opaque, HTML]), None, None);
    }
}

#[test]
fn related_start_selects_only_the_case_sensitive_immediate_child() {
    let nested = format!("Content-ID: <outer@example.invalid>\r\n{}",
        multipart("alternative", "alt", "", &[
            "Content-ID: <Root@example.invalid>\r\nContent-Type: text/html\r\n\r\n<p>Nested</p>"
        ]));
    let wrong_case = "Content-ID: <root@example.invalid>\r\nContent-Type: text/plain\r\n\r\nWrong";
    let root = format!("Content-ID: <Root@example.invalid>\r\n{HTML}");
    let start = "; start=\"<Root@example.invalid>\"";
    let related = multipart("related", "rel", start, &[&nested, wrong_case, &root]);
    expect(&multipart("mixed", "outer", "", &[&related, ATTACHED]), None, Some("<p>Rich</p>"));
    expect(&multipart("related", "rel", start, &[&nested, wrong_case]), None, None);
}

#[test]
fn related_without_start_reads_only_the_first_child() {
    expect(&multipart("related", "r", "", &[PLAIN, HTML]), Some("Plain"), None);
    expect(&multipart("related", "r", "", &[ATTACHED, HTML]), None, None);
}

#[test]
fn related_rejects_invalid_missing_or_ambiguous_explicit_root() {
    let root = format!("Content-ID: <body@example.invalid>\r\n{HTML}");
    let other = format!("Content-ID: <Other@example.invalid>\r\n{PLAIN}");
    for param in ["; start=\"body@example.invalid\"", "; start=\"<missing@example.invalid>\""] {
        expect(&multipart("related", "r", param, &[&root, &other]), None, None);
    }
    let second_root = format!("Content-ID: <body@example.invalid>\r\n{PLAIN}");
    expect(&multipart("related", "r", "; start=\"<body@example.invalid>\"",
        &[&root, &other, &second_root]), None, None);
}

#[test]
fn alternative_falls_back_to_plain_for_empty_or_undecodable_html_in_either_order() {
    for rich in [
        "Content-Type: text/html\r\n\r\n",
        "Content-Type: text/html\r\n\r\n \t",
        "Content-Type: text/html\r\n\r\n<html><body></body></html>",
        "Content-Type: text/html\r\n\r\n<script>noDisplayedBody()</script>",
        "Content-Type: text/html\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n=GH",
        "Content-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\nA",
    ] {
        for pair in [[rich, PLAIN], [PLAIN, rich]] {
            expect(&multipart("alternative", "a", "", &pair), Some("Plain"), None);
        }
    }
}

#[test]
fn named_or_attached_nodes_cannot_supply_inline_alternatives() {
    let named_container = multipart("mixed", "nested", "; name=backup.mime", &[HTML]);
    for attachment in [
        &named_container[..],
        ATTACHED,
        "Content-Type: text/html; name*=utf-8''notes.html\r\n\r\n<p>Not a body</p>",
        "Content-Type: text/html\r\nContent-Disposition: inline; filename=notes.html\r\n\r\n<p>No</p>",
    ] {
        expect(&multipart("alternative", "a", "", &[PLAIN, attachment]), Some("Plain"), None);
    }
}

#[test]
fn incomplete_nested_container_does_not_publish_a_partial_body() {
    let unfinished = "Content-Type: multipart/alternative; boundary=z\r\n\r\n--z\r\nContent-Type: text/html\r\n\r\n<p>Incomplete</p>";
    expect(&multipart("mixed", "outer", "", &[unfinished]), None, None);
}

#[test]
fn multipart_part_limit_includes_children_in_nested_containers() {
    for (children, expected) in [(127, Some("Plain")), (128, None)] {
        // 1 outer child + its children; limits are per message, not per node.
        let leaves = vec![PLAIN; children];
        let inner = multipart("mixed", "inner", "", &leaves);
        expect(&multipart("mixed", "outer", "", &[&inner]), expected, None);
    }
}

#[test]
fn eight_multipart_levels_are_readable_but_nine_preserve_only_metadata() {
    let mut entity = PLAIN.to_owned();
    for n in 0..8 {
        entity = multipart("mixed", &format!("level{n}"), "", &[&entity]);
    }
    expect(&entity, Some("Plain"), None);
    expect(&multipart("mixed", "tooDeep", "", &[&entity]), None, None);
}

const SIGNED_PARAMS: &str = "; protocol=\"application/pgp-signature\"; micalg=pgp-sha256";
const SIGNATURE: &str = "Content-Type: application/pgp-signature\r\n\r\nSYNTHETIC SIGNATURE";

#[test]
fn signed_displays_only_first_inline_data_including_its_preferred_alternative() {
    let alt = multipart("alternative", "alt", "", &[HTML, PLAIN]);
    for (data, plain, html) in [
        (PLAIN, Some("Plain"), None),
        (alt.as_str(), None, Some("<p>Rich</p>")),
    ] {
        expect(&multipart("signed", "sig", SIGNED_PARAMS, &[data, SIGNATURE]), plain, html);
    }
}

#[test]
fn signed_does_not_promote_a_signature_or_a_later_visible_sibling() {
    let unsupported = "Content-Type: application/octet-stream\r\n\r\nOpaque";
    for first in [ATTACHED, unsupported, SIGNATURE] {
        expect(&multipart("signed", "sig", SIGNED_PARAMS, &[first, SIGNATURE]), None, None);
        expect(&multipart("signed", "sig", SIGNED_PARAMS, &[first, HTML]), None, None);
    }
    expect(&multipart("signed", "sig", SIGNED_PARAMS, &[SIGNATURE]), None, None);
}

#[test]
fn only_the_first_inline_report_subtree_can_supply_a_body() {
    let machine = "Content-Type: message/delivery-status\r\n\r\nAction: delayed";
    let empty = "Content-Type: text/plain\r\n\r\n ";
    let opaque = "Content-Type: multipart/x-unknown;boundary=z\r\n\r\n--z\r\n\r\nNot a body\r\n--z--";
    for first in [ATTACHED, empty, opaque, machine, "Bad header line\r\n\r\nBad headers"] {
        // Even a later part labeled text/html isn't a fallback for report data.
        expect(&multipart("report", "r", "", &[first, machine, HTML]), None, None);
    }
    expect(&multipart("report", "r", "", &[HTML]), None, None);
    expect(&multipart("report", "r", ";name=report.eml", &[HTML, machine]), None, None);
    let invalid_html = "Content-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\n*";
    let alt = multipart("alternative", "a", "", &[PLAIN, invalid_html]);
    let report = multipart("REPORT", "r", "", &[&alt, machine, HTML]);
    expect(&multipart("mixed", "m", "", &[&report, HTML]), Some("Plain"), None);
}

#[test]
fn multipart_encrypted_does_not_expose_even_a_displayable_child() {
    let params = "; protocol=\"application/pgp-encrypted\"";
    let version = "Content-Type: application/pgp-encrypted\r\n\r\nVersion: 1";
    expect(&multipart("encrypted", "enc", params, &[version, HTML]), None, None);
    expect(&multipart("encrypted", "enc", params, &[PLAIN, HTML]), None, None);
}

#[test]
fn competing_html_uses_bounded_visible_content_in_either_order() {
    let over_limit = format!("x<div hidden>{}", "<span>".repeat(128));
    for (markup, readable) in [
        ("<span hidden>not displayed</span><img alt='&nbsp;'>", false),
        ("<span hidden>not displayed</span><img alt='Itinerary'>", true),
        (over_limit.as_str(), false),
    ] {
        let rich = format!("Content-Type: text/html\r\n\r\n{markup}");
        for pair in [[PLAIN, rich.as_str()], [rich.as_str(), PLAIN]] {
            expect(&multipart("alternative", "alt", "", &pair),
                (!readable).then_some("Plain"), readable.then_some(markup));
        }
    }
}
