use super::*;
use crate::tests::Fixture;

#[test]
fn alternative_uses_a_visible_html_link_and_falls_back_when_its_own_style_hides_it() {
    let f = Fixture::new();
    f.populate();
    f.exec(cr#"UPDATE message_parts SET mime_type='multipart/alternative',data=NULL WHERE id=20;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,data_location,data,encoding,charset) VALUES
        (21,20,20,1,'text/plain',1,CAST('Plain alternative' AS BLOB),'8bit','utf-8'),
        (22,20,20,2,'text/html',1,CAST('<a style="display:none;display:inline" href="https://shown.invalid/">Réponse</a><span hidden>inert</span>' AS BLOB),'8bit','utf-8')"#);
    let store = Store::open(&f.path()).unwrap();
    let shown = store.read_scene(1, 10).unwrap();
    assert_eq!(shown.text, "Réponse");
    assert_eq!(shown.links.len(), 1);
    let link = &shown.links[0];
    assert_eq!((&shown.text[link.start..link.end], link.web_target()), ("Réponse", Some("https://shown.invalid/")));

    f.exec(cr#"UPDATE message_parts SET data=CAST('<a style="display:none !important;display:inline" href="https://hidden.invalid/">Hidden</a>' AS BLOB) WHERE id=22"#);
    let fallback = store.read_scene(1, 10).unwrap();
    assert_eq!(fallback.text, "Plain alternative");
    assert!(fallback.links.is_empty());
}

#[test]
fn stored_html_keeps_literal_font_emphasis_in_the_published_reader_ranges() {
    use mail_reader_document::InlineStyle;
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='text/html',charset='utf-8',encoding='8bit',
        data=CAST('<b>A<em style=\"font-weight:normal\">é</em>B</b><span style=\"font-weight:700!important;font-weight:normal;font-style:italic\">票💌</span>' AS BLOB) WHERE id=20");
    let scene = Store::open(&f.path()).unwrap().read_scene(1, 10).unwrap();
    assert_eq!(scene.runs().collect::<Vec<_>>(), [
        ("A", InlineStyle::BOLD), ("é", InlineStyle::ITALIC), ("B", InlineStyle::BOLD),
        ("票💌", InlineStyle::BOLD | InlineStyle::ITALIC),
    ]);
}

#[test]
fn stored_html_preserves_authored_line_breaks_and_the_following_emphasis() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='text/html', encoding='7bit',
        data=CAST('<br>First<br><br><br><b>Last</b><br>' AS BLOB) WHERE id=20");
    let scene = Store::open(&f.path()).unwrap().read_scene(1, 10).unwrap();
    assert_eq!(scene.text, "\nFirst\n\n\nLast");
    assert!(scene.runs().any(|(s, style)| s == "Last" && style.contains(mail_reader_document::InlineStyle::BOLD)));
}

#[test]
fn report_uses_only_its_first_stored_entity_and_its_readable_alternatives() {
    let f = Fixture::new();
    f.populate();
    // IDs intentionally disagree with wire order. seq is the global preorder;
    // a deleted first child leaves a gap, not a new human explanation.
    f.exec(c"UPDATE message_parts SET mime_type='multipart/report',data=NULL,data_location=3,
            header='Content-Type: multipart/report; report-type=x-vendor' WHERE id=20;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,data_location,data,encoding) VALUES
        (80,20,20,1,'multipart/alternative',3,NULL,NULL),
        (81,20,80,2,'text/plain',1,CAST('Human fallback.' AS BLOB),'7bit'),
        (82,20,80,3,'text/html',1,CAST('<p>Human <b>notice</b>.</p>' AS BLOB),'8bit'),
        (50,20,20,4,'text/html',1,CAST('Machine data' AS BLOB),'7bit'),
        (30,20,20,5,'message/rfc822',3,NULL,NULL),
        (31,20,30,6,'text/plain',1,CAST('Returned original' AS BLOB),'7bit')");
    let store = Store::open(&f.path()).unwrap();
    let scene = store.read_scene(1,10).unwrap();
    assert_eq!(scene.text, "Human notice.");
    assert!(scene.runs().any(|(s, style)| s.contains("notice") && style.contains(mail_reader_document::InlineStyle::BOLD)));
    f.exec(c"UPDATE message_parts SET data=CAST('<script>not visible</script>' AS BLOB) WHERE id=82");
    assert_eq!(store.read_scene(1,10).unwrap().text, "Human fallback.");
    let active = std::cell::Cell::new(true);
    let canceled = store.read_body_while(1,10,
        || if active.get() { Ok(()) } else { Err("canceled".into()) }, |p| {
            assert_eq!(p.kind, ReaderKind::Html);
            active.set(false);
            crate::reader::project(p)
        });
    assert_eq!(canceled.unwrap_err(), "canceled");
    for (damage, restore) in [
        (c"UPDATE message_parts SET encoding='bad' WHERE id=81", c"UPDATE message_parts SET encoding='7bit' WHERE id=81"),
        (c"UPDATE message_parts SET data=x'200a09' WHERE id=81", c"UPDATE message_parts SET data=x'41' WHERE id=81"),
        (c"UPDATE message_parts SET data_location=0 WHERE id=80", c"UPDATE message_parts SET data_location=3 WHERE id=80"),
        (c"UPDATE message_parts SET data_location='3garbage' WHERE id=20", c"UPDATE message_parts SET data_location=3 WHERE id=20"),
        (c"UPDATE message_parts SET header='Content-Disposition: attachment' WHERE id=80", c"UPDATE message_parts SET header=NULL WHERE id=80"),
        (c"UPDATE message_parts SET seq=1 WHERE id=50", c"UPDATE message_parts SET seq=4 WHERE id=50"),
        (c"UPDATE message_parts SET parent=30 WHERE id=80", c"UPDATE message_parts SET parent=20 WHERE id=80"),
    ] {
        f.exec(damage);
        assert!(store.read_scene(1,10).is_err(), "{damage:?}");
        assert!(store.read_scene_with_cids(1,10).is_err());
        f.exec(restore);
    }
    f.exec(c"DELETE FROM message_parts WHERE id IN (30,31,50)");
    assert!(store.read_scene(1,10).is_err(), "a lone child is not a complete report");
}

#[test]
fn selected_reader_decodes_numbered_jis_after_stored_transfer() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET charset='IsO-2022-Jp-0042',encoding='base64',
        data=CAST('GyRCJCIbKEI=' AS BLOB) WHERE id=20");
    let store = Store::open(&f.path()).unwrap();
    let (scene, _) = store.read_scene_with_cids(1, 10).unwrap();
    assert_eq!(scene.text, "あ");
}

