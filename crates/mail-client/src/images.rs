// Only explicit user requests may contact image hosts. The document itself never has network access.
use crate::cache;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fmt::Write,
    fs,
    io::Read,
    net::{IpAddr, ToSocketAddrs},
    path::Path,
    time::{Duration, Instant},
};

const MARK: &str = "<!--bm-image:";
const MAX: usize = 2 * 1024 * 1024;
const MAX_PRESENTATION_TOKEN: usize = 16 * 1024;
const MAX_RESPONSE: usize = 6 * 1024 * 1024;
const MAX_MARKERS: usize = 32;

// A successful raster already resides in the response string. Retain only
// its source token and byte range, never another copy of the data URI.
// The output is append-only for this operation, so offsets survive growth.
#[derive(Clone)]
enum RasterPrefix<'a> {
    Fresh(&'static str, &'a [u8]),
    Existing(std::ops::Range<usize>),
}
impl RasterPrefix<'_> {
    fn len(&self) -> usize {
        match self {
            Self::Fresh(kind, bytes) => r#"<img src="data:image/;base64,""#.len() + kind.len() + bytes.len().div_ceil(3) * 4,
            Self::Existing(range) => range.len(),
        }
    }

    fn append(self, html: &mut String) -> std::ops::Range<usize> {
        let start = html.len();
        match self {
            Self::Fresh(kind, bytes) => {
                // Encode into the response once. Leave room for the closing
                // attributes so a large URI need not grow just for the suffix.
                html.reserve(self.len() + 256);
                html.push_str("<img src=\"data:image/");
                html.push_str(kind);
                html.push_str(";base64,");
                STANDARD.encode_string(bytes, html);
                html.push('"');
            }
            Self::Existing(range) => html.extend_from_within(range),
        }
        start..html.len()
    }
}
struct ImageMemo<'a> {
    entries: [(&'a str, usize, usize); MAX_MARKERS],
    len: usize,
}
impl<'a> ImageMemo<'a> {
    fn new() -> Self { Self { entries: [("", 0, 0); MAX_MARKERS], len: 0 } }
    fn get(&self, token: &str) -> Option<std::ops::Range<usize>> {
        self.entries[..self.len].iter().find(|(old, _, _)| *old == token)
            .map(|(_, start, end)| *start..*end)
    }
    fn remember(&mut self, token: &'a str, range: std::ops::Range<usize>) {
        debug_assert!(self.len < MAX_MARKERS);
        self.entries[self.len] = (token, range.start, range.end);
        self.len += 1;
    }
}

fn public(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(v) => {
            !v.is_private()
                && !v.is_loopback()
                && !v.is_link_local()
                && !v.is_documentation()
                && !matches!(
                    v.octets(),
                    [0 | 224..=255, ..] | [100, 64..=127, ..] | [198, 18..=19, ..] | [192, 0, 0, _]
                )
        }
        IpAddr::V6(v) => {
            (0x2000..0x4000).contains(&v.segments()[0])
                && !matches!(v.segments(), [0x2001, 0 | 0xdb8, ..] | [0x2002, ..])
        }
    }
}

fn allowed(src: &str) -> bool {
    src.len() <= 4096 && url::Url::parse(src).is_ok_and(|u|
        u.scheme()=="https" && u.port().is_none() && u.username().is_empty() && u.password().is_none()
        && matches!(u.host(), Some(url::Host::Domain(name)) if name.contains('.') && !name.ends_with(".local")))
}

pub fn marker(src: &str) -> Option<String> {
    allowed(src).then(|| format!("{MARK}{}-->", STANDARD.encode(src)))
}

pub(crate) use mail_backend::passive_action::web_url;

// Image responses on Android are line-framed. Preserve attribute text
// without allowing even an encoded marker's CR/LF to create a new slot.
fn picture_attribute(html: &mut String, text: &str) {
    for c in text.chars() {
        match c {
            '&' => html.push_str("&amp;"),
            '<' => html.push_str("&lt;"),
            '>' => html.push_str("&gt;"),
            '"' => html.push_str("&quot;"),
            '\'' => html.push_str("&#39;"),
            '\r' => html.push_str("&#13;"),
            '\n' => html.push_str("&#10;"),
            c => html.push(c),
        }
    }
}

