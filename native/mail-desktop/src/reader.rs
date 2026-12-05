use mail_reader_document::ReaderDocument;
use crate::{
    body_decode,
    store::{ReaderKind, ReaderPart, Store},
};

pub fn read_scene(store: &Store, folder: i64, id: i64) -> Result<ReaderDocument, String> {
    store.read_body(folder, id, project)
}

fn project(part: ReaderPart) -> Result<ReaderDocument, String> {
    let decoded = body_decode::decode_owned(&part.encoding, &part.charset, part.bytes)
        .map_err(|_| "Could not decode the stored message body.".to_owned())?;
    match part.kind {
        ReaderKind::Plain => Ok(ReaderDocument::from_plain_owned(decoded)),
        ReaderKind::Html => {
            let scene = ReaderDocument::from_html(&decoded).map_err(str::to_owned)?;
            if scene.text.is_empty() {
                return Err("This HTML body has no readable text.".into());
            }
            Ok(scene)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use mail_reader_document::InlineStyle;

    fn body(kind: ReaderKind, encoding: &str, bytes: &[u8]) -> ReaderPart {
        ReaderPart { kind, charset: "utf-8".into(), encoding: encoding.into(), bytes: bytes.to_vec() }
    }

    #[test]
    fn decodes_transfer_before_projecting_markup_and_uses_native_semantics() {
        let doc = project(body(ReaderKind::Html, "quoted-printable",
            b"<p>Hi <b>caf=C3=A9</b> &amp; tea</p>")).unwrap();
        assert_eq!(doc.text, "Hi café & tea");
        assert!(doc.runs().any(|(s, style)| s.contains("café") && style.contains(InlineStyle::BOLD)));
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