#[test]
fn nested_alternative_uses_html_then_plain_only_if_decode_fails() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='multipart/mixed',data=NULL WHERE id=20;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,data_location,data,header,encoding) VALUES
        (21,20,20,1,'multipart/alternative',0,NULL,NULL,NULL),
        (22,20,21,2,'text/plain',1,x'616263',NULL,'7bit'),
        (23,20,21,3,'text/html',1,x'2b423d3d',CAST('Content-Type: text/html;
            charset=\"windows-1252\"' AS BLOB),'base64'),
        (24,20,20,4,'text/html',1,x'30',NULL,'7bit');");
    let store = Store::open(&f.path()).unwrap();
    let mut count = 0;
    store
        .read_body(1, 10, |p| {
            count += 1;
            assert_eq!(
                (
                    p.kind,
                    p.charset.as_str(),
                    p.encoding.as_str(),
                    p.bytes.as_slice()
                ),
                (
                    ReaderKind::Html,
                    "windows-1252",
                    "base64",
                    b"+B==".as_slice()
                )
            );
            Ok(())
        })
        .unwrap();
    assert_eq!(count, 1);
    let mut seen = Vec::new();
    let body = store
        .read_body(1, 10, |p| {
            seen.push(p.kind);
            if p.kind == ReaderKind::Html {
                Err("decoding failed".into())
            } else {
                Ok(p.bytes)
            }
        })
        .unwrap();
    assert_eq!(body, b"abc");
    assert_eq!(seen, [ReaderKind::Html, ReaderKind::Plain]);
    // A genuine render failure tries plain text, but not after a newer selection.
    let active = std::cell::Cell::new(true);
    let stopped = store.read_body_while(1, 10,
        || if active.get() { Ok(()) } else { Err("canceled".into()) },
        |p| {
            assert_eq!(p.kind, ReaderKind::Html, "fallback was materialized and rendered");
            active.set(false);
            Err::<(), _>("decoding failed".into())
        });
    assert_eq!(stopped.unwrap_err(), "canceled");
    f.exec(
        c"UPDATE message_parts SET header=CAST('Content-Disposition:
         attachment' AS BLOB) WHERE id=21",
    );
    assert!(store.read_body(1, 10, Ok).is_err());
}

#[test]
fn related_start_resolves_numeric_profile_file_not_another_html_part() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='multipart/related',data=NULL,
        header='Content-Type: multipart/related; boundary=\"a;b\"; start=\"<selected>\"' WHERE id=20;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,content_id,data_location,data) VALUES
        (21,20,20,1,'text/html','other',1,x'30'),(22,20,20,2,'text/html','<selected>',2,NULL);");
    let store = Store::open(&f.path()).unwrap();
    assert!(store.read_body(1, 10, Ok).is_err());
    assert!(!store.1.exists());
    fs::create_dir(&store.1).unwrap();
    let path = store.1.join("22");
    fs::write(&path, b"<p>Selected</p>").unwrap();
    assert_eq!(
        store.read_body(1, 10, |p| Ok(p.bytes)).unwrap(),
        b"<p>Selected</p>"
    );
    fs::OpenOptions::new()
        .write(true)
        .open(&path)
        .unwrap()
        .set_len(MAX_WIRE as u64 + 1)
        .unwrap();
    assert!(store.read_body(1, 10, Ok).is_err());
    #[cfg(unix)]
    {
        fs::remove_file(&path).unwrap();
        let sibling = store.1.join("23");
        fs::write(&sibling, b"Synthetic sibling").unwrap();
        std::os::unix::fs::symlink(&sibling, &path).unwrap();
        assert!(store.read_body(1, 10, Ok).is_err());
    }
}

