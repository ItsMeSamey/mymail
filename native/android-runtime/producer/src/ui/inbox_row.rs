use jni_sys::*;
use smallthingz_native_ui::mail::inbox_row::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeInboxRow_projectNative(
    _: *mut JNIEnv, _: jclass, flags: jint, threads: jint, lines: jint,
) -> jlong {
    stui_mail_inbox_row_v1_project(flags as u32, threads, lines) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeInboxRow_stacksNative(
    _: *mut JNIEnv, _: jclass, room: jint, text: jfloat, desired: jfloat,
) -> jboolean {
    stui_mail_inbox_row_v1_stacks(room, text, desired) as jboolean
}

// Retained row paint commands. Facts come only from immutable row roles and
// palette identity; text comparisons stay lazy at the Android effect position.
const REPAINT: u8 = 1;
const STATUS: u8 = 2;
const TITLE: u8 = 4;
const COUNT: u8 = 8;
const DATE: u8 = 16;
const SUFFIX: u8 = 32;
const STAR: u8 = 64;

fn retained_bind(facts: u8) -> u8 {
    let unbound = facts & 1 != 0;
    let unread_changed = facts & 32 != 0;
    let title_changed = unbound || unread_changed || facts & 64 != 0;
    (if facts & (2 | 4) != 0 { REPAINT } else { 0 })
        | (if facts & (2 | 8) != 0 { STATUS } else { 0 })
        | (if title_changed { TITLE } else { 0 })
        | (if unbound { COUNT } else { 0 })
        | (if unbound || unread_changed { DATE } else { 0 })
        | (if facts & 128 != 0 { SUFFIX } else { 0 })
        | (if facts & (2 | 16) != 0 { STAR } else { 0 })
}

fn avatar_bind(facts: u8) -> u8 {
    let (selected, shown, photo) = (facts & 1 != 0, facts & 2 != 0, facts & 4 != 0);
    // Artwork admitted, selected/photo/tinted surface, tinted outline.
    u8::from(shown && !selected)
        | (if selected { 2 } else if photo { 4 } else { 8 })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_list_ui_component_organism_InboxRebind_plansV1(
    env: *mut JNIEnv, _: jobject,
) -> jbyteArray {
    let table: [i8; 264] = std::array::from_fn(|i| {
        (if i < 256 { retained_bind(i as u8) } else { avatar_bind((i - 256) as u8) }) as i8
    });
    let jni = &**env;
    let out = jni.NewByteArray.unwrap()(env, table.len() as jsize);
    if !out.is_null() { jni.SetByteArrayRegion.unwrap()(env, out, 0, table.len() as jsize, table.as_ptr()); }
    out
}

// This is the existing Android layout contract, distinct from the newer
// component's date-only third line. Android retains View.measure / text shaping.
const HEADER_PARTS: usize = 6;
const METRICS: usize = HEADER_PARTS * 5;

#[derive(Clone, Copy)]
struct Part {
    width: i32,
    height: i32,
    baseline: i32,
    start: i32,
    end: i32,
}

impl Part {
    fn outer(self) -> i32 { self.start + self.width + self.end }
}

fn baseline_line(parts: &[Part]) -> (i32, i32) {
    let (mut ascent, mut descent, mut height) = (0, 0, 0);
    for part in parts {
        height = height.max(part.height);
        if part.baseline >= 0 {
            ascent = ascent.max(part.baseline);
            descent = descent.max(part.height - part.baseline);
        }
    }
    (ascent, height.max(ascent + descent))
}

fn layout_header(
    words: &[i32; METRICS], available: i32, start: i32, top: i32, end: i32, bottom: i32, stacked: bool,
) -> (jlong, [i32; HEADER_PARTS * 2]) {
    let parts: [Part; HEADER_PARTS] = std::array::from_fn(|i| {
        let [width, height, baseline, start, end] = std::array::from_fn(|word| words[i * 5 + word]);
        Part { width, height, baseline, start, end }
    });
    let split = if stacked { 3 } else { HEADER_PARTS };
    let (first_ascent, first_height) = baseline_line(&parts[..split]);
    let (meta_ascent, meta_height) = baseline_line(&parts[split..]);
    let meta_top = top + first_height;
    let first_baseline = top + first_ascent;
    let title = parts[2];
    let title_top = first_baseline - title.baseline;
    let mut lead = start;
    let frames: [[i32; 2]; HEADER_PARTS] = std::array::from_fn(|i| {
        let p = parts[i];
        // For the last two children report distance from the end to the start
        // edge; the parent may lay out this ViewGroup at a width other than measured.
        let x = match i {
            4 => end + p.width + p.end + parts[5].outer(),
            5 => end + p.width + p.end,
            3 if stacked => start + p.start,
            _ => {
                let x = lead + p.start;
                lead += p.outer();
                x
            }
        };
        let y = if p.baseline >= 0 {
            (if i < split { first_baseline } else { meta_top + meta_ascent }) - p.baseline
        } else if i == 4 {
            if i < split { top } else { meta_top }
        } else {
            title_top + (title.height - p.height) / 2
        };
        [x, y]
    });
    let width = start + end + if stacked { available } else { parts.iter().copied().map(Part::outer).sum() };
    let height = meta_top + meta_height + bottom;
    ((i64::from(height) << 32) | i64::from(width as u32), frames.into_flattened())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_list_ui_component_organism_MessageRowHeader_layoutNative(
    env: *mut JNIEnv, _: jobject, metrics: jintArray, available: jint, start: jint, top: jint,
    end: jint, bottom: jint, stacked: jboolean,
) -> jlong {
    if !crate::arrays::sized(env, metrics, METRICS as jsize) {
        crate::arrays::raise(env, c"java/lang/IllegalArgumentException", c"Expected six inbox header measurements");
        return 0;
    }
    let j = &**env;
    let mut words = [0; METRICS];
    j.GetIntArrayRegion.unwrap()(env, metrics, 0, METRICS as jsize, words.as_mut_ptr());
    if j.ExceptionCheck.unwrap()(env) != 0 { return 0; }
    let (size, frames) = layout_header(&words, available, start, top, end, bottom, stacked == JNI_TRUE);
    j.SetIntArrayRegion.unwrap()(env, metrics, 0, frames.len() as jsize, frames.as_ptr());
    size
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rebound_text_and_drawable_routes_are_independent() {
        assert_eq!(retained_bind(0), 0);
        assert_eq!(retained_bind(1), TITLE | COUNT | DATE);
        assert_eq!(retained_bind(2), REPAINT | STATUS | STAR);
        assert_eq!(retained_bind(4), REPAINT);
        assert_eq!(retained_bind(8), STATUS);
        assert_eq!(retained_bind(16), STAR);
        assert_eq!(retained_bind(32), TITLE | DATE);
        assert_eq!(retained_bind(64), TITLE);
        assert_eq!(retained_bind(128), SUFFIX);
        assert_eq!(retained_bind(255), 127);
        assert_eq!((0..8).map(avatar_bind).collect::<Vec<_>>(), [8, 2, 9, 2, 4, 2, 5, 2]);
    }

    #[test]
    fn compact_header_preserves_baselines_and_logical_end_on_both_lines() {
        let p = [
            3, 12, -1, 0, 4, // account marker
            18, 20, -1, 0, 2, // status
            40, 18, 13, 0, 6, // title
            16, 15, 11, 0, 4, // count
            24, 24, -1, 0, 4, // attachment
            30, 21, 16, 0, 0, // date
        ];
        assert_eq!(layout_header(&p, 180, 4, 3, 5, 2, false),
            ((29_i64 << 32) | 160, [4, 9, 11, 5, 31, 6, 77, 8, 63, 3, 35, 3]));
        assert_eq!(layout_header(&p, 180, 4, 3, 5, 2, true),
            ((49_i64 << 32) | 189, [4, 6, 11, 2, 31, 3, 4, 28, 63, 23, 35, 23]));
    }
}
