//! Portable fixtures for the same projection decoder used by Android JNI.
use super::{Child, Element, FONTS, Parser, Style, WireText, parse};
use crate::render_html;
use std::collections::BTreeMap;

fn document(html: &str, width: f32) -> Vec<u8> {
    render_html(html.trim_start().as_bytes(), width, 800.0, 2.0, false)
        .unwrap()
        .0
}

#[test]
fn cascades_inline_and_embedded_css_at_host_width() {
    let html = r#"
        <style>
          #message { color: #123456; }
          #message > p { font-size: 18px; }
          @media (max-width: 350px) { #message > p { font-size: 14px; } }
        </style>
        <div id="message"><p><b>Hello</b> <span style="color: #aa0022">world 🧪</span></p></div>
    "#;
    check_projection("narrow", &document(html, 320.0));
    check_projection("wide", &document(html, 400.0));
}

#[test]
fn static_cascade_preserves_root_units_and_inherited_variables() {
    let html = r#"
      <style>
        html { font-size: 20px; line-height: 24px; --text: #173456; }
        section { display: contents; }
        section p { width: 2rlh; font-size: 2rem; color: var(--text); }
      </style>
      <section><p>first</p><p>second</p></section>
    "#;
    check_projection("units", &document(html, 400.0));
}

#[test]
fn rejects_browser_css_and_uses_email_fallback() {
    let html = r#"
      <link rel=stylesheet href=https://example.invalid/external.css>
      <style>
        @font-face { font-family: network; src: url(https://example.invalid/font.woff); }
        @supports (filter: blur(2px)) { #message { color: red; } }
        @supports not (filter: blur(2px)) { #message { color: #123456; } }
        #message { width: 2em; padding: 2px 3px; }
      </style>
      <p id="message" onclick="bad()">message</p>
    "#;
    check_projection("email-css", &document(html, 400.0));
}

#[test]
fn nested_layers_and_sibling_selectors_survive_static_indexing() {
    let html = r#"<style>
        @layer base, theme;
        @layer theme { .card { & > p + p { color: #123456; } } }
        @layer base { p { color: red; } }
        @container (width > 0px) { p { display:none } }
        p::before { content:"unrendered"; }
        @supports (flex-grow: 3) { p { display:none } }
    </style><div class=card><p>first</p><p>second</p></div>"#;
    check_projection("layers", &document(html, 400.0));
}

#[test]
fn validates_shorthands_before_projecting_their_mail_properties() {
    let html = r#"<style>
        @namespace h url(http://www.w3.org/1999/xhtml);
        @property --ink { syntax: "<color>"; inherits: false; initial-value: #123456; }
        h|p { --edges: 3px 7px; padding: var(--edges); color: var(--ink);
              background: #234567; background: #eee impossible !important;
              padding: 90px !broken; width: 41px; }
    </style><p>message</p>"#;
    check_projection("shorthands", &document(html, 400.0));
}

#[test]
fn preserves_image_order_and_reuses_styles_across_text_siblings() {
    let html = r#"<style>
         .card { font-family: "Mail Sample"; font-weight: 650; color: #214365;
                 margin: 1px 2px 3px 4px; padding: 5px 6px 7px 8px;
                 border: 2px solid #213456; width: 123px; height: 45px;
                 line-height: 22px; background-color: #eefabc; text-align: end;
                 white-space: pre; direction: rtl; font-style: italic; }
         .card > span { font-family: fantasy; }
       </style><article class="card"><span>one</span> gap <span>two</span></article>
       <img src="https://z.invalid/a"><img src="cid:a"><img src="https://z.invalid/a">"#;
    check_projection("compact", &document(html, 400.0));
}

#[test]
fn retains_sibling_links_at_the_document_limit() {
    let html = format!(
        "<style>i:last-child {{ color: #876543 }}</style>{}",
        "<i></i>".repeat(9994)
    );
    check_projection("wide-tree", &document(&html, 400.0));
}

#[test]
fn rejects_invalid_projection_records_and_lengths() {
    check_projection("malformed", &document("<p>message</p>", 320.0));
}

#[test]
fn keeps_layout_and_tag_codes_distinct() {
    let html = concat!(
        "<section><a>link</a><img><br><hr><li>item</li></section>",
        "<div style='display:flex'></div><div style='display:flex;flex-direction:row-reverse'></div>",
        "<div style='display:flex;flex-direction:column'></div><div style='display:flex;flex-direction:column-reverse'></div>",
        "<table><tbody><tr><td>x</td></tr></tbody></table>"
    );
    check_projection("modes", &document(html, 400.0));
}

#[test]
fn hidden_and_unspecified_borders_have_no_used_width() {
    let html = r#"<p>default</p><p style="border:9px hidden">hidden</p><p style="border:3px solid red">visible</p>"#;
    check_projection("borders", &document(html, 320.0));
}


#[test]
fn preserves_computed_atomic_link_shape_only_for_representable_local_boxes() {
    let html = r#"<style>a { --corner: 4px; display:inline-block; background:#369; padding:12px 20px; border-radius:var(--corner) }
        .inline { display:inline!important } .elliptic { border-radius:4px / 8px }
        .one { border-bottom-left-radius:3px } .dashed { border:2px dashed }
        .percentpad { padding:10% } .fixed { width:50% } .relative { border-radius:50% }
        @media (min-width:400px) { .dynamic { display:inline } }</style>
        <a href=https://example.invalid/ok>valid</a>
        <a class=inline href=https://example.invalid/mixed>ordinary</a>
        <a class=relative href=tel:+15550100>percent</a>
        <a class=one href=https://example.invalid/corners>unequal</a>
        <a class=elliptic href=https://example.invalid/ellipse>elliptic</a>
        <a class=dashed href=https://example.invalid/border>dashed</a>
        <a class=percentpad href=https://example.invalid/pad>percentpad</a>
        <a class=fixed href=https://example.invalid/fixed>fixed</a>
        <a href=file:///invalid>denied</a><a class=dynamic href=mailto:test@example.invalid>responsive</a>"#;
    check_projection("atomic-narrow", &document(html, 360.0));
    check_projection("atomic-wide", &document(html, 411.0));
}

#[test]
fn cascades_horizontal_block_image_alignment_without_changing_inline_images() {
    let html = r#"<style>img { display:block; width:40px }
        .center { margin-inline:auto } .end { margin-inline-start:auto }
        .inline {display:inline} @media(min-width:400px){.swap {margin-left:auto}}
        .override { text-align:left!important }</style>
        <div><img alt="automatic center" class=center src=cid:company></div>
        <div><img alt="logical end" class=end></div>
        <div dir=rtl><img alt="rtl end" class=end></div>
        <div><img alt="zero margin"></div>
        <div align=right><img alt="legacy right"></div>
        <div style="text-align:right"><img alt="ordinary right"></div>
        <div class=override align=right><img alt="overridden hint"></div>
        <div><img class=swap alt="media"></div>
        <div><img class=inline alt="inline control"></div>
        <div><img alt="percentage" style="width:50%"></div>
        <div><img alt="percent margin" style="margin-left:10%"></div>
        <div style="display:flex"><img alt="flex child"></div>
        <div dir=rtl><img alt="rtl start"></div>
        <table><tr><td><img alt="middle"></td><td valign="bottom"><img alt="bottom"></td>
        <td valign="bottom" style="vertical-align:top"><img alt="top override"></td></tr></table>"#;
    check_projection("artwork-360", &document(html,360.0));
    check_projection("artwork-411", &document(html,411.0));
}

#[test]
fn leaves_authored_table_sizing_out_of_auto_artwork_tracks() {
    let html = r#"<style>
        table { width:100% } td { padding:0 } img { display:block; width:64px }
        .zero { border-spacing:0 } .fixed { table-layout:fixed } .spaced { border-spacing:8px }
        </style>
        <table class=zero><tr><td><img alt="auto"></td></tr></table>
        <table cellspacing=0><tr><td><img alt="zero attribute"></td></tr></table>
        <table class="spaced" style="border-collapse:collapse"><tr><td><img alt="collapsed"></td></tr></table>
        <table class="fixed zero"><tr><td><img alt="fixed"></td></tr></table>
        <table class=zero><tr><td width="58%"><img alt="percent"></td></tr></table>
        <table class=zero><colgroup><col width=200></colgroup><tr><td><img alt="colgroup"></td></tr></table>
        <table class=spaced cellspacing=0><tr><td><img alt="spacing override"></td></tr></table>
        <table><tr><td><img alt="default HTML spacing"></td></tr></table>
        <table class=zero><tr><td style="width:90px"><img alt="definite"></td></tr></table>"#;
    check_projection("artwork-tracks", &document(html, 360.0));
}

#[test]
fn local_image_alignment_never_resets_existing_text_across_nested_tables() {
    let html = r#"<style>img{width:40px;display:block}</style>
        <div align=center><table><tr><td>nested ordinary center</td></tr></table></div>
        <div align=right>before<img alt="mixed direct image">after</div>
        <div align=right><img alt="next to a table"><table><tr><td>nested ordinary right</td></tr></table></div>"#;
    check_projection("artwork-nested-text", &document(html, 360.0));
}

#[test]
fn html_table_hints_reset_at_nested_tables_but_author_css_inherits() {
    let source = r#"<style>.override{text-align:end!important}
        @media(min-width:400px){.responsive{text-align:right}}</style>
        <table width=100%><tr><td align=center>
          <table width=100%><tr><td>nested</td><td align=right>right</td>
            <td style="text-align:center">authored</td>
            <td align=left class=override>logical end</td><td class=responsive>responsive</td></tr></table>
        </td></tr><tr><td align=center style="text-align:center"><table><tr><td>css inherited</td></tr></table></td></tr>
        <tr align=right><td>row right</td><td><table><tr><td>row nested</td></tr></table></td></tr>
        <tr><th align=left><table><tr><td>head nested</td></tr></table></th></tr>
        <tr dir=rtl><td align=right><table><tr><td>rtl nested</td></tr></table></td></tr></table>"#;
    check_projection("nested-table-hints-360", &document(source, 360.0));
    check_projection("nested-table-hints-600", &document(source, 600.0));
}

#[test]
fn direct_html_declines_compatibility_cases() {
    use crate::{render_html, HtmlRenderError};
    for html in [
        "<svg><text>Foreign text</text></svg>",
        "<body data-email-reader-invisible-layout><p>Reserved space</p>",
        "<div><template><p>Inactive</p></template></div>",
        "<body>text</body>\n</html>",
        "<table>Moved text<tr><td>Cell</table>",
        &"<style></style>".repeat(65),
        &"<div>".repeat(65),
        &"<!-- -->".repeat(10_000),
        &"é".repeat(524_289),
    ] {
        assert_eq!(render_html(html.as_bytes(), 390., 800., 2., false), Err(HtmlRenderError::UseHost));
    }
}

#[test]
fn auto_width_itinerary_emits_bounded_grid_and_v2_stays_compatible() {
    use crate::render_html;
    let html = "<html><head><style>.clear:after{display:block;content:''}body{margin:0}</style></head><body><table><tr><td rowspan=2>Tuesday</td><td>Morning</td></tr><tr><td>Afternoon</td></tr></table></body></html>";
    let (wire, _) = render_html(html.as_bytes(), 360., 800., 2., false).unwrap();
    assert_eq!(wire[0], 3);
    check_projection("span-itinerary", &wire);
    let mut metadata = vec![0x8a, 0, 2, 2, 0, 3];
    metadata.extend_from_slice(&2.0f32.to_be_bytes());
    metadata.extend_from_slice(&2.0f32.to_be_bytes());
    metadata.extend_from_slice(&[0, 0, 2, 0, 1, 1, 1, 1, 1]);
    assert!(wire.windows(metadata.len()).any(|w| w == metadata));
    let conditional = html.replace(
        "</style>",
        "@supports (color: color-mix(in srgb, black 50%, white)) { [data-tone=accent] { color: red } }</style>",
    );
    assert_eq!(
        render_html(conditional.as_bytes(), 360., 800., 2., true)
            .unwrap()
            .0[0],
        3
    );
    let matched = conditional.replace("rowspan=2", "rowspan=2 data-tone=accent");
    assert_eq!(
        render_html(matched.as_bytes(), 360., 800., 2., true),
        Err(crate::HtmlRenderError::NeedsExtendedTable)
    );
    let regular = html.replace("rowspan=2", "");
    assert_eq!(
        render_html(regular.as_bytes(), 360., 800., 2., false)
            .unwrap()
            .0[0],
        2
    );
    // A browser quirks document matches HTML class selectors without ASCII
    // case; its explicit row height must still send this document to rich layout.
    let case = html
        .replace("</style>", ".DAY{height:99px}</style>")
        .replace("rowspan=2", "rowspan=2 class=day");
    assert_eq!(
        render_html(case.as_bytes(), 360., 800., 2., false),
        Err(crate::HtmlRenderError::NeedsExtendedTable)
    );
    assert_eq!(
        render_html(
            format!("<!doctype html>{case}").as_bytes(),
            360.,
            800.,
            2.,
            false
        )
        .unwrap()
        .0[0],
        3
    );
    for content in [
        "<table><tr><td rowspan=0>Only row</td></tr></table>".to_owned(),
        html.replace("rowspan=2", "rowspan=2 aria-label=Day"),
        html.replace("rowspan=2", "rowspan=2 headers=day"),
        html.replace("<td", "<th").replace("</td>", "</th>"),
        html.replace("Morning", "<a href='https://example.invalid'>Morning</a>"),
        html.replace("Tuesday", "<img src='cid:ticket' alt='Tuesday'>"),
        html.replace("</body>", "<p>After the table</p></body>"),
    ] {
        assert_eq!(
            render_html(content.as_bytes(), 360., 800., 2., false),
            Err(crate::HtmlRenderError::NeedsExtendedTable)
        );
    }
    for extra in [
        "table{width:150px}",
        "td{height:80px}",
        "tr{min-height:80px}",
        "td{vertical-align:bottom}",
        "td{border:1px solid black}",
        "table{border-collapse:collapse}",
        "td::before{content:'label'}",
        "td{transform:scale(2)}",
    ] {
        let checked = html.replace("</style>", &format!("{extra}</style>"));
        assert_eq!(
            render_html(checked.as_bytes(), 360., 800., 2., false),
            Err(crate::HtmlRenderError::NeedsExtendedTable),
            "{extra}"
        );
    }
}

#[test]
fn span_projection_binds_the_first_unicode_cell() {
    let wire = document(
        "<table><tr><td rowspan=2>Tuesday 🧪</td><td>Morning</td></tr>\
         <tr><td>Afternoon</td></tr></table>",
        360.0,
    );
    let (parser, body) = parse(&wire, 0).unwrap();
    let spans = parser.spans.as_ref().unwrap();
    assert_eq!((parser.version, spans.rows, spans.columns), (3, 2, 2));
    let body = body.unwrap();
    let first_cell = first(first(first(first(&body))));
    assert_eq!(first_cell.cell, Some(0));
    assert!(matches!(
        first_cell.children.first(),
        Some(Child::Text(range)) if text(&wire, range) == "Tuesday 🧪"
    ));
}

#[test]
fn projects_table_cells_and_limits_links_and_image_sources() {
    let wire = document(r##"<table width="100%" bgcolor="#101010" style="background-color:#203040"><tr><td colspan="2" align="right">
        <img src="cid:attachment" alt="photo"><img src="file:///secret" alt="missing">
        <img src="data:image/png;base64,AA==" alt="embedded">
        <img src="data:image/svg+xml;base64,AA==" alt="discarded vector">
        <img src="https://example.org/picture.png" alt="optional picture">
        <a href="javascript:bad()">blocked</a><a href="https://example.org/">safe</a>
        <a href="tel:+15550100">phone</a>
        </td></tr></table>"##, 400.0);
    let (parser, body) = parse(&wire, 0).unwrap();
    let body = body.unwrap();
    let table = first(&body);
    let table_style = &parser.styles[table.style];
    assert_eq!(table.kind, 6);
    assert_eq!(number(table_style, 14), -1.0);
    assert_eq!(table_style.fields[1], 0xff203040);
    let cell = first(first(first(table)));
    assert_eq!(cell.colspan, 2);
    assert_eq!(align(&parser.styles[cell.style]), 3);
    for (alt, expected) in [
        ("photo", "cid:attachment"),
        ("missing", ""),
        ("embedded", "data:image/png;base64,AA=="),
        ("discarded vector", ""),
        ("optional picture", "https://example.org/picture.png"),
    ] {
        let image = find(&wire, cell, 2, alt);
        assert_eq!(text(&wire, &parser.images[usize::from(image.image)]), expected);
    }
    for (label, expected) in [
        ("blocked", ""),
        ("safe", "https://example.org/"),
        ("phone", "tel:+15550100"),
    ] {
        assert_eq!(text(&wire, &find(&wire, cell, 1, label).href), expected);
    }
}

#[test]
fn compact_projection_omits_hidden_content_and_accepts_a_hidden_body() {
    let wire = document("<p hidden>hidden</p><p>visible</p>", 300.0);
    let (_, body) = parse(&wire, 0).unwrap();
    let body = body.unwrap();
    assert_eq!(body.children.len(), 1);
    assert_eq!(label(&wire, first(&body)), "visible");
    let hidden = document("<body style='display:none'>gone", 300.0);
    assert!(parse(&hidden, 0).unwrap().1.is_none());
}

#[test]
fn direct_html_returns_paragraph_flow_with_the_view() {
    let html = br#"<body data-email-reader-paragraph-flow="collapse"><p>message</p>"#;
    let (wire, flow) = render_html(html, 390.0, 800.0, 2.0, false).unwrap();
    assert_eq!(flow, "collapse");
    let (_, body) = parse(&wire, 0).unwrap();
    assert_eq!(label(&wire, first(&body.unwrap())), "message");
}

fn elements(node: &Element) -> impl Iterator<Item = &Element> {
    node.children.iter().filter_map(|child| match child {
        Child::Element(el) => Some(el),
        Child::Text(_) => None,
    })
}

fn first(node: &Element) -> &Element {
    elements(node).next().expect("missing element")
}

fn text<'a>(data: &'a [u8], range: &WireText) -> &'a str {
    std::str::from_utf8(&data[range.clone()]).unwrap()
}

fn label<'a>(data: &'a [u8], node: &Element) -> &'a str {
    match node.children.first() {
        Some(Child::Text(range)) => text(data, range),
        _ => text(data, &node.alt),
    }
}

fn find<'a>(data: &[u8], node: &'a Element, tag: u8, value: &str) -> &'a Element {
    elements(node)
        .find(|child| child.tag == tag && label(data, child) == value)
        .unwrap_or_else(|| panic!("missing tag {tag} with label {value}"))
}

fn walk<'a>(node: &'a Element, visit: &mut impl FnMut(&'a Element)) {
    visit(node);
    for child in elements(node) {
        walk(child, visit);
    }
}

fn number(style: &Style, index: usize) -> f32 {
    f32::from_bits(style.fields[index])
}

fn align(style: &Style) -> i16 {
    (style.format >> 4) & 7
}

fn family<'a>(parser: &Parser<'a>, style: &Style) -> &'a str {
    if style.font < FONTS.len() {
        FONTS[style.font]
    } else {
        text(parser.bytes, &parser.fonts[style.font - FONTS.len()])
    }
}

fn check_projection(case: &str, bytes: &[u8]) {
    let reject = |altered: &[u8]| assert!(parse(altered, 0).is_err(), "{case}: malformed wire");
    if case == "malformed" {
        let trailer = u32::from_be_bytes(bytes[1..5].try_into().unwrap()) as usize;
        for cut in [0, 1, 4, 5, trailer, bytes.len() - 1] {
            reject(&bytes[..cut]);
        }
        for (at, value) in [(5, 127), (6, bytes[6] | 32), (1, 255), (trailer, 127)] {
            let mut broken = bytes.to_vec();
            broken[at] = value;
            reject(&broken);
        }
        return;
    }
    let (parser, body) = parse(bytes, 0).unwrap_or_else(|error| panic!("{case}: {error}"));
    let body = body.expect("visible fixture");
    let st = |el: &Element| &parser.styles[el.style];
    let n = |el: &Element, index| number(st(el), index);
    let named = |tag, value| find(bytes, &body, tag, value);

    match case {
        "narrow" | "wide" => {
            let p = first(first(&body));
            assert_eq!(p.kind, 0);
            assert_eq!(n(p, 3), if case == "narrow" { 14.0 } else { 18.0 });
            assert_eq!(st(p).fields[0], 0xff123456);
            assert_eq!(n(first(p), 4), 700.0);
            let span = find(bytes, p, 0, "world 🧪");
            assert_eq!(st(span).fields[0], 0xffaa0022);
            assert!(matches!(span.children.first(), Some(Child::Text(r)) if text(bytes, r) == "world 🧪"));
        }
        "units" => {
            let contents = first(&body);
            assert_eq!(contents.kind, 2);
            assert_eq!(elements(contents).count(), 2);
            for p in elements(contents) {
                assert_eq!((n(p, 3), n(p, 14), st(p).fields[0]), (40.0, 48.0, 0xff173456));
            }
            assert_eq!(first(contents).children.len(), 1);
        }
        "email-css" | "shorthands" => {
            let p = first(&body);
            assert_eq!(st(p).fields[0], 0xff123456);
            if case == "email-css" {
                assert_eq!((n(p, 14), n(p, 10), n(p, 11)), (32.0, 3.0, 2.0));
            } else {
                assert_eq!((n(p, 14), n(p, 10), n(p, 11)), (41.0, 7.0, 3.0));
                assert_eq!(st(p).fields[1], 0xff234567);
            }
        }
        "layers" => {
            let card = first(&body);
            assert_eq!(elements(card).map(|el| st(el).fields[0]).collect::<Vec<_>>(), [0xffff0000, 0xff123456]);
        }
        "compact" => {
            let article = first(&body);
            let s = st(article);
            assert_eq!((family(&parser, s), n(article, 4), s.fields[0]), ("Mail Sample", 650.0, 0xff214365));
            assert_eq!((n(article, 14), n(article, 15), n(article, 5)), (123.0, 45.0, 22.0));
            assert_eq!([7, 8, 9, 6].map(|i| n(article, i)), [1.0, 2.0, 3.0, 4.0]);
            assert_eq!([11, 12, 13, 10].map(|i| n(article, i)), [5.0, 6.0, 7.0, 8.0]);
            assert_eq!((n(article, 16), s.fields[2], s.fields[1]), (2.0, 0xff213456, 0xffeefabc));
            assert_eq!((align(s), s.format >> 7, s.format & 9), (5, 1, 9));
            let mut siblings = elements(article);
            let one = siblings.next().unwrap();
            let two = siblings.next().unwrap();
            assert_eq!(one.style, two.style);
            assert_eq!(family(&parser, st(one)), "fantasy");
            assert_eq!(parser.images.iter().map(|range| text(bytes, range)).collect::<Vec<_>>(),
                ["", "https://z.invalid/a", "cid:a"]);
            assert_eq!(elements(&body).filter(|el| el.tag == 2).map(|el| el.image).collect::<Vec<_>>(), [1, 2, 1]);
        }
        "wide-tree" => {
            assert_eq!(body.children.len(), 9994);
            let mut children = elements(&body);
            let first = children.next().unwrap();
            let penultimate = children.nth(9991).unwrap();
            assert_eq!(first.style, penultimate.style);
            assert_eq!(st(children.next().unwrap()).fields[0], 0xff876543);
        }
        "modes" => {
            let nodes: Vec<_> = elements(&body).collect();
            assert_eq!(elements(nodes[0]).map(|el| el.tag).collect::<Vec<_>>(), [1, 2, 3, 4, 5]);
            assert_eq!(nodes[1..5].iter().map(|el| el.kind).collect::<Vec<_>>(), [3, 4, 0, 5]);
            let mut grid = nodes[5];
            for mode in [6, 7, 8, 9] {
                assert_eq!(grid.kind, mode);
                if mode != 9 { grid = first(grid); }
            }
        }
        "borders" => {
            assert_eq!(n(&body, 16), 0.0);
            for (name, border) in [("default", 0.0), ("hidden", 0.0), ("visible", 3.0)] {
                assert_eq!(n(named(0, name), 16), border);
            }
        }
        "atomic-narrow" | "atomic-wide" => {
            let valid = named(1, "valid");
            assert_eq!((valid.radius, n(valid, 11), n(valid, 10)), (4.0, 12.0, 20.0));
            assert_eq!(text(bytes, &valid.href), "https://example.invalid/ok");
            assert_ne!(bytes[valid.href.start - 5] & 64, 0);
            for value in [-1.0f32, f32::NAN, f32::INFINITY, 65536.0] {
                let mut broken = bytes.to_vec();
                broken[valid.href.end..valid.href.end + 4].copy_from_slice(&value.to_be_bytes());
                reject(&broken);
            }
            let mut wrong_tag = bytes.to_vec();
            wrong_tag[valid.href.start - 6] &= 0x8f;
            reject(&wrong_tag);
            for name in ["ordinary", "percent", "unequal", "elliptic", "dashed", "percentpad", "fixed", "denied"] {
                assert!(named(1, name).radius.is_nan(), "{name}");
            }
            assert!(named(1, "denied").href.is_empty());
            let radius = named(1, "responsive").radius;
            if case == "atomic-narrow" { assert_eq!(radius, 4.0); } else { assert!(radius.is_nan()); }
        }
        "artwork-360" | "artwork-411" => {
            let mut blocks = Vec::new();
            let mut vertical = Vec::new();
            for child in elements(&body) {
                if child.kind == 6 {
                    vertical.extend(elements(first(first(child))).map(|cell| (first(cell).placement >> 2) & 3));
                } else {
                    let image = first(child);
                    assert_eq!(image.tag, 2);
                    blocks.push(image.placement & 3);
                }
            }
            let media = if case == "artwork-411" { 3 } else { 2 };
            assert_eq!(blocks, [1, 3, 2, 2, 3, 2, 2, media, 0, 0, 0, 0, 3]);
            assert_eq!(vertical, [1, 2, 0]);
            let image = find(bytes, first(&body), 2, "automatic center");
            for value in [0, 4, 12, 127, 255] {
                let mut broken = bytes.to_vec();
                broken[image.alt.end] = value;
                reject(&broken);
            }
        }
        "artwork-tracks" => {
            let mut images = BTreeMap::new();
            walk(&body, &mut |el| {
                if el.tag == 2 {
                    assert_ne!(el.placement & 3, 0);
                    images.insert(text(bytes, &el.alt), el.placement & 16 != 0);
                }
            });
            assert_eq!(images.len(), 9);
            for name in ["auto", "zero attribute", "collapsed"] {
                assert_eq!(images.get(name), Some(&true), "{name}");
            }
            for name in ["fixed", "percent", "colgroup", "spacing override", "default HTML spacing", "definite"] {
                assert_eq!(images.get(name), Some(&false), "{name}");
            }
        }
        "artwork-nested-text" | "nested-table-hints-360" | "nested-table-hints-600" => {
            let mut cells = BTreeMap::new();
            let mut images = BTreeMap::new();
            walk(&body, &mut |el| {
                if el.kind == 9 {
                    for child in &el.children {
                        if let Child::Text(r) = child {
                            cells.insert(text(bytes, r), align(st(el)));
                        }
                    }
                } else if el.tag == 2 {
                    images.insert(text(bytes, &el.alt), el.placement & 3);
                }
            });
            if case == "artwork-nested-text" {
                assert_eq!((cells["nested ordinary center"], cells["nested ordinary right"]), (1, 3));
                assert_eq!((images["mixed direct image"], images["next to a table"]), (3, 2));
            } else {
                for value in ["nested", "row nested", "head nested", "rtl nested"] {
                    assert_eq!(cells[value], 0, "{value}");
                }
                assert_eq!((cells["right"], cells["row right"]), (3, 3));
                assert_eq!((cells["authored"], cells["css inherited"], cells["logical end"]), (1, 1, 5));
                assert_eq!(cells["responsive"], if case.ends_with("600") { 3 } else { 0 });
            }
        }
        "span-itinerary" => {
            let spans = parser.spans.as_ref().unwrap();
            assert_eq!((parser.version, spans.rows, spans.columns), (3, 2, 2));
            assert_eq!((spans.gap_x, spans.gap_y), (2.0, 2.0));
            assert_eq!(spans.places, [0, 0, 2, 0, 1, 1, 1, 1, 1]);
            let mut labels = Vec::new();
            walk(&body, &mut |el| {
                if let Some(index) = el.cell {
                    assert_eq!(el.children.len(), 1);
                    assert_eq!(index, labels.len());
                    labels.push(label(bytes, el));
                }
            });
            assert_eq!(labels, ["Tuesday", "Morning", "Afternoon"]);
            let mut wrong_version = bytes.to_vec();
            wrong_version[0] = 2;
            reject(&wrong_version);
        }
        _ => panic!("unknown fixture {case}"),
    }
}
