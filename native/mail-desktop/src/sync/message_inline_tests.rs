use super::parse_maildir;

fn group(kind: &str, boundary: &str, params: &str, children: &[&str]) -> String {
    let mut message = format!("Content-Type: multipart/{kind}; boundary={boundary}{params}\r\n\r\n");
    for child in children {
        message.push_str(&format!("--{boundary}\r\n{child}\r\n"));
    }
    message.push_str(&format!("--{boundary}--"));
    message
}

fn html(ids: &[&str]) -> String {
    let mut part = String::from("Content-Type: text/html\r\n\r\n<p>Body</p>");
    for id in ids {
        part.push_str(&format!(r#"<img src="cid:{id}" alt="Photo">"#));
    }
    part
}

fn png(id: &str, wire: &str) -> String {
    format!("Content-Type: image/png\r\nContent-ID: <{id}>\r\n\r\n{wire}")
}

fn related(children: &[&str]) -> String {
    group("related", "rel", "", children)
}

#[test]
fn implicit_and_case_sensitive_explicit_roots_keep_only_the_linked_png_wire() {
    let body = format!("Content-ID: <Page>\r\n{}", html(&["Logo"]));
    let wrong_root = "Content-ID: <page>\r\nContent-Type: text/html\r\n\r\n<p>Wrong</p>";
    let wrong_image = png("logo", "wrong case");
    let image = format!("Content-Transfer-Encoding: base64\r\n{}", png("Logo", "aW1h\r\nZ2U="));
    let extra = png("extra", "unreferenced");
    for message in [
        related(&[&body, &wrong_image, &extra, &image]),
        group("related", "r", "; start=\"<Page>\"", &[wrong_root, &wrong_image, &image, &body]),
    ] {
        let (envelope, parts) = parse_maildir(message.as_bytes());
        assert!(envelope.html.as_deref().unwrap().contains("cid:Logo"));
        assert_eq!(parts.len(), 1);
        assert_eq!(parts[0].cid, "Logo");
        assert_eq!(parts[0].encoding, "base64");
        assert_eq!(parts[0].wire.as_slice(), b"aW1h\r\nZ2U=");
    }
}

#[test]
fn only_the_nearest_related_group_of_the_winning_alternative_supplies_images() {
    let page = html(&["shared", "outside"]);
    let losing = group("related", "lose", "", &[&page, &png("shared", "losing")]);
    let winning = group("related", "win", "", &[&page, &png("shared", "winning")]);
    let choice = group("alternative", "alt", "", &[&losing, &winning]);
    let outer = related(&[&choice, &png("shared", "outer"), &png("outside", "outer-only")]);
    let (envelope, parts) = parse_maildir(outer.as_bytes());
    assert!(envelope.html.is_some());
    assert_eq!(parts.len(), 1);
    assert_eq!(parts[0].cid, "shared");
    assert_eq!(parts[0].encoding, "7bit");
    assert_eq!(parts[0].wire.as_slice(), b"winning");
}

#[test]
fn referenced_pngs_may_have_inline_filenames_and_content_type_names() {
    let body = html(&["logo"]);
    for headers in [
        "Content-Type: image/png; name=logo.png",
        "Content-Type: image/png\r\nContent-Disposition: inline; filename=logo.png",
        "Content-Type: image/png; name=logo.png\r\nContent-Disposition: inline; filename=logo.png",
    ] {
        let image = format!("{headers}\r\nContent-ID: <logo>\r\n\r\nretained");
        let message = related(&[&body, &image]);
        let (envelope, parts) = parse_maildir(message.as_bytes());
        assert!(envelope.html.is_some());
        assert_eq!(parts.len(), 1);
        assert_eq!(parts[0].cid, "logo");
        assert_eq!(parts[0].wire.as_slice(), b"retained");
    }
}

#[test]
fn duplicate_ids_and_explicit_attachments_are_not_inline_assets() {
    let body = html(&["dup", "attached"]);
    let dup1 = png("dup", "one");
    let dup2 = png("dup", "two");
    let attached = format!("Content-Disposition: attachment; filename=photo.png\r\n{}", png("attached", "x"));
    let msg = related(&[&body, &dup1, &dup2, &attached]);
    let (envelope, parts) = parse_maildir(msg.as_bytes());
    assert!(envelope.html.is_some());
    assert!(parts.is_empty());
}

#[test]
fn allowing_filenames_on_images_does_not_promote_named_html_to_the_root() {
    for headers in [
        "Content-Type: text/html; name=page.html",
        "Content-Type: text/html\r\nContent-Disposition: inline; filename=page.html",
    ] {
        let root = format!("{headers}\r\n\r\n<p>Attached HTML</p><img src=\"cid:logo\" alt=\"Logo\">");
        let message = related(&[&root, &png("logo", "attached page illustration")]);
        let (envelope, parts) = parse_maildir(message.as_bytes());
        assert!(envelope.text.is_none() && envelope.html.is_none());
        assert!(parts.is_empty());
    }
}

#[test]
fn missing_related_root_and_plain_fallback_never_return_image_parts() {
    let missing = group("related", "r", "; start=\"<absent>\"", &[&html(&["a"]), &png("a", "x")]);
    let (envelope, parts) = parse_maildir(missing.as_bytes());
    assert!(envelope.html.is_none() && envelope.text.is_none());
    assert!(parts.is_empty());

    let broken = "Content-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\nNot!base64";
    let invalid = related(&[broken, &png("a", "x")]);
    let plain = "Content-Type: text/plain\r\n\r\nPlain cid:a";
    let alternate = group("alternative", "alt", "", &[plain, &invalid]);
    let (envelope, parts) = parse_maildir(alternate.as_bytes());
    assert_eq!(envelope.text.as_deref(), Some("Plain cid:a"));
    assert!(parts.is_empty());
}

#[test]
fn first_four_rendered_image_slots_are_deduplicated_without_promoting_later_slots() {
    let body = html(&["a", "a", "b", "c", "d"]);
    let message = related(&[&body, &png("d", "4"), &png("c", "3"), &png("b", "2"), &png("a", "1")]);
    let (_, parts) = parse_maildir(message.as_bytes());
    let mut ids: Vec<_> = parts.iter().map(|p| p.cid.as_str()).collect();
    ids.sort_unstable();
    assert_eq!(ids, vec!["a", "b", "c"]);
}

#[test]
fn wire_budget_accepts_exactly_two_128_kib_images_and_skips_oversize_parts() {
    const ONE: usize = 128 * 1024;
    let body = html(&["too-big", "first", "second", "extra"]);
    let too_big = png("too-big", &"X".repeat(ONE + 1));
    let first = png("first", &"A".repeat(ONE));
    let second = png("second", &"B".repeat(ONE));
    let message = related(&[&body, &too_big, &first, &second, &png("extra", "1")]);
    let (envelope, parts) = parse_maildir(message.as_bytes());
    assert!(envelope.html.is_some());
    assert_eq!(parts.len(), 2);
    for (id, byte) in [("first", b'A'), ("second", b'B')] {
        let part = parts.iter().find(|p| p.cid == id).unwrap();
        assert_eq!(part.wire.len(), ONE);
        assert!(part.wire.iter().all(|&b| b == byte));
    }
}

#[test]
fn shared_reader_resolves_encoded_visible_references_but_not_decorative_images() {
    let markup = r#"<p>Body</p><img src="c&#105;d:Logo%40Site" alt="Brand"><img src="cid:empty" alt="">"#;
    let body = format!("Content-Type: text/html\r\n\r\n{markup}");
    let message = related(&[&body, &png("Logo@Site", "offline"), &png("empty", "omit")]);
    let (envelope, parts) = parse_maildir(message.as_bytes());
    assert_eq!(envelope.html.as_deref(), Some(markup));
    assert_eq!(super::parse(message.as_bytes()).html, envelope.html);
    assert_eq!(parts.len(), 1);
    assert_eq!(parts[0].cid, "Logo@Site");
    assert_eq!(parts[0].wire.as_slice(), b"offline");
}

#[test]
fn duplicate_id_on_an_ineligible_sibling_still_withholds_the_png() {
    let body = html(&["logo"]);
    let attached = "Content-Type: application/pdf\r\nContent-ID: <logo>\r\nContent-Disposition: attachment\r\n\r\nx";
    for message in [
        related(&[&body, &png("logo", "maybe"), attached]),
        related(&[&body, attached, &png("logo", "maybe")]),
    ] {
        let (envelope, parts) = parse_maildir(message.as_bytes());
        assert!(envelope.html.is_some());
        assert!(parts.is_empty());
    }
}

#[test]
fn report_only_retains_cid_resources_from_the_human_related_part() {
    let human = related(&[&html(&["logo", "outside"]), &png("logo", "inside")]);
    let report = group("report", "r", ";report-type=delivery-status", &[&human,
        "Content-Type: message/delivery-status\r\n\r\nAction: failed", &png("outside", "not a human resource")]);
    let (message, images) = parse_maildir(report.as_bytes());
    assert!(message.html.as_deref().unwrap().contains("cid:logo"));
    assert_eq!(message.attachment_presence, Some(true));
    assert_eq!(images.len(), 1);
    assert_eq!(images[0].cid, "logo");
    assert_eq!(images[0].wire.as_slice(), b"inside");
    assert_eq!(super::parse_complete(report.as_bytes()).html, message.html);
}
