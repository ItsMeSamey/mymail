use mail_reader_document::ReaderDocument;
use crate::{
    body_decode,
    store::{ReaderKind, ReaderPart, Store},
};

pub fn read_scene(store: &Store, folder: i64, id: i64) -> Result<ReaderDocument, String> {
    store.read_body(folder, id, project)
}

pub(crate) fn project(part: ReaderPart) -> Result<ReaderDocument, String> {
    project_while(part, || Ok(()))
}

pub(crate) fn project_while(part: ReaderPart, check: impl Fn() -> Result<(), String>)
    -> Result<ReaderDocument, String> {
    check()?;
    let decoded = body_decode::decode_owned(&part.encoding, &part.charset, matches!(part.kind, ReaderKind::Html), part.bytes)
        .map_err(|_| "Could not decode the stored message body.".to_owned())?;
    check()?;
    let scene = match part.kind {
        ReaderKind::Plain => ReaderDocument::from_plain_owned(decoded),
        ReaderKind::Flowed { del_sp } => {
            let text = crate::flowed::reconstruct(decoded, del_sp);
            check()?;
            ReaderDocument::from_plain_owned(text)
        }
        ReaderKind::Html => {
            let scene = ReaderDocument::from_html_with_image_label(&decoded, crate::catalog::reader_image_label())
                .map_err(str::to_owned)?;
            if scene.text.is_empty() {
                return Err("This HTML body has no readable text.".into());
            }
            scene
        }
    };
    if part.require_readable && scene.text.trim().is_empty() {
        return Err("This message body has no readable text.".into());
    }
    Ok(scene)
}

#[cfg(test)]
mod tests {
    use super::*;
    use mail_reader_document::InlineStyle;

    fn body(kind: ReaderKind, encoding: &str, bytes: &[u8]) -> ReaderPart {
        ReaderPart { kind, require_readable: false, charset: "utf-8".into(), encoding: encoding.into(), bytes: bytes.to_vec() }
    }

    #[test]
    fn decodes_transfer_before_projecting_markup_and_uses_native_semantics() {
        let doc = project(body(ReaderKind::Html, "quoted-printable",
            b"<p>Hi <b>caf=C3=A9</b> &amp; tea</p>")).unwrap();
        assert_eq!(doc.text, "Hi café & tea");
        assert!(doc.runs().any(|(s, style)| s.contains("café") && style.contains(InlineStyle::BOLD)));
    }

    #[test]
    fn cancellation_short_circuits_failing_transfer_and_unreadable_projection() {
        use std::cell::Cell;
        // Both inputs fail in the stage which cancellation must skip. Moving the
        // checkpoint after that stage returns the codec/projector error instead.
        for (encoding, bytes, allowed) in [
            ("base64", b"!!!!".as_slice(), 0),
            ("7bit", b"<script>hidden</script>".as_slice(), 1),
        ] {
            let checks = Cell::new(0);
            let error = project_while(body(ReaderKind::Html, encoding, bytes), || {
                let n = checks.get();
                checks.set(n + 1);
                if n < allowed { Ok(()) } else { Err("canceled".into()) }
            }).unwrap_err();
            assert_eq!(error, "canceled");
            assert_eq!(checks.get(), allowed + 1);
        }
    }

    #[test]
    fn unnamed_inline_image_projects_the_desktop_catalog_label() {
        let scene = project(body(ReaderKind::Html, "7bit", b"<img src='cid:logo'>")).unwrap();
        let [slot] = scene.inline_cids.as_slice() else { panic!("Expected one inline image"); };
        assert_eq!(&scene.text[slot.at + 1..slot.label_end], crate::catalog::reader_image_label());
    }

    #[test]
    fn plain_html_looking_text_is_never_parsed() {
        assert_eq!(project(body(ReaderKind::Plain, "7bit", b"<br>\r\n x")).unwrap().text,
                   "<br>\n x");
    }

    #[test]
    fn undisplayable_html_requests_an_alternative_not_markup_or_a_preview() {
        assert!(project(body(ReaderKind::Html, "7bit", b"<script>privateSnippet()</script>")).is_err());
    }
}
