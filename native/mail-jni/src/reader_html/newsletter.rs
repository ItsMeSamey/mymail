//! Rewrite a complete rule in one pass. No per-property JNI calls, regexes
//! or JVM lists, and keep the original String object when nothing changed.
use crate::android_reader_contrast::{dark_ink, off_white, tone};
use jni_sys::{jboolean, jclass, jint, jstring, JNIEnv, JNI_TRUE};
use mail_backend::reader_css::paint::{literal, shorthand, Paint};
use mail_backend::reader_css::entries;
use std::fmt::Write;

const PAPER: i32 = 1;
const WHITE: i32 = 2;
const LIGHT: i32 = 4;
const BRIGHT: i32 = 8;
const RGB: u32 = 0x00ff_ffff;

fn island(out: &mut String, bright: bool, priority: &str) {
    let contrast = if bright { "white" } else { "black" };
    write!(out, "--mail-use-dark: {priority};--mail-use-source:initial{priority};--mail-allow-dark: {priority};--mail-allow-source:initial{priority};--mail-paper:initial{priority};--mail-offwhite:initial{priority};--mail-contrast:{contrast}{priority}").unwrap();
}

fn starts(text: &str, prefix: &str) -> bool {
    text.get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
}

fn authored_image(value: &str) -> bool {
    if value.as_bytes().windows(4).any(|s| s.eq_ignore_ascii_case(b"url(")) { return true; }
    let shape = if starts(value, "repeating-") { &value[10..] } else { value };
    ["linear-gradient(", "radial-gradient(", "conic-gradient("].iter().any(|s| starts(shape, s))
        && value.ends_with(')') && value.contains(',') && !value.contains([';', '{', '}', '"', '\''])
}

fn trim(text: &str) -> &str { text.trim_matches([' ', '\t', '\r', '\n', '\x0c']) }

struct Palette { surface: u32, ink: u32, muted: u32, link: u32 }

impl Palette {
    fn defaults(&self) -> String {
        let paper = self.surface & RGB;
        let off = off_white(self.surface, self.ink);
        let link = self.link & RGB;
        format!(":where(body[data-email-reader-adaptive-paper]){{--mail-use-dark:initial;--mail-use-source: ;--mail-allow-dark:initial;--mail-allow-source: ;--mail-paper:#{paper:06x};--mail-offwhite:#{off:06x};}}\n:where(body[data-email-reader-adaptive-paper] a:any-link){{color:var(--mail-use-dark,#{link:06x}) var(--mail-use-source,LinkText)}}")
    }

    fn foreground(&self, out: &mut String) {
        write!(out, "var(--mail-use-dark,var(--mail-ink-dark,#{:06x})) var(--mail-use-source,var(--mail-ink-source,var(--mail-contrast,black)))", self.ink & RGB).unwrap();
    }

