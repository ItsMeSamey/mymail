use std::sync::LazyLock;

const OPAQUE: u32 = 0xff00_0000;
const RGB: u32 = 0x00ff_ffff;
const SHIFTS: [u32; 3] = [0, 8, 16];

static LINEAR: LazyLock<[f64; 256]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let v = i as f64 / 255.0;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    })
});

fn channel(color: u32, shift: u32) -> u32 {
    (color >> shift) & 255
}

pub(crate) fn over(color: u32, backing: u32) -> u32 {
    match color >> 24 {
        0 => backing,
        255 => color,
        alpha => blend(backing, color, alpha),
    }
}

fn blend(from: u32, to: u32, weight: u32) -> u32 {
    SHIFTS.into_iter().fold(OPAQUE, |result, shift| {
        let a = channel(from, shift);
        let b = channel(to, shift);
        result | (((a * (255 - weight) + b * weight + 127) / 255) << shift)
    })
}

fn luminance(color: u32) -> f64 {
    0.2126 * LINEAR[channel(color, 16) as usize]
        + 0.7152 * LINEAR[channel(color, 8) as usize]
        + 0.0722 * LINEAR[channel(color, 0) as usize]
}

fn ratio(a: f64, b: f64) -> f64 {
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}

// Bound both rounding endpoints so a token above 4.5 with nearest rounding
// cannot fall below the threshold when a renderer truncates.
fn ink_ratio(ink: u32, background: u32, base: f64) -> f64 {
    let alpha = ink >> 24;
    if alpha == 255 {
        return ratio(luminance(ink), base);
    }
    let (mut low, mut high) = (OPAQUE, OPAQUE);
    for shift in SHIFTS {
        let weighted = channel(ink, shift) * alpha + channel(background, shift) * (255 - alpha);
        low |= (weighted / 255) << shift;
        high |= ((weighted + 254) / 255) << shift;
    }
    let lo = luminance(low);
    let hi = luminance(high);
    if base <= lo {
        ratio(lo, base)
    } else if base >= hi {
        ratio(hi, base)
    } else {
        1.0
    }
}

pub(crate) fn foreground(ink: u32, backing: u32) -> u32 {
    let alpha = ink >> 24;
    if alpha == 0 || backing >> 24 != 255 {
        return ink;
    }
    let base = luminance(backing);
    if ink_ratio(ink, backing, base) >= 4.5 {
        return ink;
    }
    let opaque = ink | OPAQUE;
    let alpha_only = alpha < 255 && ratio(luminance(opaque), base) >= 4.5;
    let pole = if ratio(0.0, base) >= ratio(1.0, base) { OPAQUE } else { u32::MAX };
    let candidate = |weight| {
        if alpha_only { (weight << 24) | (ink & RGB) } else { blend(opaque, pole, weight) }
    };
    let (mut low, mut high) = (if alpha_only { alpha } else { 0 }, 255);
    while high - low > 1 {
        let mid = (low + high) / 2;
        if ink_ratio(candidate(mid), backing, base) >= 4.5 {
            high = mid;
        } else {
            low = mid;
        }
    }
    candidate(high)
}

#[cfg(any(target_os = "android", test))]
mod canvas {
    use super::OPAQUE;

    const ROOT: &[u8] = b"<html data-email-reader";
    const HEAD: &[u8] = b"<head>";
    const PREFIX: &[u8] = b"<head><style>/*mail-reader-surface:";
    const LAST_ROOT: usize = 1200;
    const HEAD_DISTANCE: usize = 640;
    pub(super) const CANVAS_PREFIX_LIMIT: usize = LAST_ROOT + HEAD_DISTANCE + PREFIX.len() + 8;

    fn starts_with(haystack: &[u16], needle: &[u8]) -> bool {
        haystack.len() >= needle.len()
            && haystack.iter().zip(needle).all(|(&word, &byte)| word == u16::from(byte))
    }

    fn find(haystack: &[u16], needle: &[u8], last_start: usize) -> Option<usize> {
        haystack.windows(needle.len()).take(last_start + 1).position(|w| starts_with(w, needle))
    }

    pub(super) fn reader_canvas(html: &[u16], mut non_ascii_digit: impl FnMut(u16) -> Option<u32>) -> u32 {
        // Java String offsets count UTF-16 units, not Unicode scalars or UTF-8 bytes.
        let html = &html[..html.len().min(CANVAS_PREFIX_LIMIT)];
        let Some(root) = find(html, ROOT, LAST_ROOT) else { return 0 };
        let Some(head) = find(&html[root..], HEAD, HEAD_DISTANCE) else { return 0 };
        let suffix = &html[root + head..];
        if !starts_with(suffix, PREFIX) {
            return 0;
        }
        let value = &suffix[PREFIX.len()..];
        if value.len() < 8 || !starts_with(&value[6..], b"*/") {
            return 0;
        }
        let mut color = 0;
        for &unit in &value[..6] {
            let digit = match u8::try_from(unit) {
                Ok(byte) if byte.is_ascii() => char::from(byte).to_digit(16),
                _ => non_ascii_digit(unit),
            };
            let Some(digit) = digit else { return 0 };
            color = (color << 4) | digit;
        }
        color | OPAQUE
    }

}

