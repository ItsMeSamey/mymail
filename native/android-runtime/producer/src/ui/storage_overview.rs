//! One atomic scene bind. The pinned SDK exposes the overview's input and
//! frame by C layout only (smallthingz_mail_storage.h); chart types are public.
use jni_sys::*;
use smallthingz_native_ui::{abi::{mail_chart::*, OK}, footer::Rect};

#[repr(C)]
#[derive(Default)]
struct Input {
    amounts: [u64; 14],
    known_amounts: u32,
    flags: u32,
    known_limits: u32,
    limits: [i32; 7],
    side_inset_dp: f32,
    stacked_gap_dp: f32,
}

#[repr(C)]
#[derive(Default)]
struct Frame {
    chart: ChartFrame,
    title: u32,
    notes: u32,
    totals: [u64; 6],
    known_totals: u32,
    spacing: [u32; 3],
    rows: [[u32; 2]; 8],
}

extern "C" {
    fn stui_mail_storage_v1_bind(handle: u64, previous: u64, owner: u64, input: *const Input,
        style: *const ChartStyle, output: *mut Frame) -> u32;
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeStorageOverview_bindNative(
    env: *mut JNIEnv, _: jobject, state: jlongArray, owner: jlong, amounts: jlongArray,
    flags: jint, limits: jintArray, known: jint, left: jint, top: jint, width: jint, height: jint,
    density: jfloat, light: jboolean, outline: jint, grain: jint, side: jfloat, gap: jfloat,
    annulus: jfloatArray, words: jintArray, rows: jintArray, summary: jintArray, totals: jlongArray,
    spacing: jintArray,
) -> jint {
    let j = &**env;
    for (a, n) in [(state, 2), (amounts, 14), (limits, 7), (annulus, 4), (words, 45),
        (rows, 16), (summary, 2), (totals, 6), (spacing, 3)] {
        if a.is_null() || j.GetArrayLength.unwrap()(env, a) != n { return -1; }
    }
    if left < 0 || top < 0 || width < 0 || height < 0 || !(0..=255).contains(&grain) { return -1; }
    let mut old = [0; 2];
    let mut values = [0; 14];
    let mut input = Input {
        flags: flags as u32, known_limits: known as u32, side_inset_dp: side, stacked_gap_dp: gap,
        ..Default::default()
    };
    j.GetLongArrayRegion.unwrap()(env, state, 0, 2, old.as_mut_ptr());
    j.GetLongArrayRegion.unwrap()(env, amounts, 0, 14, values.as_mut_ptr());
    j.GetIntArrayRegion.unwrap()(env, limits, 0, 7, input.limits.as_mut_ptr());
    if j.ExceptionCheck.unwrap()(env) != 0 { return -1; }
    for (i, v) in values.into_iter().enumerate() {
        if v < -1 { return -1; }
        if v >= 0 {
            input.amounts[i] = v as u64;
            input.known_amounts |= 1 << i;
        }
    }
    let style = ChartStyle {
        content: Rect { x: left as u32, y: top as u32, width: width as u32, height: height as u32 },
        density, light: (light != 0) as u32, outline_argb: outline as u32, grain_alpha: grain as u32,
    };
    let mut frame = Frame::default();
    if stui_mail_storage_v1_bind(old[0] as u64, old[1] as u64, owner as u64, &input, &style, &mut frame) != OK {
        return -1;
    }
    let chart = &frame.chart;
    if chart.count as usize > chart.commands.len() { return -1; }
    let radii = [chart.center_x, chart.center_y, chart.outer_radius, chart.inner_radius].map(|v| v as jfloat);
    let mut commands = [0; 45];
    for (out, c) in commands.chunks_exact_mut(5).zip(&chart.commands).take(chart.count as usize) {
        out.copy_from_slice(&[c.kind as jint, c.category as jint, c.ink as jint,
            c.start_degrees.to_bits() as jint, c.sweep_degrees.to_bits() as jint]);
    }
    let sizes: [jlong; 6] = std::array::from_fn(|i| {
        if frame.known_totals & (1 << i) == 0 { -1 } else { frame.totals[i] as jlong }
    });
    let status = [frame.title as jint, frame.notes as jint];
    let next = [chart.handle as jlong, chart.revision as jlong];
    j.SetFloatArrayRegion.unwrap()(env, annulus, 0, 4, radii.as_ptr());
    j.SetIntArrayRegion.unwrap()(env, words, 0, chart.count as jint * 5, commands.as_ptr());
    j.SetIntArrayRegion.unwrap()(env, rows, 0, 16, frame.rows.as_ptr().cast());
    j.SetIntArrayRegion.unwrap()(env, spacing, 0, 3, frame.spacing.as_ptr().cast());
    j.SetIntArrayRegion.unwrap()(env, summary, 0, 2, status.as_ptr());
    j.SetLongArrayRegion.unwrap()(env, totals, 0, 6, sizes.as_ptr());
    j.SetLongArrayRegion.unwrap()(env, state, 0, 2, next.as_ptr());
    chart.count as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeStorageOverview_eventNative(
    _: *mut JNIEnv, _: jobject, handle: jlong, revision: jlong, kind: jint, pointer: jlong, x: jfloat, y: jfloat,
) -> jint {
    let result = stui_mail_chart_v1_event(handle as u64, revision as u64, kind as u32, pointer as u64, x.into(), y.into());
    if result.status != OK { -1 } else if result.category == u32::MAX { 8 } else { result.category as jint }
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeStorageOverview_closeNative(
    _: *mut JNIEnv, _: jobject, handle: jlong,
) {
    stui_mail_chart_v1_close(handle as u64);
}
