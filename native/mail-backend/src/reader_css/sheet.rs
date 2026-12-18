//! App-owned reader CSS. The slot recognizer and sanitizer remain separate:
//! these templates receive palette facts and app-owned class names, never mail.
//! Dynamic names are raw UTF-16, including unmatched surrogates.

use alloc::{format, string::String, vec::Vec};
use core::fmt;

const EDGES: &str = "[data-email-reader-text-edge] { --smallthings-email-text-edge-gutter: 16px; box-sizing: border-box; overflow-wrap: anywhere; }[data-email-reader-text-edge=left],[data-email-reader-text-edge=both]{padding-left:16px!important}[data-email-reader-text-edge=right],[data-email-reader-text-edge=both]{padding-right:16px!important}";

const GLOBAL: &str = r#"
        |<style>
        |  body { font-size: 0.9rem; }
        |  .clear:after {
        |    content: "";
        |    clear: both;
        |    display: block;
        |  }
        |  .@@ {
        |    display: block;
        |    user-select: auto;
        |    -webkit-user-select: auto;
        |  }
        |  .@@.@@ {
        |    box-sizing: border-box;
        |    overflow-wrap: break-word;
        |  }
        |  :where(html:not([data-email-reader])) .@@.@@ {
        |    width: 100%;
        |    padding: 0 8px;
        |  }
        |  .@@.@@ pre {
        |    white-space: pre-wrap;
        |  }
        |  .@@.@@ blockquote {
        |    margin: auto 0 auto 0.8ex !important;
        |    padding-left: 1ex !important;
        |    border-left-width: 1px !important;
        |    border-left-style: solid !important;
        |    border-left-color: var(@@, #ccc);
        |  }
        |</style>
    "#;

const LEGACY_DARK: &str = r#"<style type="text/css">
  :where(html:not([data-email-reader])) * {
    background: #121212 !important;
    color: #F3F3F3 !important
  }
  :where(html:not([data-email-reader])) :link, :where(html:not([data-email-reader])) :link * { color: #CCFF33 !important }
  :where(html:not([data-email-reader])) :visited, :where(html:not([data-email-reader])) :visited * { color: #551A8B !important }
</style>"#;

const ORIGINAL_GENERATED: &str = "body { box-sizing: border-box; margin: 0; padding-inline: 16px; font-family: sans-serif; }
pre { font-family: inherit; white-space: pre-wrap; overflow-wrap: anywhere; }";

fn original_canvas() -> String {
    format!(r#"/*mail-original-paper-v1*/
{EDGES}
:where(html) {{ background-color: white; color: black; color-scheme: light; }}
:where(body:not([link]) a:link:not(:active)) {{ color: #0000ee; }}
:where(body:not([vlink]) a:visited:not(:active)) {{ color: #551a8b; }}
:where(body:not([alink]) a:active) {{ color: #ff0000; }}
:where(body:not([marginwidth]):not([leftmargin]):not([rightmargin])) {{ margin: 0; }}
:where([data-email-reader-prose]) {{ --smallthings-email-reader-prose-gutter: 16px; margin-inline: 0; box-sizing: border-box; padding-inline: 16px; overflow-wrap: anywhere; }}"#)
}

// Kotlin callers retain trimMargin for custom provider values, and trimIndent
// for custom quote names. Neither a template marker nor a line break in a name
// can consume an additional argument.
fn interpolate(template: &str, values: &[&[u16]]) -> Option<Vec<u16>> {
    let mut size = template.len();
    for value in values { size = size.checked_add(value.len())?; }
    let mut text = Vec::new();
    text.try_reserve_exact(size).ok()?;
    let mut slots = template.split("@@");
    text.extend(slots.next()?.encode_utf16());
    for value in values {
        text.extend_from_slice(value);
        text.extend(slots.next()?.encode_utf16());
    }
    slots.next().is_none().then_some(text)
}

pub fn sheet(kind: i32, names: &[&[u16]]) -> Option<Vec<u16>> {
    match (kind, names) {
        (0, fields) if fields.len() == 10 => interpolate(GLOBAL, fields),
        (1, []) => interpolate(LEGACY_DARK, &[]),
        // The unqualified legacy signature selector is only global in the legacy namespace.
        (2, &[pre, signature, check, legacy]) => {
            let tail = r#" { opacity: 0.5; }
        |  pre.@@ {
        |    white-space: pre-wrap;
        |    word-wrap: break-word;
        |    font-family: sans-serif;
        |    margin-top: 0px;
        |  }
        |</style>
    "#;
            if check == legacy {
                interpolate(&format!("\n        |<style>\n        |  .@@{tail}"), &[signature, pre])
            } else {
                interpolate(&format!("\n        |<style>\n        |  .@@, pre.@@ .@@{tail}"),
                    &[signature, pre, legacy, pre])
            }
        }
        (3, []) => interpolate(&original_canvas(), &[]),
        (4, []) => interpolate(ORIGINAL_GENERATED, &[]),
        _ => None,
    }
}

// Android packs ARGB. CSS eight-digit hex places alpha last.
#[derive(Clone, Copy)]
pub struct Color(pub u32);
impl fmt::Display for Color {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "#{:08x}", self.0.rotate_left(8))
    }
}

pub struct Palette {
    pub background: Color, pub ink: Color, pub outline: Color, pub muted: Color,
    pub primary: Color, pub tertiary: Color,
}

impl Palette {
    pub fn sheet(&self, reader: Option<bool>, quote: &[u16]) -> Option<Vec<u16>> {
        let Self { background, ink, outline, muted, primary, tertiary } = self;
        let selector = if reader.is_some() { "html" } else { ":where(html)" };
        let fill = if reader.is_some() { String::from("transparent") } else { format!("{background}") };
        let layout = if let Some(dark) = reader {
            let scheme = if dark { "dark" } else { "light" };
            format!("html {{ color-scheme: {scheme}; }}
body {{
  box-sizing: border-box;
  margin: 0;
  padding-inline: 16px;
  font-family: sans-serif;
}}
pre {{ font-family: inherit; white-space: pre-wrap; overflow-wrap: anywhere; }}")
        } else { String::new() };
        interpolate(&format!(r#"
        {selector} {{
          background-color: {fill};
          color: {ink};
          @@: {outline};
          --smallthings-email-generated-status-color: {muted};
        }}
        {layout}
        :where(body:not([link]) a:link:not(:active)) {{ color: {primary}; }}
        :where(body:not([vlink]) a:visited:not(:active)) {{ color: {tertiary}; }}
        :where(body:not([alink]) a:active) {{ color: {primary}; }}
    "#), &[quote])
    }
}

/// Only a dark, opaque background admits the page-ink treatment. Android
/// supplies its native material ink and ColorUtils contrast measurement.
pub fn canvas(dark: bool, paper: Color, ink: Color, link: Color, fallback: Color, share: i32) -> String {
    let opaque = paper.0 >> 24 == 255;
    let extended = if dark { ":where(html[data-email-extended-paper]) { background-color: white; color: black; }" } else { "" };
    let treatment = if !opaque {
        String::new()
    } else if !dark {
        String::from("[data-email-reader-light-paper] { background-color: transparent !important; }")
    } else {
        let base = if share == 0 { fallback } else { ink };
        format!(r#":where([data-email-reader-white-paper]) {{
  background-color: {paper} !important;
  color: {ink};
}}
body[data-email-reader-neutral="canvas"], [data-email-reader-neutral="backdrop"] {{
  background-color: transparent !important;
  color: {ink} !important;
}}
[data-email-reader-neutral="paper"] {{
  background-color: {paper} !important;
  color: {ink} !important;
}}
img[data-email-reader-neutral="white-matte"] {{ background-color: white; color: black; }}
[data-email-reader-neutral="accent"] {{
  color: {fallback} !important;
}}
@supports (color: color-mix(in srgb, black 50%, white)) {{
  [data-email-reader-neutral="accent"] {{
    color: color-mix(in srgb, var(--smallthings-email-reader-accent) {share}%, {base}) !important;
  }}
}}
[data-email-reader-neutral="ink"] {{ color: {ink} !important; }}
[data-email-reader-neutral="link"] {{ color: {link} !important; }}"#)
    };
    // A multiline treatment had zero minimum indentation in the enclosing
    // Kotlin template. Preserve those eight spaces in cache addresses.
    let pad = if dark && opaque { "        " } else { "" };
    format!(r#"{pad}{EDGES}
{pad}:where(html) {{ background-color: transparent; color: {ink}; }}
{pad}{extended}
{pad}:where(body:not([marginwidth]):not([leftmargin]):not([rightmargin])) {{ margin: 0; }}
{pad}:where([data-email-reader-prose]) {{ --smallthings-email-reader-prose-gutter: 16px; margin-inline: 0; box-sizing: border-box; padding-inline: 16px; overflow-wrap: anywhere; }}
{pad}html[data-email-reader] body[data-email-reader-prose-canvas] {{ background-color: transparent; color: {ink}; }}
{pad}:where([data-email-reader-ink="black"]) {{ color: black; }}
{pad}:where([data-email-reader-ink="white"]) {{ color: white; }}
{pad}{treatment}"#)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn field_order_is_not_derived_from_sender_markup() {
        let fields: [&[u16]; 10] = [&[65], &[66], &[67], &[68], &[69], &[70], &[71], &[72], &[73], &[74]];
        let style = String::from_utf16(&sheet(0, &fields).unwrap()).unwrap();
        for selector in [".A {", ".B.C {", ".D.E {", ".F.G pre {", ".H.I blockquote {", "var(J, #ccc)"] {
            assert!(style.contains(selector));
        }
        assert!(sheet(0, &fields[..9]).is_none());
        assert!(sheet(1, &fields).is_none());
        assert!(sheet(5, &[]).is_none());
    }

    #[test]
    fn signature_namespace_and_utf16_are_preserved() {
        let name = [64, 64, 0, 0xd800, 10];
        let css = sheet(2, &[&name, &[83], &[83], &[76]]).unwrap();
        assert_eq!(css.windows(name.len()).filter(|w| *w == name.as_slice()).count(), 2);
        let legacy = String::from_utf16(&sheet(2, &[&[80], &[76], &[76], &[76]]).unwrap()).unwrap();
        assert!(legacy.contains(".L { opacity: 0.5; }"));
        assert!(!legacy.contains("pre.P .L"));
        let named = String::from_utf16(&sheet(2, &[&[80], &[83], &[83], &[76]]).unwrap()).unwrap();
        assert!(named.contains(".S, pre.P .L { opacity: 0.5; }"));
    }

    #[test]
    fn canvas_preserves_legacy_whitespace_and_alpha() {
        let style = |dark, alpha, share| canvas(dark, Color(alpha), Color(0x80123456), Color(0), Color(0xff00000a), share);
        let light = style(false, 0xff000000, 0);
        assert!(light.starts_with(EDGES));
        assert!(light.contains("color: #12345680; }\n\n:where("));
        let translucent = style(true, 0x99000000, 0);
        assert!(translucent.ends_with('\n'));
        assert!(!translucent.contains("white-matte"));
        let dark = style(true, 0xff000000, 0);
        assert!(dark.starts_with("        [data-email-reader-text-edge]"));
        assert!(dark.contains("        :where([data-email-reader-white-paper]) {\n  background-color: #000000ff"));
        assert!(dark.contains("0%, #00000aff)"));
        assert!(style(true, 0xff000000, 40).contains("40%, #12345680)"));
    }
}