// Preserve only the same bounded picture properties admitted by the
// passive reader. No sender CSS, HTML, remote src or event handler is
// carried in the optional marker payload. The source token remains the
// cache identity, independent of how each occurrence is presented.
pub(crate) struct PicturePresentation<'a> {
    pub align: Option<&'a str>,
    pub link: Option<&'a str>,
    pub alt: &'a str,
    pub width: Option<u16>,
    pub max_height: Option<u16>,
    pub padding: Option<[u8; 4]>,
}
impl<'a> PicturePresentation<'a> {
    pub(crate) fn write_inline(&self, html: &mut String, bytes: &[u8], limit: usize) -> bool {
        let Some(kind) = raster_kind(bytes) else { return false };
        let image = RasterPrefix::Fresh(kind, bytes);
        let start = html.len();
        if image.len() >= limit.saturating_sub(start) { return false; }
        if self.write_prefix(html, image).is_some() && html.len() <= limit { return true; }
        html.truncate(start);
        false
    }

    fn write_prefix(&self, html: &mut String, raster: RasterPrefix<'_>) -> Option<std::ops::Range<usize>> {
        let align = self.align.filter(|v| matches!(*v, "left" | "center" | "right"));
        let link = self.link.and_then(web_url);
        if let Some(align) = align {
            write!(html, "<p align=\"{align}\" style=\"margin:0;max-width:100%;\">").ok()?;
        }
        if let Some(link) = link {
            html.push_str("<a href=\"");
            picture_attribute(html, link);
            html.push_str("\">");
        }
        let image = raster.append(html);
        html.push_str(" alt=\"");
        picture_attribute(html, self.alt);
        html.push_str("\" style=\"box-sizing:border-box;max-width:100%;height:auto;vertical-align:middle;");
        if let Some(w) = self.width {
            write!(html, "width:{}px;", w.clamp(2, 1024)).ok()?;
        } else if let Some(h) = self.max_height {
            write!(html, "max-height:{}px;", h.clamp(2, 1024)).ok()?;
        }
        if let Some([top,right,bottom,left]) = self.padding {
            write!(html, "padding:{}px {}px {}px {}px;", top.min(32), right.min(48), bottom.min(32), left.min(48)).ok()?;
        }
        html.push_str("\">");
        if link.is_some() { html.push_str("</a>"); }
        if align.is_some() { html.push_str("</p>"); }
        Some(image)
    }

    // A linked remote picture is often the entire call to action. Keep its
    // bounded, escaped alt label available before consent/when unavailable.
    // These exact paired boundaries are emitted exclusively by this typed
    // writer and removed only after a successful same-slot raster render.
    pub(crate) fn linked_fallback(&self) -> Option<String> {
        let link = self.link.and_then(web_url)?;
        if self.alt.trim().is_empty() {
            return None;
        }
        let align = self.align.filter(|v| matches!(*v, "left" | "center" | "right"));
        let mut html = String::from("<!--bm-link-fallback-->");
        if let Some(align) = align {
            write!(html, "<p align=\"{align}\" style=\"margin:0;max-width:100%;\">").ok()?;
        }
        html.push_str("<a href=\"");
        picture_attribute(&mut html, link);
        html.push_str("\">");
        picture_attribute(&mut html, self.alt);
        html.push_str("</a>");
        if align.is_some() { html.push_str("</p>"); }
        html.push_str("<!--/bm-link-fallback-->");
        Some(html)
    }

    pub(crate) fn marker(&self, src: &str) -> Option<String> {
        let mut mark = marker(src)?;
        let data = json!([self.align, self.link.and_then(web_url), self.alt, self.width, self.max_height, self.padding]);
        let token = STANDARD.encode(serde_json::to_vec(&data).ok()?);
        if token.len() > MAX_PRESENTATION_TOKEN { return None; }
        mark.truncate(mark.len() - 3);
        mark.push(':');
        mark.push_str(&token);
        mark.push_str("-->");
        Some(mark)
    }

    fn from_metadata(value: &'a Value) -> Option<Self> {
        let fields = value.as_array()?;
        if fields.len() != 6 { return None; }
        let align = if fields[0].is_null() { None } else {
            Some(fields[0].as_str().filter(|v| matches!(*v, "left" | "center" | "right"))?)
        };
        // A link is admitted again on reconstruction, rather than trusting
        // encoded text as an href. Invalid targets leave a passive image.
        let link = if fields[1].is_null() { None } else { fields[1].as_str().and_then(web_url) };
        let alt = fields[2].as_str()?;
        if alt.chars().take(257).count() > 256 { return None; }
        fn dimension(v: &Value) -> Option<Option<u16>> {
            if v.is_null() { return Some(None); }
            Some(Some(v.as_u64()?.try_into().ok()?))
        }
        let width = dimension(&fields[3])?;
        let max_height = dimension(&fields[4])?;
        if width.is_some_and(|w| !(2..=1024).contains(&w))
            || max_height.is_some_and(|h| !(2..=1024).contains(&h))
            || (width.is_some() && max_height.is_some()) { return None; }
        let padding = if fields[5].is_null() { None } else {
            let p = fields[5].as_array()?;
            if p.len() != 4 { return None; }
            let mut out = [0; 4];
            for (i, limit) in [32, 48, 32, 48].into_iter().enumerate() {
                let n = p[i].as_u64()?;
                if n > limit { return None; }
                out[i] = n as u8;
            }
            Some(out)
        };
        Some(Self { align, link, alt, width, max_height, padding })
    }
}

