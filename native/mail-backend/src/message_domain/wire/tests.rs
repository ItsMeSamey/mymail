use super::{parse, Body, Config, MemoryFactory, Message, Part, PartId, Slice};
use alloc::vec::Vec;

fn message(raw: &[u8]) -> Message<Vec<u8>> {
    parse(&mut Slice::new(raw), &mut MemoryFactory::new(16 * 1024), Config::default())
        .expect("MIME fixture parses")
}

fn leaf(part: &Part<Vec<u8>>) -> &[u8] {
    match &part.body {
        Body::Leaf(body) => body,
        _ => panic!("expected a materialized leaf"),
    }
}

#[test]
fn slice_retains_transfer_encoded_bytes_and_ordered_duplicate_headers() {
    let raw = b"X-Repeat: first\r\nContent-Transfer-Encoding: base64\r\nx-repeat: second\r\n folded\r\n\r\nYWJj\r\n";
    let parsed = message(raw);
    assert!(parsed.framing_complete);
    assert_eq!(parsed.parts.len(), 1);
    let root = &parsed.parts[0];
    assert_eq!(root.parent, None);
    assert_eq!(root.descriptor.media_type, "text/plain");
    assert_eq!(root.descriptor.encoding, "base64");
    assert_eq!(leaf(root), b"YWJj\r\n");

    let headers = root.headers.fields();
    assert_eq!(headers.len(), 3);
    assert_eq!((headers[0].name(), headers[0].text()), ("X-Repeat", Some("first")));
    assert_eq!(headers[1].name(), "Content-Transfer-Encoding");
    assert_eq!((headers[2].name(), headers[2].text()), ("x-repeat", Some("second folded")));
    assert_eq!(root.headers.first("x-repeat").and_then(|field| field.text()), Some("first"));
    assert_eq!(root.raw_header.as_slice(), &raw[..raw.len() - b"\r\nYWJj\r\n".len()]);
}

#[test]
fn nested_digest_defaults_to_an_encapsulated_message_and_keeps_parent_order() {
    let raw = b"Content-Type: multipart/mixed; boundary=outer\r\n\r\n\
        outer preamble\r\n--outer\r\nContent-Type: multipart/digest; boundary=e\r\n\r\n\
        --e\r\n\r\nSubject: inside\r\n\r\nmember body\r\n--e--\r\n\
        --outer\r\n\r\nafter digest\r\n--outer--\r\nouter epilogue";
    let parsed = message(raw);
    assert!(parsed.framing_complete);
    assert_eq!(parsed.parts.len(), 5);

    let Body::Multipart { boundary, preamble, epilogue, children } = &parsed.parts[0].body else {
        panic!("expected root multipart");
    };
    assert_eq!(boundary, "outer");
    assert_eq!(preamble.as_deref(), Some(b"outer preamble".as_slice()));
    assert_eq!(epilogue.as_deref(), Some(b"outer epilogue".as_slice()));
    assert_eq!(children.as_slice(), &[PartId(1), PartId(4)]);

    let digest = &parsed.parts[1];
    assert_eq!(digest.parent, Some(PartId(0)));
    assert_eq!(digest.descriptor.media_type, "multipart/digest");
    let Body::Multipart { children, .. } = &digest.body else { panic!("expected digest"); };
    assert_eq!(children.as_slice(), &[PartId(2)]);

    let wrapper = &parsed.parts[2];
    assert_eq!(wrapper.parent, Some(PartId(1)));
    assert_eq!(wrapper.descriptor.media_type, "message/rfc822");
    assert!(matches!(&wrapper.body, Body::Message(PartId(3))));
    let nested = &parsed.parts[3];
    assert_eq!(nested.parent, Some(PartId(2)));
    assert_eq!(nested.headers.first("Subject").and_then(|field| field.text()), Some("inside"));
    assert_eq!(leaf(nested), b"member body");
    assert_eq!(parsed.parts[4].parent, Some(PartId(0)));
    assert_eq!(leaf(&parsed.parts[4]), b"after digest");
}

#[test]
fn eof_without_a_closing_boundary_keeps_the_real_child_but_marks_framing_incomplete() {
    let parsed = message(b"Content-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\n\r\nreal\r\n");
    assert!(!parsed.framing_complete);
    assert_eq!(parsed.parts.len(), 2);
    let Body::Multipart { epilogue, children, .. } = &parsed.parts[0].body else {
        panic!("expected the partially framed multipart");
    };
    assert!(epilogue.is_none());
    assert_eq!(children.as_slice(), &[PartId(1)]);
    assert_eq!(leaf(&parsed.parts[1]), b"real\r\n");
}

#[test]
fn empty_leaf_is_present_but_an_empty_multipart_is_not_a_leaf() {
    let plain = message(b"Content-Type: text/plain\r\n\r\n");
    assert!(plain.framing_complete);
    assert!(leaf(&plain.parts[0]).is_empty());

    let closed = message(b"Content-Type: multipart/mixed; boundary=b\r\n\r\n--b--");
    assert!(closed.framing_complete);
    assert!(matches!(&closed.parts[0].body, Body::Missing));

    let with_epilogue = message(b"Content-Type: multipart/mixed; boundary=b\r\n\r\n--b--\r\ntrailer");
    assert!(with_epilogue.framing_complete);
    let Body::Multipart { children, epilogue, .. } = &with_epilogue.parts[0].body else {
        panic!("expected the multipart with a present epilogue");
    };
    assert!(children.is_empty());
    assert_eq!(epilogue.as_deref(), Some(b"trailer".as_slice()));
}

#[test]
fn opening_delimiter_at_eof_does_not_allocate_a_phantom_child() {
    let no_child = message(b"Content-Type: multipart/mixed; boundary=b\r\n\r\n--b");
    assert!(!no_child.framing_complete);
    assert_eq!(no_child.parts.len(), 1);
    assert!(matches!(&no_child.parts[0].body, Body::Missing));

    let one_child = message(b"Content-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\n\r\nreal\r\n--b");
    assert!(!one_child.framing_complete);
    assert_eq!(one_child.parts.len(), 2);
    let Body::Multipart { children, .. } = &one_child.parts[0].body else {
        panic!("expected the multipart with one real child");
    };
    assert_eq!(children.as_slice(), &[PartId(1)]);
    assert_eq!(leaf(&one_child.parts[1]), b"real");
}

#[test]
fn missing_boundary_parameter_leaves_the_body_opaque() {
    let parsed = message(b"Content-Type: multipart/mixed\r\n\r\n--b\r\nnot an admitted child");
    assert_eq!(parsed.parts.len(), 1);
    assert!(parsed.parts[0].descriptor.boundary.is_none());
    assert_eq!(leaf(&parsed.parts[0]), b"--b\r\nnot an admitted child");
}