    fn rewrite(&self, css: &str, legacy_image: bool) -> Option<String> {
        if css.contains("/*") || css.contains('\\') { return None; }
        let mut out = String::new();
        let mut units = Vec::new();
        let mut image = None;
        let mut solid = None;
        let mut has_ink = false;
        let mut ink = 0;
        let (mut start, mut copied) = (0, 0);
        for entry in entries(css) {
            let at = start;
            start += entry.len() + 1;
            let Some((property, raw)) = entry.split_once(':') else { continue; };
            let name = property.trim();
            let color = name.eq_ignore_ascii_case("color");
            let background = name.eq_ignore_ascii_case("background");
            let fill = name.eq_ignore_ascii_case("background-color");
            if !color && !background && !fill && !name.eq_ignore_ascii_case("background-image") {
                continue;
            }
            let (value, priority) = match trim(raw).rsplit_once('!') {
                Some((v, p)) if p.trim().eq_ignore_ascii_case("important") => (trim(v), " !important"),
                Some(_) => continue,
                None => (trim(raw), ""),
            };
            units.clear();
            units.extend(value.encode_utf16().take(4097));
            if color {
                has_ink = true;
                if let Some(rgb) = literal(&units, false) {
                    out.push_str(&css[copied..at]);
                    ink = tone(rgb);
                    let backing = if ink & LIGHT != 0 { "#171717" } else { "#fff" };
                    let dark = dark_ink(rgb, self.surface, self.ink, self.muted);
                    write!(out, "--mail-ink-source:{value}{priority};--mail-ink-dark:#{dark:06x}{priority};--mail-ink-backing:{backing}{priority};color:").unwrap();
                    self.foreground(&mut out);
                    out.push_str(priority);
                } else if value.eq_ignore_ascii_case("transparent") || starts(value, "rgba(") || starts(value, "hsla(") {
                    out.push_str(&css[copied..at]);
                    write!(out, "--mail-ink-source:{value}{priority};--mail-ink-dark:{value}{priority};{entry}").unwrap();
                } else { continue; }
            } else {
                let (rgb, token) = if background {
                    match shorthand(&units, false) {
                        Some(Paint::Image) => { image = Some(priority); continue; }
                        // A proven solid is ASCII, so the UTF-16 and byte offsets coincide.
                        Some(Paint::Solid { start, len, argb }) if argb >> 24 == 255 =>
                            (argb, &value[start..start + len]),
                        _ => continue,
                    }
                } else if fill {
                    let Some(rgb) = literal(&units, false) else { continue; };
                    (rgb, value)
                } else {
                    if authored_image(value) { image = Some(priority); }
                    continue;
                };
                out.push_str(&css[copied..at]);
                let flags = tone(rgb);
                solid = Some(flags);
                if flags & PAPER != 0 {
                    if background { out.push_str(entry); out.push(';'); }
                    let paper = if flags & WHITE != 0 { "--mail-paper" } else { "--mail-offwhite" };
                    write!(out, "background-color:var({paper},{token}){priority};--mail-use-dark:var(--mail-allow-dark){priority};--mail-use-source:var(--mail-allow-source){priority};--mail-contrast:black{priority}").unwrap();
                } else {
                    out.push_str(entry);
                    out.push(';');
                    island(&mut out, flags & LIGHT == 0, priority);
                }
            }
            copied = at + entry.len();
        }
        if copied == 0 && image.is_none() && !legacy_image { return None; }
        out.push_str(&css[copied..]);
        let bright = ink & BRIGHT != 0;
        let backing = if bright { "#222" } else { "#fff" };
        if let Some(priority) = image {
            out.push(';');
            island(&mut out, bright, priority);
            if solid.is_none_or(|flags| flags & PAPER != 0) {
                write!(out, ";background-color:var(--mail-ink-backing,{backing}){priority}").unwrap();
            }
        }
        if (solid.is_some() || image.is_some()) && !has_ink {
            out.push_str(";color:");
            self.foreground(&mut out);
        }
        if legacy_image {
            write!(out, ";background-color:var(--mail-ink-backing,{backing});").unwrap();
            island(&mut out, bright, "");
            out.push_str(";color:");
            self.foreground(&mut out);
            out.push(';');
        }
        Some(out)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_AuthoredNewsletterTheme_render(
    env: *mut JNIEnv, _: jclass, html: jstring, dark: jboolean, surface: jint, ink: jint,
    muted: jint, link: jint, original: jboolean, rows: jni_sys::jbooleanArray,
) -> jstring {
    let jni = super::env_table(env);
    if html.is_null() || jni.GetStringLength.unwrap()(env, html) > 2 * 1024 * 1024 { return html; }
    let palette = Palette {
        surface: surface as u32, ink: ink as u32, muted: muted as u32, link: link as u32,
    };
    let Some(source) = super::read(env, html) else { return super::finish(env, None); };
    let (output, extended) = authored(&source, &palette, dark == JNI_TRUE, original == JNI_TRUE);
    drop(source);
    if !rows.is_null() && jni.GetArrayLength.unwrap()(env, rows) == 1 {
        jni.SetBooleanArrayRegion.unwrap()(env, rows, 0, 1, [u8::from(extended)].as_ptr());
        if crate::buffers::exception_pending(env) { return std::ptr::null_mut(); }
    }
    output.map_or(html, |s| super::finish(env, super::write(env, s)))
}

fn authored(source: &str, palette: &Palette, dark: bool, original: bool) -> (Option<String>, bool) {
    use crate::android_reader_contrast::foreground;
    use crate::reader_paint::Node;
    use mail_backend::html_conversion::authored::{project, Facts, Theme};
    use mail_backend::reader_css::paint::gradient_backing;
    let theme = Theme {
        surface: palette.surface, ink: palette.ink, muted: palette.muted, link: palette.link,
        dark, original, tone,
        rewrite: &|css, image| match css {
            Some(s) => palette.rewrite(s, image),
            None => Some(palette.defaults()),
        },
        project: &|f: Facts, image, previous| {
            let node = Node {
                surface: palette.surface, ink: palette.ink, muted: palette.muted, dark,
                bg: f.bg, browser: f.browser, adapted: f.adapted, old: f.old, raw: f.raw, fill: f.fill,
                visible: f.visible, button: f.button, unproven: f.unproven, image: f.image,
                active: image.is_some(), obscured: f.obscured, fallback: f.fallback, matte: f.matte,
                default_link: f.default_link,
            };
            node.project(previous, |target| {
                let Some(source) = image else { return false; };
                let ink = target.unwrap_or(0xff00_0000);
                if ink >> 24 != 255 || source.is_empty() || source.len() > 3072 { return false; }
                let units: Vec<_> = source.encode_utf16().take(1025).collect();
                units.len() <= 1024 && gradient_backing(&units, ink)
                    .is_some_and(|backing| target.is_none() || foreground(ink, backing) == ink)
            })
        },
    };
    project(source, theme)
}

#[cfg(test)]
#[test]
fn authored_scene_preserves_targets_and_requires_real_row_admission() {
    let palette = Palette { surface: 0xff202020, ink: !0, muted: 0xffcccccc, link: 0xffccddff };
    let html = "<html><head><style>.preview{opacity:0}</style></head><body><table><tr><td rowspan='2' bgcolor='white'>Order <a href='#first'>Open</a></td></tr></table><p class='preview'>Brief</p></body></html>";
    let (markup, extended) = authored(html, &palette, true, false);
    let markup = markup.unwrap();
    assert!(extended && markup.contains("data-email-reader-invisible-layout"));
    assert!(markup.contains("background-color:#202020ff !important"));
    assert!(markup.contains("href=\"#first\"") && markup.contains("aria-hidden=\"true\""));
    assert!(!authored(html, &palette, true, true).1);
    assert!(!authored(&html.replace("rowspan='2'", "rowspan='+01'"), &palette, true, false).1);
    assert_eq!(authored("<p>Plain</p>", &palette, true, false), (None, false));
}

#[cfg(test)]
mod tests {
    use super::*;
    const DARK: Palette = Palette { surface: 0xff101010, ink: 0xffeeeeee, muted: 0xffaaaaaa, link: 0xff5588aa };

    #[test]
    fn preserves_quotes_order_and_case_sensitive_tokens() {
        let css = "content:'x;color:white';background:No-repeat #FFF !IMPORTANT;--MyCase:'💌';";
        let result = DARK.rewrite(css, false).unwrap();
        assert!(result.starts_with("content:'x;color:white';background:No-repeat #FFF !IMPORTANT;background-color:var(--mail-paper,#FFF) !important;"));
        assert!(result.contains(";--MyCase:'💌';;color:var("));
        assert_eq!(DARK.rewrite("background:#fff,#333; color:var(--Ink)", false), None);
    }

    #[test]
    fn blocked_images_keep_a_backing_and_unknown_declarations_stay_in_place() {
        let css = "color:white; background-image:url('cid:a;b') !important;display:grid";
        let result = DARK.rewrite(css, false).unwrap();
        assert!(result.contains("; background-image:url('cid:a;b') !important;display:grid;"));
        assert!(result.ends_with(";background-color:var(--mail-ink-backing,#222) !important"));
        assert!(DARK.rewrite("", true).unwrap().starts_with(";background-color:var(--mail-ink-backing,#fff);"));
        assert!(DARK.rewrite("/*sender*/color:#000", false).is_none());
    }
}