// Only check container framing here. Native readers own decoding. A
// signature by itself must not retire a linked picture's visible fallback.
fn raster_kind(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() > MAX { return None; }
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR") && bytes.len() >= 57
        && bytes[33..].windows(12).rev().any(|w| w == b"\0\0\0\0IEND\xae\x42\x60\x82")
    {
        Some("png")
    } else if bytes.starts_with(b"\xff\xd8\xff") && bytes.len() >= 16
        && bytes.windows(2).rev().any(|w| w == b"\xff\xd9")
    {
        Some("jpeg")
    } else if (bytes.starts_with(b"GIF89a") || bytes.starts_with(b"GIF87a"))
        && bytes.len() >= 26 && bytes[13..].contains(&0x3b)
    {
        Some("gif")
    } else if bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP")
        && bytes.len() >= 20 && matches!(&bytes[12..16], b"VP8 " | b"VP8L" | b"VP8X")
    {
        let size = u32::from_le_bytes(bytes[4..8].try_into().ok()?) as usize;
        (12..=bytes.len() - 8).contains(&size).then_some("webp")
    } else {
        None
    }
}

fn fetch(agent: &ureq::Agent, src: &str) -> Option<Vec<u8>> {
    let r = agent.get(src).call().ok()?;
    if r.status() != 200 {
        return None;
    }
    let mut bytes = vec![];
    r.into_reader()
        .take((MAX + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    (bytes.len() <= MAX).then_some(bytes)
}

fn trim(dir: &Path) {
    let Ok(files) = fs::read_dir(dir) else { return };
    let mut files: Vec<_> = files
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            (e.path().extension()? == "img").then_some((m.modified().ok()?, m.len(), e.path()))
        })
        .collect();
    files.sort_unstable();
    let mut used = 0;
    for (i, (_, size, path)) in files.into_iter().rev().enumerate() {
        used += size;
        if i >= 512 || used > 64 * 1024 * 1024 {
            let _ = fs::remove_file(path);
        }
    }
}

fn image_agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .redirects(0)
        .try_proxy_from_env(false)
        .timeout(Duration::from_secs(4))
        .resolver(|addr: &str| {
            Ok(addr
                .to_socket_addrs()?
                .filter(|a| public(a.ip()))
                .collect::<Vec<_>>())
        })
        .build()
}

pub fn load(request: &Value) -> Result<Value, &'static str> {
    // Cached-only rendering must not initialize a network client.
    let mut agent = None;
    load_with(request, |path| cache::read_limited(path, MAX), |src| fetch(agent.get_or_insert_with(image_agent), src))
}

