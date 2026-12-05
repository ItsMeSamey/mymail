use blitz_android_host::render_dom;
use std::io::Write;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::OnceLock;

fn java_classes() -> &'static PathBuf {
    static CLASSES: OnceLock<PathBuf> = OnceLock::new();
    CLASSES.get_or_init(|| {
        let path = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join("view-tree-test");
        std::fs::create_dir_all(&path).unwrap();
        let compiler = Command::new("java")
            .args(["-m", "jdk.compiler/com.sun.tools.javac.Main", "-d"])
            .arg(&path)
            .arg("-cp")
            .arg(jsoup_jar())
            .args([
                "platform/android/src/org/smallthingz/blitz/MailDom.java",
                "platform/android/src/org/smallthingz/blitz/ViewTree.java",
                "platform/android/src/org/smallthingz/blitz/ReaderTextContrast.java",
                "platform/android/src/org/smallthingz/blitz/UnsupportedDocumentException.java",
                "tests/ViewTreeTest.java",
            ])
            .status()
            .expect("JDK required to test the Android view decoder");
        assert!(compiler.success());
        path
    })
}

fn jsoup_jar() -> PathBuf {
    std::env::var_os("JSOUP_JAR")
        .expect("Set JSOUP_JAR to the host jsoup jar")
        .into()
}

fn check_android_decoder(case: &str, data: &[u8]) {
    let mut java = Command::new("java")
        .arg("-cp")
        .arg(std::env::join_paths([java_classes(), &jsoup_jar()]).unwrap())
        .arg("org.smallthingz.blitz.ViewTreeTest")
        .arg(case)
        .stdin(Stdio::piped())
        .spawn()
        .unwrap();
    java.stdin.take().unwrap().write_all(data).unwrap();
    assert!(java.wait().unwrap().success(), "Failed view check: {case}");
}

