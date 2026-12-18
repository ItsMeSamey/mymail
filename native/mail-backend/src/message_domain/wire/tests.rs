use super::{parse, Body, Config, MemoryFactory, Message, Part, PartId, Slice};
use alloc::vec::Vec;

#[test]
fn stored_transfer_count_and_copy_use_the_same_policy() {
    for (encoding, raw, plain) in [
        ("base64", b"S!G V\nsbG8=ignored".as_slice(), b"Hello".as_slice()),
        ("quoted-printable", b"=41=\r\n B  \nC", b"A B\r\nC"),
        ("unrecognized", b"=\r\n", b"=\r\n"),
    ] {
        let mut bytes = Vec::new();
        let size = super::copy_decoded(&mut Slice::new(raw), encoding, 16, |part| {
            bytes.extend_from_slice(part);
            Ok::<(), ()>(())
        }).unwrap();
        assert_eq!(bytes.as_slice(), plain);
        assert_eq!(size, plain.len() as u64);
        assert_eq!(super::decoded_size(&mut Slice::new(raw), encoding), Ok(size));
    }
}

#[test]
fn stored_transfer_propagates_sink_errors_and_caps_undecided_spaces() {
    let result = super::copy_decoded(&mut Slice::new(b"Zg=="), "base64", 16, |_| Err(42));
    assert_eq!(result, Err(super::Error::Factory(42)));
    let result = super::copy_decoded(&mut Slice::new(b"   x"), "quoted-printable", 2, |_| Ok::<(), ()>(()));
    assert_eq!(result, Err(super::Error::Resource));
}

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

#[test]
fn raw_header_projection_preserves_name_comments_folds_and_skipped_lines() {
    let parsed = message(b"From : one\nX(test:ignored): a\r\n b\r\nbroken\nX: \xff\n\ntext");
    let mut raw = Vec::new();
    parsed.parts[0].visit_raw_fields(|name, bytes| {
        raw.push((alloc::string::String::from(name), bytes.to_vec()));
        Ok(())
    }).unwrap();
    assert_eq!(raw.len(), 3);
    assert_eq!(raw[0].0, "From");
    assert_eq!(raw[0].1, b"From : one");
    assert_eq!(raw[1].0, "X");
    assert_eq!(raw[1].1, b"X(test:ignored): a\r\n b");
    assert_eq!(raw[2].1, b"X: \xff");
}

#[test]
fn stored_headers_keep_bare_folds_and_do_not_recurse_into_payload() {
    let mut source = Slice::new(b"Subject: a\n b\nContent-Type: message/rfc822\n\nSubject: nested\n\nbody");
    let mut fields = Vec::new();
    super::visit_stored_headers(&mut source, |_, bytes| {
        fields.push(bytes.to_vec());
        Ok(())
    }).unwrap();
    assert_eq!(fields.len(), 2);
    assert_eq!(fields[0], b"Subject: a\n b");
}

#[test]
fn stored_projection_matches_full_header_materialization_without_eol_normalization() {
    for input in [
        b":empty\r\nX(co:l): \xff\r\n\tfold\nbroken\nFrom  : ok\nX: \0\n\nignored".as_slice(),
        b"X: a\r\r\nX: b\n trailing\r",
        b"X: duplicate\nx: duplicate\nY (c) : end",
    ] {
        let mut limits = Config::default();
        let block = super::headers::read(
            &mut Slice::new(input), &mut limits.max_header_bytes, &mut limits.max_fields,
        ).unwrap();
        let mut expected = Vec::new();
        block.headers.visit_records(&block.raw, |name, raw| {
            expected.push((name.as_bytes().to_vec(), raw.to_vec()));
            Ok(())
        }).unwrap();
        let mut actual = Vec::new();
        super::visit_stored_headers(&mut Slice::new(input), |name, raw| {
            actual.push((name.as_bytes().to_vec(), raw.to_vec()));
            Ok(())
        }).unwrap();
        assert_eq!(actual, expected);
    }
}

