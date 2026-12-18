//! Native hosts attach pixels only to explicit reserved cells of the same
//! projection. The visible alt text is never moved or reconstructed.
use mail_reader_document::ReaderDocument;

pub(crate) const MAX_CELLS: usize = 4;

#[derive(Clone, Copy)]
pub(crate) struct Cell<'a> {
    pub(crate) at: usize,
    pub(crate) cid: &'a str,
    pub(crate) label: &'a str,
}

pub(crate) fn caption(text: &str, at: usize, end: usize) -> Option<&str> {
    let value = text.get(at..end)?.strip_prefix(' ')?;
    (value.len() <= 512 && !value.trim().is_empty() && !value.contains('\0')).then_some(value)
}

/// Validate the whole descriptor before either host touches a native buffer.
/// Preserve occurrence indexes when a cell belongs to a link rather than an
/// image. A repeated CID can still afford multiple independent cells.
pub(crate) fn plan(doc: &ReaderDocument) -> Option<[Option<Cell<'_>>; MAX_CELLS]> {
    if doc.inline_cids.len() > MAX_CELLS { return None; }
    let mut cells = [None; MAX_CELLS];
    let mut after_caption = 0;
    for (out, image) in cells.iter_mut().zip(&doc.inline_cids) {
        let label = caption(&doc.text, image.at, image.label_end)?;
        if image.at < after_caption || image.cid.is_empty() || image.cid.len() > 256 { return None; }
        after_caption = image.label_end;
        if !doc.links.iter().any(|link| link.start <= image.at && image.at < link.end) {
            *out = Some(Cell { at: image.at, cid: &image.cid, label });
        }
    }
    Some(cells)
}

#[cfg(test)]
mod tests {
    use super::*;
    use mail_reader_document::{InlineCid, ReaderLink};

    #[test]
    fn repeated_pictures_keep_native_caption_and_slot_when_another_cell_is_linked() {
        let mut doc = ReaderDocument { text: " קישור 📨  חלון 123".into(), ..Default::default() };
        let second = doc.text.find(" חלון").unwrap();
        for (at, label_end) in [(0, second - 1), (second, doc.text.len())] {
            doc.inline_cids.push(InlineCid { at, label_end, cid: "same".into() });
        }
        let [first, second_cell, ..] = plan(&doc).unwrap();
        assert_eq!(first.unwrap().label, "קישור 📨");
        assert_eq!(second_cell.unwrap().label, "חלון 123");
        doc.links.push(ReaderLink { start: 0, end: 1, target: "https://example.invalid/".into() });
        let [first, second_cell, ..] = plan(&doc).unwrap();
        assert!(first.is_none());
        assert_eq!(second_cell.unwrap().at, second);
        assert_eq!(second_cell.unwrap().cid, "same");
    }

    #[test]
    fn malformed_ranges_reject_the_entire_image_plan_but_not_the_visible_text() {
        let mut doc = ReaderDocument { text: " é \0 界".into(), ..Default::default() };
        let slot = |at, label_end, cid: &str| InlineCid { at, label_end, cid: cid.into() };
        for bad in [slot(0, 2, "x"), slot(3, 5, "x"), slot(usize::MAX, 4, "x"), slot(0, 3, "")] {
            doc.inline_cids = vec![bad];
            assert!(plan(&doc).is_none());
        }
        doc.inline_cids = vec![slot(0, 3, "x"), slot(0, 3, "x")];
        assert!(plan(&doc).is_none());
        doc.inline_cids = (0..5).map(|_| slot(0, 3, "x")).collect();
        assert!(plan(&doc).is_none());
        assert_eq!(doc.text, " é \0 界");
    }
}