#[test]
fn folder_identity_visibility_and_encryption_are_checked_before_reading_parts() {
    let f = Fixture::new();
    f.populate();
    let store = Store::open(&f.path()).unwrap();
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=10");
    assert!(store.read_body(1, 10, Ok).is_err());
    assert_eq!(
        store.read_body(2, 10, |p| Ok(p.bytes)).unwrap(),
        b"Fixture body."
    );
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2");
    assert!(store.read_body(2, 10, Ok).is_err());
    f.exec(c"UPDATE folders SET visible=1 WHERE id=2; UPDATE messages SET encryption_type='pgp' WHERE id=10");
    assert!(store.read_body(2, 10, Ok).is_err());
}

#[test]
fn stored_reader_does_not_decode_under_a_conflicting_last_charset() {
    let f = Fixture::new();
    f.populate();
    let store = Store::open(&f.path()).unwrap();
    f.exec(c"UPDATE message_parts SET header='Content-Type: text/plain; charset=UTF-8;
        charset=\"utf-8\"',charset='iso-8859-1' WHERE id=20");
    assert_eq!(store.read_body(1, 10, |p| Ok(p.charset)).unwrap(), "utf-8");
    f.exec(c"UPDATE message_parts SET header='Content-Type: text/plain; charset=UTF-8;
        charset=windows-1252' WHERE id=20");
    assert!(store.read_body::<()>(1, 10, |_| panic!("must not render conflicting text")).is_err());
}

#[test]
fn stored_plain_part_uses_unquoted_charset_before_comparing_duplicates() {
    let f = Fixture::new();
    f.populate();
    let store = Store::open(&f.path()).unwrap();
    f.exec(cr#"UPDATE message_parts SET header='Content-Type: text/plain; charset="ISO-8859\-1"; charset=iso-8859-1',
        charset=NULL,data=x'436166e9' WHERE id=20"#);
    assert_eq!(store.reader_text(1, 10).unwrap(), "Café");
    f.exec(cr#"UPDATE message_parts SET header='Content-Type: text/plain; charset="ISO-8859\-1"; charset=utf-8' WHERE id=20"#);
    assert!(store.read_scene(1, 10).is_err());
}