fn load_with(
    request: &Value,
    mut read_image: impl FnMut(&Path) -> Option<Vec<u8>>,
    mut fetch_image: impl FnMut(&str) -> Option<Vec<u8>>,
) -> Result<Value, &'static str> {
    let dir = Path::new(request["path"].as_str().ok_or("Missing image directory")?);
    if !dir.is_absolute() {
        return Err("Invalid image directory");
    }
    cache::private_dir(dir).map_err(|_| "Image cache unavailable")?;
    let rich = request["id"].as_str().ok_or("Missing document")?;
    let fetch_allowed = request["enabled"] == true;
    let start = Instant::now();
    let mut memo = ImageMemo::new();
    let mut chunks = rich.split(MARK);
    let mut html = chunks.next().unwrap_or_default().to_owned();
    let mut changed = false;
    let mut missing = false;
    let mut limited = false;
    for (i, chunk) in chunks.enumerate() {
        let Some((token, mut tail)) = chunk.split_once("-->") else {
            continue;
        };
        let (token, encoded_presentation) = token.split_once(':')
            .map_or((token, None), |(src, metadata)| (src, Some(metadata)));
        if i < MAX_MARKERS && token.len() < 5600 && html.len() < MAX_RESPONSE {
            let metadata = encoded_presentation.and_then(|encoded| {
                if encoded.len() > MAX_PRESENTATION_TOKEN { return None; }
                serde_json::from_slice::<Value>(&STANDARD.decode(encoded).ok()?).ok()
            });
            let presentation = metadata.as_ref().and_then(PicturePresentation::from_metadata);
            if encoded_presentation.is_some() && presentation.is_none() {
                missing = true;
                html.push_str(tail);
                continue;
            }
            let existing = memo.get(token);
            // Never memoize failures: an unavailable source keeps the
            // existing per-occurrence fallback/authorized retry semantics.
            let fresh = if existing.is_none() {
                let path = dir.join(format!("{:x}.img", Sha256::digest(token)));
                read_image(&path)
                    .and_then(|bytes| Some((raster_kind(&bytes)?, bytes)))
                    .or_else(|| {
                        if !fetch_allowed || start.elapsed() > Duration::from_secs(10) {
                            return None;
                        }
                        let src = String::from_utf8(STANDARD.decode(token).ok()?).ok()?;
                        if !allowed(&src) {
                            return None;
                        }
                        let bytes = fetch_image(&src)?;
                        let kind = raster_kind(&bytes)?;
                        if cache::write(&path, &bytes).is_ok() {
                            changed = true;
                        }
                        Some((kind, bytes))
                    })
            } else { None };
            let image = existing.clone().map(RasterPrefix::Existing)
                .or_else(|| fresh.as_ref().map(|(kind, bytes)| RasterPrefix::Fresh(kind, bytes)));
            if let Some(image) = image {
                let start = html.len();
                // Check before encoding or duplicating a potentially multi-MiB
                // source. Only a complete fitted replacement consumes its label.
                let range = if image.len() >= MAX_RESPONSE - start {
                    None
                } else if let Some(presentation) = &presentation {
                    presentation.write_prefix(&mut html, image)
                } else {
                    let range = image.append(&mut html);
                    html.push('>');
                    Some(range)
                };
                let Some(range) = range.filter(|_| html.len() <= MAX_RESPONSE) else {
                    html.truncate(start);
                    limited = true;
                    html.push_str(tail);
                    continue;
                };
                if let Some(fallback) = presentation.as_ref().and_then(PicturePresentation::linked_fallback) {
                    tail = tail.strip_prefix(&fallback).unwrap_or(tail);
                }
                if existing.is_none() {
                    memo.remember(token, range);
                }
            } else {
                missing = true
            }
        } else {
            // Deterministic marker/response limits cannot be retried.
            // Preserve the original fallback and tail.
            limited = true;
        }
        html.push_str(tail);
    }
    if changed {
        trim(dir)
    }
    let mut result = json!({"missing":missing,"limited":limited});
    result["html"] = Value::String(html);
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn small_png() -> Vec<u8> {
        STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap()
    }

    #[test]
    fn bounded_inline_rasters_preserve_exact_sources_and_rollback_on_overflow() {
        // Solid 4x4 synthetic images, produced by the system image codecs.
        let action = PicturePresentation { align: None, link: Some("https://example.org/open"),
            alt: "View", width: Some(48), max_height: None, padding: None };
        for (kind, bytes) in [
            ("png", small_png()),
            ("jpeg", STANDARD.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsOCwkJDRENDg8QEBEQCgwSExIQEw8QEBD/2wBDAQMDAwQDBAgEBAgQCwkLEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBD/wAARCAAEAAQDAREAAhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/xAAVAQEBAAAAAAAAAAAAAAAAAAAGCf/EABQRAQAAAAAAAAAAAAAAAAAAAAD/2gAMAwEAAhEDEQA/AD3VTB3/2Q==").unwrap()),
            ("gif", STANDARD.decode("R0lGODlhBAAEAPAAAAAA/wAAACH5BAAAAAAALAAAAAAEAAQAAAIEhI8JBQA7").unwrap()),
            ("webp", STANDARD.decode("UklGRjgAAABXRUJQVlA4ICwAAACQAQCdASoEAAQAAgA0JaACdLoAA5gA/vmTb/+QH/+QH/+QH/8gP+IXeyAwAA==").unwrap()),
        ] {
            let mut html = String::from("before");
            assert!(action.write_inline(&mut html, &bytes, MAX_RESPONSE));
            let expected = format!("data:image/{kind};base64,{}", STANDARD.encode(&bytes));
            assert!(html.contains(&expected) && html.ends_with("</a>"));
            let mut edge = String::from("before");
            assert!(!action.write_inline(&mut edge, &bytes, html.len() - 1));
            assert_eq!(edge, "before");
            assert!(action.write_inline(&mut edge, &bytes, html.len()));
            assert_eq!(edge, html);
        }
    }

    #[test]
    fn truncated_picture_never_retires_the_only_button_label() {
        let fixture = ImageLimitFixture::new("broken-action");
        let action = PicturePresentation { align: None, link: Some("https://example.org/open"),
            alt: "Read & review", width: Some(128), max_height: None, padding: None };
        let marker = action.marker("https://example.invalid/cached.png").unwrap();
        let fallback = action.linked_fallback().unwrap();
        let request = json!({"path":fixture.0, "id":format!("{marker}{fallback}next"), "enabled":false});
        let png = small_png();
        for bytes in [&png[..8], &png[..png.len()-12], b"GIF89a", b"\xff\xd8\xff", b"RIFF\x30\0\0\0WEBP"] {
            let reply = load_with(&request, |_| Some(bytes.to_vec()), |_| panic!("offline")).unwrap();
            assert_eq!(reply["missing"], true);
            assert_eq!(reply["html"], format!("{fallback}next"));
        }
    }

    #[test]
    fn last_image_cannot_cross_response_limit_or_consume_the_action() {
        let fixture = ImageLimitFixture::new("last-image");
        let action = PicturePresentation { align: None, link: Some("https://example.org/open"),
            alt: "Review", width: Some(128), max_height: None, padding: None };
        let marker = action.marker("https://example.invalid/cached.png").unwrap();
        let fallback = action.linked_fallback().unwrap();
        let prefix = "x".repeat(6 * 1024 * 1024 - 128);
        let result = fixture.run(format!("{prefix}{marker}{fallback}next"));
        assert_eq!(result["limited"], true);
        assert_eq!(result["missing"], false);
        let html = result["html"].as_str().unwrap();
        assert_eq!(html.strip_prefix(&prefix), Some(format!("{fallback}next").as_str()));
    }

    struct ImageLimitFixture(std::path::PathBuf);
    impl ImageLimitFixture {
        fn new(label: &str) -> Self {
            let dir = std::env::temp_dir().join(format!("bm-img-limit-{label}-{}", std::process::id()));
            fs::create_dir(&dir).unwrap();
            cache::private_dir(&dir).unwrap();
            let token = STANDARD.encode("https://example.invalid/cached.png");
            let path = dir.join(format!("{:x}.img", Sha256::digest(&token)));
            cache::write(&path, &small_png()).unwrap();
            Self(dir)
        }
        fn run(&self, body: String) -> Value {
            load(&json!({"path":self.0,"id":body,"enabled":false})).unwrap()
        }
        fn cached_marker() -> String { marker("https://example.invalid/cached.png").unwrap() }
    }
    impl Drop for ImageLimitFixture { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); } }

    #[test]
    fn repeated_cached_raster_reads_once_without_retaining_another_image() {
        let fixture = ImageLimitFixture::new("repeat-source");
        // A valid small PNG with a harmless ancillary text chunk, sized to
        // the same 77,048-byte synthetic cached-source performance fixture.
        let mut png = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        let iend = png.split_off(png.len() - 12);
        let data_len = 77_048 - png.len() - iend.len() - 12;
        let mut text = b"Description\0".to_vec();
        text.resize(data_len, b'x');
        let mut crc = !0u32;
        for byte in b"tEXt".iter().chain(&text) {
            crc ^= u32::from(*byte);
            for _ in 0..8 { crc = (crc >> 1) ^ (0xedb88320 & (0u32.wrapping_sub(crc & 1))); }
        }
        png.extend_from_slice(&(data_len as u32).to_be_bytes());
        png.extend_from_slice(b"tEXt");
        png.extend_from_slice(&text);
        png.extend_from_slice(&(!crc).to_be_bytes());
        png.extend_from_slice(&iend);
        assert_eq!(png.len(), 77_048);
        let token = STANDARD.encode("https://example.invalid/cached.png");
        let path = fixture.0.join(format!("{:x}.img", Sha256::digest(token)));
        fs::write(&path, &png).unwrap();
        let mark = ImageLimitFixture::cached_marker();
        let mut reads = 0;
        let mut bytes = 0;
        let mut network_calls = 0;
        let reply = load_with(&json!({"path":fixture.0,"id":mark.repeat(MAX_MARKERS),"enabled":false}),
            |p| {
                reads += 1;
                let data = cache::read(p)?;
                bytes += data.len();
                Some(data)
            },
            |_| { network_calls += 1; None }).unwrap();
        assert_eq!((reads, bytes, network_calls), (1, 77_048, 0));
        assert_eq!(reply["missing"], false);
        assert_eq!(reply["limited"], false);
        let expected = format!("<img src=\"data:image/png;base64,{}\">", STANDARD.encode(&png));
        assert_eq!(reply["html"], expected.repeat(MAX_MARKERS));
        // The memo can store only borrowed tokens + output offsets on stack.
        assert!(std::mem::size_of::<ImageMemo<'_>>() <= MAX_MARKERS * 4 * std::mem::size_of::<usize>() + std::mem::size_of::<usize>());
        let prefix = expected.strip_suffix('>').unwrap();
        let mut html = String::with_capacity(prefix.len() * 2);
        let first = RasterPrefix::Fresh("png", &png).append(&mut html);
        let allocated = html.as_ptr();
        assert_eq!(RasterPrefix::Existing(first).append(&mut html), prefix.len()..prefix.len()*2);
        assert_eq!(html.as_ptr(), allocated);
        assert_eq!(html, prefix.repeat(2));
    }

    #[test]
    fn missing_source_still_obeys_per_occurrence_consent_and_fallback() {
        let fixture = ImageLimitFixture::new("repeat-missing");
        let mark = marker("https://example.invalid/absent.png").unwrap();
        for enabled in [false, true] {
            let mut reads = 0;
            let mut fetches = 0;
            let reply = load_with(&json!({"path":fixture.0,"id":format!("{mark}one{mark}two"),"enabled":enabled}),
                |_| { reads += 1; None },
                |_| { fetches += 1; None }).unwrap();
            assert_eq!(reads, 2);
            assert_eq!(fetches, if enabled { 2 } else { 0 });
            assert_eq!(reply["html"], "onetwo");
            assert_eq!(reply["missing"], true);
            assert_eq!(reply["limited"], false);
        }
    }

    #[test]
    fn image_count_budget_reports_omission() {
        let fixture = ImageLimitFixture::new("count");
        let count = fixture.run(format!("{}tail", ImageLimitFixture::cached_marker().repeat(33)));
        assert_eq!(count["missing"], false);
        let html = count["html"].as_str().unwrap();
        assert_eq!(html.matches("<img ").count(), 32);
        assert!(html.ends_with("tail"));
        assert_eq!(count["limited"], true, "count budget omission receipt");
    }

    #[test]
    fn image_byte_budget_reports_omission() {
        let fixture = ImageLimitFixture::new("bytes");
        let prefix = "x".repeat(6 * 1024 * 1024);
        let byte = fixture.run(format!("{prefix}{}tail", ImageLimitFixture::cached_marker()));
        assert_eq!(byte["missing"], false);
        assert_eq!(byte["html"].as_str().unwrap().len(), prefix.len()+4);
        assert!(byte["html"].as_str().unwrap().ends_with("tail"));
        assert_eq!(byte["limited"], true, "response budget omission receipt");
    }

    #[test]
    fn image_token_budget_reports_omission() {
        let fixture = ImageLimitFixture::new("token");
        let token = fixture.run(format!("{MARK}{}-->tail", "x".repeat(5600)));
        assert_eq!(token["missing"], false);
        assert_eq!(token["html"], "tail");
        assert_eq!(token["limited"], true, "token budget omission receipt");
    }

    #[test]
    fn image_receipts_distinguish_missing_success_and_mixed() {
        let fixture = ImageLimitFixture::new("mixed");
        let mark = ImageLimitFixture::cached_marker();
        let complete = fixture.run(mark.clone());
        assert_eq!(complete["missing"], false);
        assert_eq!(complete["html"].as_str().unwrap().matches("<img ").count(), 1);
        assert_eq!(complete["limited"], false);
        let absent = marker("https://example.invalid/absent.png").unwrap();
        let missing = fixture.run(absent.clone());
        assert_eq!(missing["missing"], true);
        assert_eq!(missing["limited"], false);
        let both = fixture.run(format!("{}{}tail", absent, mark.repeat(32)));
        assert_eq!(both["missing"], true);
        assert_eq!(both["limited"], true);
        assert_eq!(both["html"].as_str().unwrap().matches("<img ").count(), 31);
    }

    #[test]
    fn remote_picture_metadata_is_bounded_rechecked_and_cache_independent() {
        let dir = std::env::temp_dir().join(format!("bm-img-presentation-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); } }
        let _cleanup = Cleanup(dir.clone());
        let src = "https://example.invalid/shared.png";
        let source_token = STANDARD.encode(src);
        let path = dir.join(format!("{:x}.img", Sha256::digest(&source_token)));
        cache::private_dir(&dir).unwrap();
        cache::write(&path, &small_png()).unwrap();
        let first = PicturePresentation { align: None, link: Some("https://example.org/first"),
            alt: r#"" onerror="unsafe"#, width: Some(23), max_height: None, padding: None };
        let second = PicturePresentation { align: Some("center"), link: Some("https://example.org/second"),
            alt: "different", width: None, max_height: Some(40), padding: Some([1,2,3,4]) };
        let forged = |value: Value| format!("{MARK}{source_token}:{}-->", STANDARD.encode(serde_json::to_vec(&value).unwrap()));
        let unsafe_link = forged(json!([null, "javascript:alert(1)", "<abc>", null, null, null]));
        let invalid_width = forged(json!([null, null, "", 1, null, null]));
        let invalid_align = forged(json!(["left\"><script>", null, "", null, null, null]));
        let invalid_padding = forged(json!([null, null, "", null, null, [33,0,0,0]]));
        let oversized = format!("{MARK}{source_token}:{}-->", "a".repeat(MAX_PRESENTATION_TOKEN+1));
        let raw = format!("before{}{}{}{}{}{}{}{}after", first.marker(src).unwrap(),
            second.marker(src).unwrap(), marker(src).unwrap(), unsafe_link,
            invalid_width, invalid_align, invalid_padding, oversized);
        let loaded = load(&json!({"path":dir, "id":raw,"enabled":false})).unwrap();
        assert_eq!(loaded["missing"], true);
        let html = loaded["html"].as_str().unwrap();
        assert_eq!(html.matches("<img src=\"data:image/png;base64,").count(), 4);
        assert_eq!(html.matches("<a href=").count(), 2);
        assert!(html.starts_with("before<a href=\"https://example.org/first\">"));
        assert!(html.contains("alt=\"&quot; onerror=&quot;unsafe\""));
        assert!(html.contains("<p align=\"center\"") && html.contains("href=\"https://example.org/second\""));
        assert!(html.contains("max-height:40px;padding:1px 2px 3px 4px;"));
        assert!(html.contains("alt=\"&lt;abc&gt;\"") && html.ends_with("after"));
        assert!(!html.contains("javascript:") && !html.contains("<script>") && !html.contains("example.invalid"));
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
    }

    #[test]
    fn linked_remote_fallback_is_visible_until_the_exact_raster_replaces_it() {
        let dir = std::env::temp_dir().join(format!("bm-img-link-fallback-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); } }
        let _cleanup = Cleanup(dir.clone());
        let source = "https://example.invalid/cta.png";
        let action = PicturePresentation { align: Some("center"),
            link: Some("https://example.org/go?q=1&other=2"), alt: "Open <invoice> & \"42\"",
            width: Some(120), max_height: None, padding: None };
        let marker = action.marker(source).unwrap();
        let fallback = action.linked_fallback().unwrap();
        assert_eq!(fallback, "<!--bm-link-fallback--><p align=\"center\" style=\"margin:0;max-width:100%;\"><a href=\"https://example.org/go?q=1&amp;other=2\">Open &lt;invoice&gt; &amp; &quot;42&quot;</a></p><!--/bm-link-fallback-->");
        assert!(PicturePresentation { link: None, ..action }.linked_fallback().is_none());
        let raw = format!("before{marker}{fallback}after");
        let request = json!({"path":dir,"id":raw,"enabled":false});
        let absent = load(&request).unwrap();
        assert_eq!(absent["missing"], true);
        assert_eq!(absent["html"], format!("before{fallback}after"));
        assert!(!absent["html"].as_str().unwrap().contains("example.invalid"));
        let path = dir.join(format!("{:x}.img",Sha256::digest(STANDARD.encode(source))));
        cache::write(&path,b"not a raster").unwrap();
        assert_eq!(load(&request).unwrap()["html"], format!("before{fallback}after"));
        fs::remove_file(&path).unwrap();
        // Real, small PNG from the passive renderer's synthetic fixture.
        let bytes = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        cache::write(&path,&bytes).unwrap();
        let mut image = String::new(); assert!(action.write_inline(&mut image, &bytes, MAX_RESPONSE));
        let loaded = load(&request).unwrap();
        assert_eq!(loaded["missing"],false);
        assert_eq!(loaded["html"],format!("before{image}after"));
        assert_eq!(loaded["html"].as_str().unwrap().matches("<a href=").count(),1);
        let forged = fallback.replace("Open &lt;invoice&gt;","Other");
        let mismatch = load(&json!({"path":dir,"id":format!("{marker}{forged}"),"enabled":false})).unwrap();
        assert_eq!(mismatch["html"], format!("{image}{forged}"), "never strip a different region");
        let slot_only = load(&json!({"path":dir,"id":format!("{marker}\n"),"enabled":false})).unwrap();
        assert_eq!(slot_only["html"], format!("{image}\n"));
        // Keep the existing fetch cap. The 33rd fallback must remain visible.
        let many = format!("{marker}{fallback}").repeat(33);
        let capped = load(&json!({"path":dir,"id":many,"enabled":false})).unwrap();
        let html = capped["html"].as_str().unwrap();
        assert_eq!(html.matches("<img src=").count(),32);
        assert_eq!(html.matches("<!--bm-link-fallback-->").count(),1);
        assert!(html.ends_with(&fallback));
        for link in [Some("javascript:alert(1)"), Some("file:///tmp/x"), None] {
            assert!(PicturePresentation { link, align:None, alt:"Open", width:None,max_height:None,padding:None }.linked_fallback().is_none());
        }
        assert!(PicturePresentation { link:Some("https://example.org/go"),align:None,alt:" \n",width:None,max_height:None,padding:None }.linked_fallback().is_none());
    }

    #[test]
    fn remote_picture_attributes_cannot_split_android_image_slots() {
        let dir = std::env::temp_dir().join(format!("bm-img-slot-framing-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); } }
        let _cleanup = Cleanup(dir.clone());
        let source = "https://example.invalid/slots.png";
        let source_token = STANDARD.encode(source);
        let png = small_png();
        let bytes = png.as_slice();
        cache::private_dir(&dir).unwrap();
        cache::write(&dir.join(format!("{:x}.img", Sha256::digest(&source_token))), bytes).unwrap();
        let first = PicturePresentation { align: None, link: Some("https://example.org/first"),
            alt: "one\r\ntwo\n\"<>&", width: Some(34), max_height: None, padding: None };
        // Forged metadata must not create a newline in the link, either.
        let hostile = json!([null, "https://example.org/\r\ninjected", "second\r\nline", null, 25, null]);
        let second = format!("{MARK}{source_token}:{}-->", STANDARD.encode(serde_json::to_vec(&hostile).unwrap()));
        // Payload.prepare appends a delimiter after every marker, including the last.
        let input = format!("{}\n{second}\n", first.marker(source).unwrap());
        let loaded = load(&json!({"path":dir, "id":input, "enabled":false})).unwrap();
        assert_eq!(loaded["missing"], false);
        let html = loaded["html"].as_str().unwrap();
        assert_eq!(html.bytes().filter(|&b| b == b'\n').count(), 2);
        assert!(html.ends_with('\n') && !html.contains('\r'));
        let slots: Vec<_> = html.split_terminator('\n').collect();
        assert_eq!(slots.len(), 2);
        let mut embedded = String::new();
        assert!(first.write_inline(&mut embedded, bytes, MAX_RESPONSE));
        assert_eq!(slots[0], embedded);
        assert!(slots[0].starts_with("<a href=\"https://example.org/first\"><img"));
        assert!(slots[0].contains("alt=\"one&#13;&#10;two&#10;&quot;&lt;&gt;&amp;\""));
        assert!(slots[1].starts_with("<img") && !slots[1].contains("href="));
        assert!(slots[1].contains("alt=\"second&#13;&#10;line\""));
        assert!(slots[1].contains("max-height:25px;") && !slots[1].contains("injected"));
    }

    #[test]
    fn remote_images_require_consent_and_cached_images_work_offline() {
        for s in [
            "file:///tmp/x",
            "http://example.org",
            "https://127.0.0.1",
            "https://a:b@example.org",
        ] {
            assert!(marker(s).is_none())
        }
        for s in [
            "127.0.0.1",
            "::1",
            "::ffff:169.254.169.254",
            "10.1.2.3",
            "fd00::1",
        ] {
            assert!(!public(s.parse().unwrap()))
        }
        let dir = std::env::temp_dir().join(format!("bm-img-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let src = "https://example.invalid/photo.png";
        let request = json!({"path":dir,"id":marker(src).unwrap()});
        assert_eq!(load(&request).unwrap()["html"], "");
        let path = dir.join(format!("{:x}.img", Sha256::digest(STANDARD.encode(src))));
        cache::write(&path, &small_png()).unwrap();
        assert!(load(&request).unwrap()["html"]
            .as_str()
            .unwrap()
            .contains("data:image/png"));
        fs::remove_dir_all(dir).unwrap();
    }
}
