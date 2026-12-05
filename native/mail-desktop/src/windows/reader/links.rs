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

fn collect(doc: &ReaderDocument, order: impl Iterator<Item = usize>) -> Vec<NativeLink> {
    let mut valid = order
        .filter_map(|i| {
            let link = &doc.links[i];
            (link.start < link.end && doc.text.get(link.start..link.end).is_some())
                .then_some((link.start, link.end, i))
        })
        .peekable();
    let mut result = Vec::new();
    let mut cursor = 0;
    let mut cp = 0usize;
    let mut cr = false;
    let mut position = |end| {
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
    };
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

#[cfg(test)]
mod tests {
    use super::*;
    use mail_reader_document::ReaderLink;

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