#[cfg(target_os = "android")]
mod android {
    use super::{foreground, over};
    use super::canvas::{reader_canvas, CANVAS_PREFIX_LIMIT};
    use std::panic::{catch_unwind, AssertUnwindSafe};
    use jni::JNIEnv;
    use jni::objects::{JClass, JString, JValue};
    use jni::sys::jint;

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_nativeOver(
        _: JNIEnv, _: JClass, color: jint, backing: jint,
    ) -> jint {
        over(color as u32, backing as u32) as jint
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_nativeForeground(
        mut env: JNIEnv,
        _: JClass,
        ink: jint,
        backing: jint,
    ) -> jint {
        guarded(&mut env, |_| foreground(ink as u32, backing as u32) as jint)
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_nativeReaderCanvas(
        mut env: JNIEnv,
        _: JClass,
        html: JString,
    ) -> jint {
        guarded(&mut env, |env| read_canvas(env, html))
    }

    fn guarded<'local>(env: &mut JNIEnv<'local>, call: impl FnOnce(&mut JNIEnv<'local>) -> jint) -> jint {
        match catch_unwind(AssertUnwindSafe(|| call(env))) {
            Ok(value) => value,
            Err(_) => {
                if matches!(env.exception_check(), Ok(false)) {
                    let _ = env.throw_new("java/lang/IllegalStateException", "Reader color processing failed");
                }
                0
            }
        }
    }

    fn read_canvas(env: &mut JNIEnv, html: JString) -> jint {
        let string = html.as_raw();
        if string.is_null() {
            let _ = env.throw_new("java/lang/NullPointerException", "html");
            return 0;
        }

        let raw = env.get_raw();
        let mut prefix = [0u16; CANVAS_PREFIX_LIMIT];
        // SAFETY: the live JNI environment and non-null java.lang.String are supplied by
        // the VM. The region is bounded by both the string length and the stack buffer.
        let length = unsafe {
            let api = &**raw;
            let Some(length) = api.GetStringLength else { return 0 };
            let Some(region) = api.GetStringRegion else { return 0 };
            let len = (length(raw, string) as usize).min(prefix.len());
            region(raw, string, 0, len as jint, prefix.as_mut_ptr());
            len
        };
        if !matches!(env.exception_check(), Ok(false)) {
            return 0;
        }
        reader_canvas(&prefix[..length], |unit| {
            // Preserve the platform Unicode tables for uncommon non-ASCII digits.
            let digit = env.call_static_method(
                "java/lang/Character", "digit", "(CI)I", &[JValue::Char(unit), JValue::Int(16)],
            ).ok()?.i().ok()?;
            u32::try_from(digit).ok()
        }) as jint
    }
}

#[cfg(test)]
mod tests {
    use super::{canvas::reader_canvas, foreground, over};

    fn canvas(html: impl AsRef<str>) -> u32 {
        reader_canvas(&html.as_ref().encode_utf16().collect::<Vec<_>>(), |unit| {
            if (0xff10..=0xff19).contains(&unit) {
                Some(u32::from(unit - 0xff10))
            } else {
                None
            }
        })
    }

    #[test]
    fn canvas_bounds_use_utf16_units() {
        let root = "<html data-email-reader";
        let head = "<head><style>/*mail-reader-surface:F23Ab４*/";
        let boundary = format!("{}{root}{}{head}", "🧪".repeat(600), " ".repeat(640 - root.len()));
        assert_eq!(canvas(&boundary), 0xfff2_3ab4);
        assert_eq!(canvas(format!(" {boundary}")), 0);
        assert_eq!(canvas(format!("{root}{}{head}", " ".repeat(641 - root.len()))), 0);
        assert_eq!(canvas(format!("{root}<head>{head}")), 0);
    }

    #[test]
    fn keeps_readable_or_transparent_ink_and_repairs_faint_ink() {
        assert_eq!(over(0x8000_0000, 0xffff_ffff), 0xff7f_7f7f);
        assert_eq!(foreground(0x0000_0000, 0xffff_ffff), 0);
        assert_eq!(foreground(0xff00_0000, 0xffff_ffff), 0xff00_0000);
        assert_eq!(foreground(0x8000_0000, 0xffff_ffff), 0x8900_0000);
    }
}