#[test]
fn stored_projection_validates_the_whole_budget_before_callbacks() {
    let mut calls = 0;
    let limits = Config::default();
    let fields = b"X:\n".repeat(limits.max_fields + 1);
    let mut bytes = b"X:\nY:".to_vec();
    bytes.resize(limits.max_header_bytes + 2, b'b'); // one byte over, excluding the LF
    for input in [&fields, &bytes] {
        assert!(super::visit_stored_headers(&mut Slice::new(input), |_, _| {
            calls += 1;
            Ok(())
        }).is_err());
        assert_eq!(calls, 0);
    }
    bytes.pop();
    super::visit_stored_headers(&mut Slice::new(&bytes), |_, raw| {
        calls += 1;
        if calls == 2 { assert_eq!(raw.len(), limits.max_header_bytes - 2); }
        Ok(())
    }).unwrap();
    assert_eq!(calls, 2);
    calls = 0;
    assert!(super::visit_stored_headers(&mut Slice::new(b"X:\nY:\nZ:\n"), |_, _| {
        calls += 1;
        Err(())
    }).is_err());
    assert_eq!(calls, 1);
}

#[test]
fn attachment_profile_keeps_an_attached_message_opaque_but_not_inline_siblings() {
    let mut source = Slice::new(b"Content-Type: multipart/mixed; boundary=b\n\n\
        --b\nContent-Disposition: attachment\nContent-Type: message/rfc822\n\nSubject: first\n\none\n\
        --b\nContent-Type: message/rfc822\n\nSubject: second\n\ntwo\n--b--");
    let profile = Config { recursion: super::Recursion::ExceptAttachedMessages, ..Config::default() };
    let parsed = parse(&mut source, &mut MemoryFactory::new(16384), profile).unwrap();
    assert_eq!(leaf(&parsed.parts[1]), b"Subject: first\r\n\r\none");
    assert!(matches!(parsed.parts[2].body, Body::Message(PartId(3))));
    assert_eq!(leaf(&parsed.parts[3]), b"two");
    let mut empty = Slice::new(b"Content-Type: multipart/mixed; boundary=x\n\n--x--");
    let parsed = parse(&mut empty, &mut MemoryFactory::new(1024), profile).unwrap();
    assert!(matches!(parsed.parts[0].body, Body::Multipart { .. }));
}

#[test]
fn spans_never_bypass_eol_or_a_nested_delimiter() {
    struct Short<'a> { rest: &'a [u8], chunk: usize }
    impl super::Read for Short<'_> {
        type Error = ();
        fn read(&mut self, out: &mut [u8]) -> Result<usize, ()> {
            let n = self.chunk.min(out.len()).min(self.rest.len());
            out[..n].copy_from_slice(&self.rest[..n]);
            self.rest = &self.rest[n..];
            Ok(n)
        }
    }
    for eol in [b"\r\n".as_slice(), b"\r", b"\n"] {
        let line = alloc::vec![b'x'; 8195];
        let raw = [
            b"Content-Type: multipart/mixed; boundary=outer".as_slice(), b"", b"--outer",
            b"Content-Type: multipart/mixed; boundary=in", b"", b"--in", b"",
            &line, b"--inX", b"--outer-", b"--in--", b"--outer", b"", b"sibling", b"--outer--",
        ].join(eol);
        for chunk in [1, 2, 5, 257, 8192] {
            let mut source = Short { rest: &raw, chunk };
            let parsed = parse(&mut source, &mut MemoryFactory::new(16 * 1024), Config::default()).unwrap();
            assert!(parsed.framing_complete);
            assert_eq!(leaf(&parsed.parts[2]), [line.as_slice(), b"\r\n--inX\r\n--outer-"].concat());
            assert_eq!(leaf(&parsed.parts[3]), b"sibling");
        }
    }
}

#[test]
fn spans_preserve_delayed_errors_after_normalized_output() {
    use super::{input::{Buffered, Eol, Failure}, Read};
    struct Late(bool);
    impl Read for Late {
        type Error = ();
        fn read(&mut self, out: &mut [u8]) -> Result<usize, ()> {
            if self.0 { return Err(()); }
            self.0 = true;
            out[..5].copy_from_slice(b"\rtext");
            Ok(5)
        }
    }
    let mut source = Late(false);
    let mut buffered = Buffered::new(&mut source).ok().unwrap();
    let mut input = Eol::new(&mut buffered);
    let mut out = [0; 12];
    assert!(matches!(input.read(&mut out), Ok(6)));
    assert_eq!(&out[..6], b"\r\ntext");
    assert!(matches!(input.read(&mut out), Err(Failure::Source(()))));
}

