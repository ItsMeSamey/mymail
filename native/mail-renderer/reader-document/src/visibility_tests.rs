// The lightweight admission probe must give the same terminal decision as rendering.
use super::ReaderDocument;

type Verdict = Result<(), &'static str>;
const EMPTY: Verdict = Err("No readable message body");
const LIMIT: Verdict = Err("Message exceeds readable view limits");

fn agrees(case: &str, html: &str, expected: Verdict) {
    assert_eq!(ReaderDocument::from_html(html).map(drop), expected, "renderer: {case}");
    assert_eq!(ReaderDocument::check_html(html), expected, "probe: {case}");
}

#[test]
fn omitted_paragraph_end_keeps_following_receipt_sections_visible() {
    for tag in ["div", "section", "h3", "blockquote", "listing", "hr", "menu", "dt"] {
        let tail = format!("<{tag}><a href='https://receipt.invalid/'>注文</a>");
        let explicit = ReaderDocument::from_html(&format!("<p hidden>preheader</p>{tail}")).unwrap();
        let implicit = format!("<p hidden>preheader{tail}");
        agrees(tag, &implicit, Ok(()));
        let doc = ReaderDocument::from_html(&implicit).unwrap();
        assert_eq!(doc, explicit);
        assert_eq!(doc.text, "注文");
        assert_eq!(doc.link_index_at(0), Some(0));
        agrees("hidden outer section", &format!("<section hidden>{implicit}"), EMPTY);
    }
    let explicit = ReaderDocument::from_html("<p style='font-weight:bold'>First</p><div>Second</div>").unwrap();
    let implicit = ReaderDocument::from_html("<p style='font-weight:bold'>First<div>Second</div>").unwrap();
    assert_eq!(implicit, explicit);
    agrees("inline tag does not end a paragraph", "<p hidden>One<span>Two</span>", EMPTY);
}

#[test]
fn inline_display_and_visibility_have_independent_local_winners() {
    for (css, verdict) in [
        ("display:none; display:inline", Ok(())),
        ("display:none!important; display:block", EMPTY),
        ("display:none!important; display:block !IMPORTANT", Ok(())),
        ("display:none; display:made-up", EMPTY),
        ("display:none !not-important", Ok(())),
        ("visibility:collapse; visibility:visible", Ok(())),
        ("visibility:hidden !important; visibility:visible; display:block", EMPTY),
        ("display:none; visibility:visible", EMPTY),
        ("display:block!important; display:none; visibility:hidden; visibility:visible", Ok(())),
    ] {
        agrees(css, &format!("<a style='{css}' href='https://shown.invalid/'>é</a>"), verdict);
    }
    for outer in ["hidden", "aria-hidden='true'", "style='display:none'"] {
        agrees(outer, &format!("<div {outer}><a style='display:inline;visibility:visible'>no</a></div>"), EMPTY);
    }
}

#[test]
fn rendered_unicode_whitespace_is_not_readable_content() {
    for (i, html) in [
        "", "\u{feff}", "\u{feff}\u{feff}", " \t\r\n\u{000c}", "&nbsp;&#x2007;&#x202f;",
        "<pre>\u{000b}\u{0085}\u{1680}\u{2028}\u{3000}</pre>",
        "<p>\u{00a0}</p><br><p>\u{2003}</p>",
        "<img alt='&#160;&#x2009;'>", "<a href='https://x.invalid'> &nbsp; </a>",
    ].iter().enumerate() {
        agrees(&format!("only whitespace {i}"), html, EMPTY);
    }
    // A leading BOM is stripped by both the projection and the tokenizer. A third survives.
    for html in ["\u{200b}", "\u{feff}\u{feff}\u{feff}", "&#x200B;", "<pre>\u{3000}x</pre>",
                 "<img alt='票'>", "<ul><li></ul>", "<ol start='-5'><li></ol>"] {
        agrees("present despite no ordinary source text", html, Ok(()));
    }
}

