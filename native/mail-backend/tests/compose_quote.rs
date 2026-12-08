use mail_backend::compose_quote::{html_insertion, plain_reply_text, prefix_quote, HtmlWrapper, LineRules};

fn units(text: &str) -> Vec<u16> {
    text.encode_utf16().collect()
}

#[test]
fn prefix_preserves_crlf_stuffing_and_literal_prefix() {
    let rules = LineRules { prefix_empty: false, vertical_breaks: false };
    let source = units(".a\r\n >b\n\r\u{85}\u{2028}\u{2029}x\n");
    let result = prefix_quote(&units("كتب:"), &source, &units("$1\\"), rules).unwrap();
    assert_eq!(result, units("كتب:\r\n$1\\.a\r\n$1\\ >b\n$1\\\r$1\\\u{85}$1\\\u{2028}$1\\\u{2029}$1\\x\n"));
    assert_eq!(prefix_quote(&[], &[], &[62], rules).unwrap(), units("\r\n"));
    let icu = LineRules { prefix_empty: true, vertical_breaks: true };
    assert_eq!(prefix_quote(&[], &[], &[62], icu).unwrap(), units("\r\n>"));
    assert_eq!(prefix_quote(&[], &[11, 12, 0xd800], &[62], icu).unwrap(),
               [13, 10, 62, 11, 62, 12, 62, 0xd800]);
}

#[test]
fn html_keeps_utf16_offsets_and_original_tag_precedence() {
    for (html, unicode, expected) in [
        ("", false, (HtmlWrapper::None, 0, 0)),
        ("😀<hTmL>!", false, (HtmlWrapper::AddHead, 8, 9)),
        ("<body x=<HEAD>>🙂</body></html></BODY>", false, (HtmlWrapper::None, 14, 31)),
        ("</body><html>", false, (HtmlWrapper::AddHead, 13, 0)),
        ("</html>..", false, (HtmlWrapper::Fragment, 0, 9)),
        ("<body\u{2003}>!", true, (HtmlWrapper::None, 7, 8)),
        ("<body\u{2003}>!", false, (HtmlWrapper::Fragment, 0, 8)),
    ] {
        assert_eq!(html_insertion(&units(html), unicode), expected, "{html}");
    }
}

#[test]
fn strips_only_a_complete_unquoted_separator_line() {
    for (input, quote) in [
        ("✓📨\n\n-- \n署名\n-- \nlater", "✓📨\n\n"),
        ("\n-- \n", "\n"),
        ("-- \nfirst", "-- \nfirst"),
        ("body\n-- ", "body\n-- "),
        ("body\n--\nfooter", "body\n--\nfooter"),
        ("body\n> -- \nquoted", "body\n> -- \nquoted"),
        ("body\n--\u{a0}\nfooter", "body\n--\u{a0}\nfooter"),
        ("body\n -- \nfooter", "body\n -- \nfooter"),
    ] {
        assert_eq!(plain_reply_text(input), quote);
    }
}
