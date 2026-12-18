//! Optional comparisons against the frozen jsoup projection and Android carriers.
//! Run parser-only checks with JDK 21 and JSOUP_JAR:
//! `cargo test --locked --test render -- --ignored --skip android_carriers`.
//! Full carrier tests additionally require a matching host JNI library under
//! MAIL_RENDERER_HOST_JNI_DIR. The usual Android build does not provide that
//! library; the AAR's Android binaries cannot be used by a host JVM.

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
                "../../app/src/test/java/org/smallthingz/blitz/MailDom.java",
                "platform/android/src/org/smallthingz/blitz/ViewTree.java",
                "platform/android/src/org/smallthingz/blitz/UnsupportedDocumentException.java",
                "tests/ViewTreeTest.java",
            ])
            .status()
            .expect("JDK required for optional Java compatibility tests");
        assert!(compiler.success());
        path
    })
}

fn jsoup_jar() -> PathBuf {
    std::env::var_os("JSOUP_JAR")
        .expect("Set JSOUP_JAR to the host jsoup jar")
        .into()
}

fn java_command(case: &str, with_native: bool) -> Command {
    let mut java = Command::new("java");
    if with_native {
        let library_dir = std::env::var_os("MAIL_RENDERER_HOST_JNI_DIR")
            .expect("Set MAIL_RENDERER_HOST_JNI_DIR to the directory containing the matching host JNI library");
        let mut property = std::ffi::OsString::from("-Djava.library.path=");
        property.push(library_dir);
        java.arg(property);
    }
    java.arg("-cp")
        .arg(std::env::join_paths([java_classes(), &jsoup_jar()]).unwrap())
        .arg("org.smallthingz.blitz.ViewTreeTest")
        .arg(case)
        .stdin(Stdio::piped());
    java
}

fn run_java_check(case: &str, data: &[u8], with_native: bool) {
    let mut child = java_command(case, with_native).spawn().unwrap();
    child.stdin.take().unwrap().write_all(data).unwrap();
    assert!(child.wait().unwrap().success(), "Failed view check: {case}");
}

fn render(
    html: &str,
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
) -> Result<Vec<u8>, &'static str> {
    let mut java = java_command("parse", false)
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

fn check_android_decoder(case: &str, data: &[u8]) {
    run_java_check(case, data, true);
}

fn active_content_table() -> Vec<u8> {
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
    document(html, 400.0)
}

#[test]
#[ignore = "requires JDK 21 and JSOUP_JAR"]
fn host_parser_omits_active_content_from_the_table_projection() {
    let data = active_content_table();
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
}

fn inert_subtrees() -> Vec<u8> {
    document("<template>secret</template><p hidden>hidden</p><p>visible</p>", 300.0)
}

#[test]
#[ignore = "requires JDK 21 and JSOUP_JAR"]
fn host_parser_bounds_input_and_omits_inert_subtrees() {
    let data = inert_subtrees();
    assert!(!String::from_utf8_lossy(&data).contains("secret"));
    let too_deep = "<div>".repeat(75);
    assert!(render(&too_deep, 400.0, 800.0, 1.0, false).is_err());
}

#[test]
#[ignore = "requires JDK 21, JSOUP_JAR and a matching host JNI library via MAIL_RENDERER_HOST_JNI_DIR"]
fn android_carriers_materialize_visible_and_hidden_projection() {
    check_android_decoder("table", &active_content_table());
    check_android_decoder("visible", &inert_subtrees());
    check_android_decoder("hidden", &document("<body style='display:none'>gone", 300.0));
    let (wire, _) = blitz_android_host::render_html(
        "<table><tr><td rowspan=2>Tuesday 🧪</td><td>Morning</td></tr><tr><td>Afternoon</td></tr></table>"
            .as_bytes(),
        360.0, 800.0, 2.0, false,
    ).unwrap();
    check_android_decoder("span-carriers", &wire);
    check_android_decoder("malformed", &wire[..wire.len() - 1]);
}

#[test]
#[ignore = "requires JDK 21 and JSOUP_JAR"]
fn host_parser_preserves_entities_and_drops_foreign_content() {
    let html = "<svg><foreignObject><p>discard me</p></foreignObject></svg><p>&amp; &NotEqualTilde; &#x1f48c;</p>";
    let data = document(html, 320.0);
    let text = String::from_utf8_lossy(&data);
    assert!(text.contains("& ≂̸ 💌"));
    assert!(!text.contains("discard me"));
    let many = "<br>".repeat(10_001);
    assert!(render(&many, 320.0, 640.0, 1.0, false).is_err());
}

#[path = "../src/mail_names.rs"]
mod mail_names;

#[test]
#[ignore = "requires JDK 21 and JSOUP_JAR"]
fn android_encoder_and_native_decoder_agree_on_every_name_token() {
    let names: Vec<&str> = mail_names::NAMES.iter().map(|n| n.as_ref()).collect();
    run_java_check("tokens", names.join(" ").as_bytes(), false);
}

#[test]
#[ignore = "requires JDK 21 and JSOUP_JAR"]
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
