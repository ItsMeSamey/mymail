use super::*;
use crate::tests::Fixture;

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