#[test]
fn stored_spans_match_the_streaming_admission_and_exact_records() {
    fn same(bytes: &[u8]) {
        let mut old = Vec::new();
        let parsed = super::visit_stored_headers(&mut Slice::new(bytes), |name, raw| {
            old.push((alloc::string::String::from(name), Vec::from(raw)));
            Ok(())
        });
        match super::stored_header_spans(bytes) {
            Ok(plan) => {
                assert_eq!(parsed, Ok(()));
                let actual: Vec<_> = plan.into_iter().map(|(name, span)| (name, Vec::from(&bytes[span]))).collect();
                assert_eq!(actual, old);
            }
            Err(()) => { assert_eq!(parsed, Err(())); assert!(old.is_empty()); }
        }
    }

    for bytes in [
        &b""[..],
        b"\r",
        b"\r\r",
        b"\n",
        b" \torphan: folded\r\n\tremainder\r\nX(comment:old): \xed\xa0\x80\nX: \0\xef\xbb\xbf\r",
        b"\rnot-an-eol: line\n:\r\nBad name:\nZ(escaped\\):more): last\n",
        b"X: one\r\nX: two\n\nX: refused as body",
        b"X: one\n\r\n\r\nY: refused as body\n",
    ] {
        same(bytes);
    }

    // At and beyond each framing limit; malformed oversized fields remain skippable.
    let n = super::Config::default().max_header_bytes;
    let mut large = b"X:".to_vec();
    large.resize(n, b'x');
    same(&large);
    large.extend_from_slice(b"x\nAnother: header");
    same(&large);
    large[1] = b' ';
    same(&large);
    let mut many = b":\n".repeat(super::Config::default().max_fields);
    same(&many);
    many.extend_from_slice(b":\n");
    same(&many);
}

#[test]
fn stored_threading_uses_last_admitted_fields_and_no_body_evidence() {
    let bytes = b"References: <earlier>\r\nIn-Reply-To: <earlier>\r\n\
RefERENCES(comment:x): <p>\n  <q>\nIn-Reply-to: <reply>\xed\xa0\x80\n\nReferences: <body>\n";
    let [reply, refs] = super::stored_thread_spans(bytes).unwrap();
    assert_eq!(&bytes[reply.unwrap()], b"In-Reply-to: <reply>\xed\xa0\x80");
    assert_eq!(&bytes[refs.unwrap()], b"RefERENCES(comment:x): <p>\n  <q>");
    assert_eq!(super::stored_thread_spans(b"To: fake@example.invalid\r\n"), Ok([None, None]));
    let mut rejected = b"References: <early>\r\nX:".to_vec();
    rejected.resize(rejected.len() + Config::default().max_header_bytes, b'z');
    assert!(super::stored_thread_spans(&rejected).is_err());
}

#[test]
fn stored_details_take_first_records_in_physical_decode_order() {
    let input = b"From (x:y): first\r\nFROM: second\r\n ignored\r\n: empty-name\r\nX-Skip: skip\r\ndAtE: date\r\nBcc: last\r\n\r\nFrom: body";
    let details = super::stored_detail_spans(input).unwrap();
    let values = details.into_iter().flatten().map(|(slot, span)| (slot, &input[span])).collect::<Vec<_>>();
    assert_eq!(values, [(1, b"y): first".as_slice()), (0, b" date".as_slice()), (6, b" last".as_slice())]);
    let all = super::stored_value_spans(input).unwrap();
    assert_eq!(all.len(), 6);
    assert_eq!(&input[all[1].1.clone()], b" second\r\n ignored");
    let mut oversized = b"X-Skip: ".to_vec();
    oversized.resize(super::Config::default().max_header_bytes + 32, b'x');
    assert!(super::stored_detail_spans(&oversized).is_err());
}
