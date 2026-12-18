//! Desktop uses the portable whole-field recipient focus policy.
pub(super) use mail_backend::compose_recipients::complete_recipient_field;

#[cfg(test)]
mod tests {
    use super::complete_recipient_field as complete;

    #[test]
    fn complete_labels_comments_and_lists_match_the_android_recipient_examples() {
        for label in ["Alice", "名 前", "😀 très", r#""Last, First""#, r#""D\"oe; Lee""#,
            r#""@lab""#, r"Alex (outer(inner\) tail))"] {
            for comment in ["", " (x)", r" (a\)b(c))"] {
                let first = format!("{label} <one@example.org>{comment}");
                assert!(complete(&first), "{first:?}");
                for sep in [", ", "; ", ","] {
                    assert!(complete(&format!("{first}{sep}two@example.org")), "{first:?}");
                }
            }
        }
        let long = format!("A ({}) <one@example.org>", "x".repeat(90_000));
        assert!(complete(&long));
    }

    #[test]
    fn formatting_never_hides_pending_or_ambiguous_text() {
        for field in ["one@example.org,", "one@example.org, unfinished",
            "one@example.org, Name <other@", "one@example.org,,two@example.org",
            "Alice <one@example.org", "A <one@example.org> tail",
            "one@example.org <two@example.org>", "one@example.org (unclosed",
            "Zoë <nön@example.org>", "A <one@example.org>\r\n",
            "\u{85}A <one@example.org>", "A <one@example.org>\u{2028}",
            r#""pending <one@example.org>"#, r#"A <"a>b"@example.org>"#] {
            assert!(!complete(field), "{field:?}");
        }
    }
}