fn render(
    html: &str,
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
) -> Result<Vec<u8>, &'static str> {
    let classpath = std::env::join_paths([java_classes(), &jsoup_jar()]).unwrap();
    let mut java = Command::new("java")
        .arg("-cp")
        .arg(classpath)
        .args(["org.smallthingz.blitz.ViewTreeTest", "parse"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    java.stdin
        .take()
        .unwrap()
        .write_all(html.as_bytes())
        .unwrap();
    let output = java.wait_with_output().unwrap();
    if output.status.code() == Some(2) {
        return Err("Rejected message DOM");
    }
    assert!(output.status.success());
    render_dom(&output.stdout, width, height, density, dark)
}

fn document(html: &str, width: f32) -> Vec<u8> {
    render(html, width, 800.0, 2.0, false).unwrap()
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
    check_android_decoder("narrow", &document(html, 320.0));
    check_android_decoder("wide", &document(html, 400.0));
}

#[test]
fn projects_tables_and_keeps_active_content_out_of_the_view_tree() {
    let html = r##"<meta http-equiv=refresh content="0;url=https://example.invalid">
      <style>input, iframe, script {display:block !important}</style>
      <form action="https://example.invalid"><input><button>submit me</button>
      <style>#visible-table { display: none !important; }</style><p>discard entire form</p></form>
      <iframe src="https://example.invalid"></iframe><script>bad()</script>
      <table id="visible-table" width="100%" bgcolor="#101010" style="background-color:#203040"><tr><td colspan="2" align="right">
      <img src="cid:attachment" alt="photo"><img src="file:///secret" alt="missing">
      <img src="data:image/png;base64,AA==" alt="embedded">
      <img src="data:image/svg+xml;base64,AA==" alt="discarded vector">
      <img src="https://example.org/picture.png" alt="optional picture">
      <a href="javascript:bad()">blocked</a><a href="https://example.org/">safe</a>
      <a href="tel:+15550100">phone</a>
      </td></tr></table>"##;
    let data = document(html, 400.0);
    let output = String::from_utf8_lossy(&data);
    for absent in [
        "example.invalid",
        "file://",
        "javascript:",
        "data:image/svg+xml",
        "submit me",
        "discard entire form",
        "bad()",
    ] {
        assert!(!output.contains(absent), "{absent}");
    }
    check_android_decoder("table", &data);
}

#[test]
fn bounds_input_and_skips_hidden_and_inert_subtrees() {
    let data = document(
        "<template>secret</template><p hidden>hidden</p><p>visible</p>",
        300.0,
    );
    assert!(!String::from_utf8_lossy(&data).contains("secret"));
    check_android_decoder("visible", &data);
    check_android_decoder(
        "hidden",
        &document("<body style='display:none'>gone", 300.0),
    );
    let too_deep = "<div>".repeat(75);
    assert!(render(&too_deep, 400.0, 800.0, 1.0, false).is_err());
}

#[test]
fn static_cascade_preserves_root_units_and_inherited_variables() {
    let html = r#"
      <style>
        html { font-size: 20px; line-height: 24px; --text: #173456; }
        main { display: contents; }
        main p { width: 2rlh; font-size: 2rem; color: var(--text); }
      </style>
      <main><p>first</p><p>second</p></main>
    "#;
    check_android_decoder("units", &document(html, 400.0));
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
    check_android_decoder("email-css", &document(html, 400.0));
}

#[test]
fn host_parser_preserves_entities_and_drops_foreign_content() {
    let html = "<svg><foreignObject><p>discard me</p></foreignObject></svg><p>&amp; &NotEqualTilde; &#x1f48c;</p>";
    let data = document(html, 320.0);
    let text = String::from_utf8_lossy(&data);
    assert!(text.contains("& ≂̸ 💌"));
    assert!(!text.contains("discard me"));
    let many = "<br>".repeat(10_001);
    assert!(render(&many, 320.0, 640.0, 1.0, false).is_err());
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
    check_android_decoder("layers", &document(html, 400.0));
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
    check_android_decoder("shorthands", &document(html, 400.0));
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
    check_android_decoder("compact", &document(html, 400.0));
}

#[test]
fn retains_sibling_links_at_the_document_limit() {
    let html = format!(
        "<style>i:last-child {{ color: #876543 }}</style>{}",
        "<i></i>".repeat(9994)
    );
    check_android_decoder("wide-tree", &document(&html, 400.0));
}

#[test]
fn rejects_invalid_projection_records_and_lengths() {
    check_android_decoder("malformed", &document("<p>message</p>", 320.0));
}

#[path = "../src/mail_names.rs"]
mod mail_names;

#[test]
fn android_encoder_and_native_decoder_agree_on_every_name_token() {
    let names: Vec<&str> = mail_names::NAMES.iter().map(|n| n.as_ref()).collect();
    check_android_decoder("tokens", names.join(" ").as_bytes());
}

#[test]
fn keeps_layout_and_tag_codes_distinct() {
    let html = concat!(
        "<section><a>link</a><img><br><hr><li>item</li></section>",
        "<div style='display:flex'></div><div style='display:flex;flex-direction:row-reverse'></div>",
        "<div style='display:flex;flex-direction:column'></div><div style='display:flex;flex-direction:column-reverse'></div>",
        "<table><tbody><tr><td>x</td></tr></tbody></table>"
    );
    check_android_decoder("modes", &document(html, 400.0));
}

#[test]
fn hidden_and_unspecified_borders_have_no_used_width() {
    let html = r#"<p>default</p><p style="border:9px hidden">hidden</p><p style="border:3px solid red">visible</p>"#;
    check_android_decoder("borders", &document(html, 320.0));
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
    check_android_decoder("atomic-narrow", &document(html, 360.0));
    check_android_decoder("atomic-wide", &document(html, 411.0));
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
    check_android_decoder("artwork-360", &document(html,360.0));
    check_android_decoder("artwork-411", &document(html,411.0));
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
    check_android_decoder("artwork-tracks", &document(html, 360.0));
}

#[test]
fn local_image_alignment_never_resets_existing_text_across_nested_tables() {
    let html = r#"<style>img{width:40px;display:block}</style>
        <div align=center><table><tr><td>nested ordinary center</td></tr></table></div>
        <div align=right>before<img alt="mixed direct image">after</div>
        <div align=right><img alt="next to a table"><table><tr><td>nested ordinary right</td></tr></table></div>"#;
    check_android_decoder("artwork-nested-text", &document(html, 360.0));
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
    check_android_decoder("nested-table-hints-360", &document(source, 360.0));
    check_android_decoder("nested-table-hints-600", &document(source, 600.0));
}

#[test]
fn direct_html_matches_host_projection_and_preserves_paragraph_flow() {
    let html = concat!(
        "<!doctype html><HTML><HEAD><meta charset=utf-8><title>Skip</title>",
        "<STYLE>tr > td:last-child {color:#123456} .card [data-kind='price'] {padding:3px}",
        "@media(min-width:360px){.card b {color:purple}}</STYLE></HEAD>",
        "<BODY data-email-reader-paragraph-flow=collapse><section CLASS=card DIR=rtl>",
        "<PRE>&#10;one\n two</PRE><P>one &amp; é &#x1f642;<!-- annotation -->two <B>three</B></P>",
        "<TABLE><TR><TD>A<TD data-kind=price rowspan='+01'>B</TABLE>",
        "<A HREF=cid:sample TARGET=_blank>image <IMG SRC=cid:sample ONCLICK=ignored></A>",
        "</section></BODY></HTML>"
    );
    let (direct, flow) = blitz_android_host::render_html(html.as_bytes(), 390., 800., 2., false).unwrap();
    assert_eq!(flow, "collapse");
    assert_eq!(direct, document(html, 390.));
}

#[test]
fn direct_html_declines_compatibility_cases() {
    use blitz_android_host::{render_html, HtmlRenderError};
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
    use blitz_android_host::render_html;
    let html = "<html><head><style>.clear:after{display:block;content:''}body{margin:0}</style></head><body><table><tr><td rowspan=2>Tuesday</td><td>Morning</td></tr><tr><td>Afternoon</td></tr></table></body></html>";
    let (wire, _) = render_html(html.as_bytes(), 360., 800., 2., false).unwrap();
    assert_eq!(wire[0], 3);
    check_android_decoder("span-itinerary", &wire);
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
        Err(blitz_android_host::HtmlRenderError::NeedsExtendedTable)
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
        Err(blitz_android_host::HtmlRenderError::NeedsExtendedTable)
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
            Err(blitz_android_host::HtmlRenderError::NeedsExtendedTable)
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
            Err(blitz_android_host::HtmlRenderError::NeedsExtendedTable),
            "{extra}"
        );
    }
}
