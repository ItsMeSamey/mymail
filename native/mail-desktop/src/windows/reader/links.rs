use crate::reader_image_slots::{self, Cell, MAX_CELLS};
use mail_reader_document::ReaderDocument;

/// Half-open RichEdit character positions and a reference into the original
/// document's link list. Destinations stay in the document, never in the RTF.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct NativeLink {
    pub(super) start: i32,
    pub(super) end: i32,
    pub(super) index: usize,
}

pub(super) fn native_links(doc: &ReaderDocument) -> Vec<NativeLink> {
    if doc
        .links
        .windows(2)
        .all(|pair| pair[0].start <= pair[1].start)
    {
        collect(doc, 0..doc.links.len())
    } else {
        // The producer emits sorted links. Recover the unambiguous portions of
        // a synthetic/out-of-order document without reordering its owned data.
        let mut order: Vec<_> = (0..doc.links.len()).collect();
        order.sort_unstable_by_key(|&i| doc.links[i].start);
        collect(doc, order.into_iter())
    }
}

/// Call in ascending order, at validated UTF-8 boundaries only.
fn positions(doc: &ReaderDocument) -> impl FnMut(usize) -> Option<i32> + '_ {
    let mut cursor = 0;
    let mut cp = 0usize;
    let mut cr = false;
    move |end| {
        // Each UTF-8 leading byte denotes one UTF-16 code unit (two for
        // a supplementary scalar). RichEdit combines CRLF into one paragraph
        // position, even when two adjoining source ranges split the pair.
        for b in doc.text.as_bytes()[cursor..end].iter().copied() {
            cp += usize::from((b < 0x80 || b >= 0xc0) && !(b == b'\n' && cr));
            cp += usize::from(b >= 0xf0);
            cr = b == b'\r';
        }
        cursor = end;
        // Monotonic and never greater than bytes consumed.
        i32::try_from(cp).ok()
    }
}

fn collect(doc: &ReaderDocument, order: impl Iterator<Item = usize>) -> Vec<NativeLink> {
    let mut valid = order
        .filter_map(|i| {
            let link = &doc.links[i];
            (link.start < link.end && doc.text.get(link.start..link.end).is_some())
                .then_some((link.start, link.end, i))
        })
        .peekable();
    let mut result = Vec::new();
    let mut position = positions(doc);
    while let Some((start, end, index)) = valid.next() {
        let mut tail = end;
        let mut ambiguous = false;
        while let Some(&(_, next_end, _)) = valid.peek().filter(|item| item.0 < tail) {
            ambiguous = true;
            tail = tail.max(next_end);
            valid.next();
        }
        if ambiguous {
            continue;
        }
        let (Some(start), Some(end)) = (position(start), position(end)) else {
            break;
        };
        if start < end {
            result.push(NativeLink { start, end, index });
        }
    }
    result
}

/// Only the one reserved space belongs to an image. Neither the accessible
/// caption nor a destination is copied into this transient binding.
#[derive(Clone, Copy)]
pub(super) struct ImageSlot<'a> {
    pub(super) cell: Cell<'a>,
    pub(super) start: i32,
    pub(super) end: i32,
}

pub(super) fn image_slots(doc: &ReaderDocument) -> Option<[Option<ImageSlot<'_>>; MAX_CELLS]> {
    let mut position = positions(doc);
    let mut slots = [None; MAX_CELLS];
    for (out, cell) in slots.iter_mut().zip(reader_image_slots::plan(doc)?) {
        let Some(cell) = cell else { continue };
        let start = position(cell.at)?;
        let end = start.checked_add(1)?;
        *out = Some(ImageSlot { cell, start, end });
    }
    Some(slots)
}

#[cfg(test)]
mod tests {
    use super::*;
    use mail_reader_document::ReaderLink;

    #[test]
    fn image_markers_preserve_captions_paragraphs_and_adjacent_links() {
        let text = "🙂\r\nL éX 界";
        let mut doc = ReaderDocument { text: text.into(), ..Default::default() };
        for (at, label_end) in [(7, 10), (11, 15)] {
            doc.inline_cids.push(mail_reader_document::InlineCid {
                at, label_end, cid: "local".into(),
            });
        }
        for (start, end) in [(6, 7), (8, 11)] {
            doc.links.push(ReaderLink { start, end, target: "https://example.invalid/".into() });
        }
        let links = native_links(&doc);
        assert_eq!(links.iter().map(|l| (l.start, l.end)).collect::<Vec<_>>(), [(3, 4), (5, 7)]);
        let offsets = |d: &ReaderDocument| image_slots(d).unwrap().map(|slot| slot.map(|s| (s.start, s.end)));
        assert_eq!(offsets(&doc), [Some((4, 5)), Some((7, 8)), None, None]);
        assert_eq!(doc.text, text);
        assert_eq!(native_links(&doc), links);
        doc.links[0].end = 8;
        assert_eq!(offsets(&doc), [None, Some((7, 8)), None, None]);
    }

    #[test]
    fn invalid_markers_never_claim_caption_or_adjacent_text() {
        let mut doc = ReaderDocument { text: " é ".into(), ..Default::default() };
        for (at, label_end) in [(1, 3), (2, 3), (0, 2), (0, 1), (3, 4), (usize::MAX, 3)] {
            doc.inline_cids = vec![mail_reader_document::InlineCid {
                at, label_end, cid: "local".into(),
            }];
            assert!(image_slots(&doc).is_none());
        }
        doc.inline_cids = (0..2).map(|_| mail_reader_document::InlineCid {
            at: 0, label_end: 3, cid: "same".into(),
        }).collect();
        assert!(image_slots(&doc).is_none());
    }

    fn map(text: &str, spans: &[(usize, usize)]) -> Vec<(i32, i32, usize)> {
        let doc = ReaderDocument {
            text: text.into(),
            links: spans
                .iter()
                .map(|&(start, end)| ReaderLink {
                    start,
                    end,
                    target: "https://example.invalid/".into(),
                })
                .collect(),
            ..Default::default()
        };
        native_links(&doc)
            .iter()
            .map(|p| (p.start, p.end, p.index))
            .collect()
    }

    #[test]
    fn preserves_native_offsets_across_emoji_combining_marks_and_paragraphs() {
        let text = "é🙂\r\nA\u{301}\rZ\nend";
        let word = text.find('A').unwrap();
        let suffix = text.find("end").unwrap();
        assert_eq!(
            map(text, &[(2, 6), (word, word + 3), (suffix, text.len())]),
            [(1, 3, 0), (4, 6, 1), (9, 12, 2)]
        );
    }
    #[test]
    fn split_crlf_has_one_native_position_and_adjacent_anchors_stay_distinct() {
        assert_eq!(
            map("a\r\nbc", &[(0, 2), (2, 3), (3, 4), (4, 5)]),
            [(0, 2, 0), (2, 3, 2), (3, 4, 3)]
        );
        assert_eq!(map("a\r\nbc", &[(0, 2), (2, 4)]), [(0, 2, 0), (2, 3, 1)]);
    }
    #[test]
    fn invalid_spans_and_overlap_chains_cannot_steal_a_neighbours_destination() {
        let ranges = [
            (8, 9),
            (2, 4),
            (3, 6),
            (5, 7),
            (0, 2),
            (1, 3),
            (20, 30),
            (9, 9),
            (9, 8),
            (7, 8),
        ];
        assert_eq!(map("é2345678x", &ranges), [(0, 1, 4), (6, 7, 9), (7, 8, 0)]);
    }
}