#[test]
fn hidden_raw_and_optional_end_tags_do_not_make_source_markup_readable() {
    for html in [
        "<script>const s = '<img alt=picture>'; </div>",
        "<style>b:after{content:'</span>read'}</style><iframe>body</iframe>",
        "<textarea>&lt;b&gt;</textarea><template><b>X</template>",
        "<div aria-hidden=' TrUe '><ol><li>word<li></ol></div><br><img alt=''>",
        "<p style='visibility:collapse'><img alt='shown?'></p>",
        "<!--never closed <img alt=caption>", "<img alt='unfinished",
    ] {
        agrees("only hidden or unfinished markup", html, EMPTY);
    }
    for html in [
        "<head><title>hidden</title><p>implicit end of head",
        "<script>const x='</div>';</script>x", "<div hidden>dark</div><img alt='x'>",
        "<img alt='x' title='>'>", "<", "<xmp><b></xmp>",
    ] {
        agrees("visible token recovered", html, Ok(()));
    }
}

#[test]
fn tokenizer_chunk_edges_preserve_escapes_raw_terminators_and_utf8() {
    for left in 1..=7 {
        let spaces = " ".repeat(8192 - left);
        agrees("split entity (trimmed)", &(spaces.clone() + "&nbsp;"), EMPTY);
        agrees("split entity (visible)", &(spaces.clone() + "&#x200b;"), Ok(()));
        agrees("split four-byte scalar", &(spaces + "🦔"), Ok(()));
        let mut prefix = "<script>".to_owned();
        prefix.push_str(&"x".repeat(8192 - left - prefix.len()));
        agrees("split script end with visible tail", &(prefix.clone() + "</script><b>X"), Ok(()));
        agrees("split script end without content", &(prefix + "</script>&nbsp;"), EMPTY);
    }
    let prefix = " ".repeat(8192 - 4);
    agrees("unfinished comment at EOF", &(prefix.clone() + "<!--<img alt=visible>"), EMPTY);
    agrees("unfinished quoted alt at EOF", &(prefix + "<img alt='x"), EMPTY);
}

#[test]
fn byte_limits_count_generated_output_even_after_obvious_text() {
    const N: usize = 1 << 20;
    agrees("plain exactly at input limit", &"a".repeat(N), Ok(()));
    agrees("BOM still counts towards input cap", &("\u{feff}".to_owned() + &"a".repeat(N - 2)), LIMIT);
    // Each item emits a newline and a saturated ordinal. Reach the output
    // cap inside the last text token, which contains ordinary word spaces.
    let tail = "<ol start=2147483647><li>x<li>x<li>x<li>x y z";
    let exact = "a".repeat(N - 4 * "\n2147483647. x".len() - " y z".len()) + tail;
    assert!(exact.len() < N);
    agrees("generated output exactly at cap", &exact, Ok(()));
    agrees("generated output exceeds cap after visible prefix", &(exact + "x"), LIMIT);
    let html = format!("x{}{}", "<div hidden>", "<span>".repeat(128));
    agrees("hidden stack exceeds depth after visible text", &html, LIMIT);
    agrees("allowed exact-depth stack", &("x".to_owned() + &"<b>".repeat(128)), Ok(()));
}

#[test]
fn span_budgets_count_disjoint_runs_not_tags() {
    const N: usize = 16_384;
    let boundary = "<b>x</b>.".repeat(N);
    agrees("exact span count", &boundary, Ok(()));
    agrees("one disjoint span too many", &(boundary + "<b>x</b>"), LIMIT);
    agrees("spaces between like styles coalesce", &"<b>x </b>".repeat(N + 1), Ok(()));
    // A Unicode whitespace span counts against the hard limit before trim().
    agrees("hard error outranks empty verdict",
        &"<b>&nbsp;</b><i>&nbsp;</i>".repeat(N / 2 + 1), LIMIT);
}

#[test]
fn link_budgets_limit_metadata_not_admission() {
    let blank = "<a href='https://x.invalid/u'>&nbsp;</a>".repeat(1027);
    agrees("many links with no readable body", &blank, EMPTY);
    agrees("readable after link-count cap", &(blank + "<a href='/relative'>yes</a>"), Ok(()));
    let target = "https://x.invalid/".to_owned() + &"q".repeat(4000);
    let long = format!("<a href='{target}'>x</a>").repeat(18);
    agrees("aggregate href bytes above cap", &long, Ok(()));
    agrees("overlong single href does not suppress its caption",
        &format!("<a href='{target}{}'><img alt='x'></a>", "q".repeat(150)), Ok(()));
}
