//! Local MIME admission, shared by GTK and RichEdit. Keep this bound in
//! step with SmallThingz native-ui-components' reader-body gate (d30ef06).
//! The OS decoder, not this header filter, is responsible for pixel data.
const SIGNATURE: &[u8; 8] = b"\x89PNG\r\n\x1a\n";
pub(super) fn png_size(bytes: &[u8]) -> Option<(i32, i32)> {
    if bytes.len() > 128 * 1024 { return None; }
    let mut chunks = bytes.strip_prefix(SIGNATURE)?;
    let (mut size, mut pixels) = (None, false);
    // Reject alternate frames, compressed profiles/text and unknown chunks
    // before invoking the native decoder. No metadata inflation is necessary.
    while chunks.len() >= 12 {
        let length = u32::from_be_bytes(chunks[..4].try_into().ok()?) as usize;
        if length > chunks.len() - 12 { return None; }
        let block = &chunks[4..length + 8];
        let data = &block[4..];
        // The PNG decoder validates the compressed pixel payload and its
        // critical checksums. This pass reads only the bounded chunk headers.
        chunks = &chunks[length + 12..];
        match &block[..4] {
            b"IHDR" if size.is_none() && length == 13 => {
                let w = i32::from_be_bytes(data[..4].try_into().ok()?);
                let h = i32::from_be_bytes(data[4..8].try_into().ok()?);
                if !(1..=512).contains(&w) || !(1..=512).contains(&h) { return None; }
                size = Some((w, h));
            }
            _ if size.is_none() => return None,
            b"IDAT" => pixels |= !data.is_empty(),
            b"IEND" if length == 0 && chunks.is_empty() && pixels => return size,
            b"PLTE" | b"tRNS" | b"bKGD" | b"cHRM" | b"gAMA" | b"sBIT" | b"pHYs" | b"sRGB" | b"tIME" => {}
            _ => return None,
        }
    }
    None
}

#[cfg(windows)]
pub(super) fn fit(w: i32, h: i32, max_w: i32, max_h: i32) -> (i32, i32) {
    if w <= max_w && h <= max_h { return (w, h); }
    if i64::from(w) * i64::from(max_h) > i64::from(h) * i64::from(max_w) {
        (max_w, ((i64::from(h) * i64::from(max_w) / i64::from(w)) as i32).max(1))
    } else {
        (((i64::from(w) * i64::from(max_h) / i64::from(h)) as i32).max(1), max_h)
    }
}
