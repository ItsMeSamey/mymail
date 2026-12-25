//! Byte accounting for the Settings allocation chart and the authenticated logical storage report.
//! Android supplies per-volume samples and file measurements. Cache is already included in data.
pub mod schema;
pub mod preferences;
pub mod quota;
pub mod retirement;
use core::{mem, slice};

type Bytes = Option<i64>;
type Categories = [Bytes; 8];
const UNKNOWN: i64 = -1;
const INPUT_WORDS: usize = 15;
const OUTPUT_WORDS: usize = 18;

// Stable category IDs shared with StorageBackend.kt. They are unrelated to Android resources.
#[derive(Clone, Copy)]
#[repr(usize)]
enum Category { App, Databases, Attachments, Offline, Images, OtherCache, OtherData, Rendered }
use Category::*;

#[derive(Clone, Copy)]
struct Package { app: i64, data: i64, cache: i64 }

impl Package {
    fn sample(words: &[i64]) -> Option<Self> {
        let [app, data, cache] = *words else { return None };
        (app >= 0 && data >= 0 && (0..=data).contains(&cache)).then_some(Self { app, data, cache })
    }
    fn total(self) -> Bytes { self.app.checked_add(self.data) }
}

struct Overview {
    total: Bytes,
    cache: Bytes,
    app: Bytes,
    data: Bytes,
    complete: bool,
    estimated: bool,
    residual: Bytes,
    categories: Categories,
}

fn known_sum(values: &[Bytes]) -> Bytes {
    let mut present = values.iter().flatten().copied();
    let first = present.next()?;
    present.try_fold(first, i64::checked_add)
}

fn all_sum(values: &[Bytes]) -> Bytes {
    values.iter().try_fold(0i64, |sum, value| sum.checked_add((*value)?))
}

fn settings(platform: Option<Package>, mut categories: Categories) -> Overview {
    categories[App as usize] = None;
    let known = categories[1..].iter().all(Option::is_some);
    let measured = known_sum(&categories[1..]);
    let cache = all_sum(&[categories[Images as usize], categories[OtherCache as usize],
        categories[Rendered as usize]]);
    let residual = match (platform, measured, cache) {
        (Some(p), Some(total), Some(c)) if known && c <= p.cache && total - c <= p.data - p.cache =>
            Some(p.data - total),
        _ => None,
    };
    Overview {
        total: platform.map(|p| p.data).or(measured),
        cache: platform.map(|p| p.cache).or(cache),
        app: None,
        data: platform.map(|p| p.data),
        complete: if platform.is_some() { residual.is_some() } else { known && measured.is_some() },
        estimated: platform.is_none(),
        residual,
        categories,
    }
}

fn logical(platform: Option<Package>, mut categories: Categories, inline: Bytes) -> Overview {
    categories[App as usize] = platform.map(|p| p.app).or(categories[App as usize]);
    categories[OtherCache as usize] = None;
    categories[OtherData as usize] = None;
    categories[Databases as usize] = categories[Databases as usize].zip(inline)
        .and_then(|(raw, payload)| (payload <= raw).then_some(raw - payload));
    let noncache = all_sum(&[categories[Databases as usize], categories[Attachments as usize], categories[Offline as usize]]);
    let cache = all_sum(&[categories[Images as usize], categories[Rendered as usize]]);
    if let (Some(p), Some(data), Some(c)) = (platform, noncache, cache) {
        if c <= p.cache && data <= p.data - p.cache {
            categories[OtherCache as usize] = Some(p.cache - c);
            categories[OtherData as usize] = Some(p.data - p.cache - data);
        }
    }
    Overview {
        total: match platform { Some(p) => p.total(), None => known_sum(&categories) },
        cache: platform.map(|p| p.cache),
        app: platform.map(|p| p.app),
        data: platform.map(|p| p.data),
        complete: categories[OtherData as usize].is_some(),
        estimated: platform.is_none(),
        residual: None,
        categories,
    }
}

fn reconcile(mode: i32, input: &[i64; INPUT_WORDS]) -> Option<[i64; OUTPUT_WORDS]> {
    let platform = Package::sample(&input[..3]);
    let install = if mode == 0 { platform } else { Package::sample(&input[3..6]) };
    let mut categories = [None; 8];
    for (category, bytes) in categories.iter_mut().zip(&input[6..14]) {
        *category = (*bytes >= 0).then_some(*bytes);
    }
    let report = match mode { 0 => settings(platform, categories), 1 => logical(platform, categories, (input[14] >= 0).then_some(input[14])), _ => return None };
    let mut output = [UNKNOWN; OUTPUT_WORDS];
    output[0] = report.total.unwrap_or(UNKNOWN);
    output[1] = report.cache.unwrap_or(UNKNOWN);
    output[2] = report.app.unwrap_or(UNKNOWN);
    output[3] = report.data.unwrap_or(UNKNOWN);
    output[4] = i64::from(report.complete);
    output[5] = i64::from(report.estimated);
    output[6] = report.residual.unwrap_or(UNKNOWN);
    output[7] = install.and_then(Package::total).unwrap_or(UNKNOWN);
    output[8] = install.map(|p| p.data - p.cache).unwrap_or(UNKNOWN);
    output[9] = i64::from(install.is_some());
    for (field, bytes) in output[10..].iter_mut().zip(report.categories) {
        *field = bytes.unwrap_or(UNKNOWN);
    }
    Some(output)
}

fn sum_volumes(input: &[i64]) -> Option<[i64; 3]> {
    let mut sum = [0i64; 3];
    let mut volumes = input.chunks_exact(3);
    for row in &mut volumes {
        let package = Package::sample(row)?;
        for (total, bytes) in sum.iter_mut().zip([package.app, package.data, package.cache]) {
            *total = total.checked_add(bytes)?;
        }
    }
    if !volumes.remainder().is_empty() { return None; }
    sum[0].checked_add(sum[1])?;
    Some(sum)
}

/// Reconcile a fixed-size request. Both buffers remain caller-owned; no pointers are retained.
///
/// # Safety
/// input and output must point to nonoverlapping, aligned arrays of 15 and 18 i64s respectively.
#[no_mangle]
pub unsafe extern "C" fn mail_storage_reconcile_v1(mode: i32, input: *const [i64; INPUT_WORDS],
    output: *mut [i64; OUTPUT_WORDS]) -> i32 {
    if input.is_null() || output.is_null() { return 0; }
    let Some(report) = reconcile(mode, unsafe { &*input }) else { return 0 };
    unsafe { output.write(report) };
    1
}

/// Sum distinct volumes collected by the OS adapter. Invalid or overflowing measurements are unavailable.
///
/// # Safety
/// input must point to count initialized i64s, and output must point to a disjoint writable array of three.
#[no_mangle]
pub unsafe extern "C" fn mail_storage_sum_volumes_v1(input: *const i64, count: usize, output: *mut [i64; 3]) -> i32 {
    if output.is_null() || count > isize::MAX as usize / mem::size_of::<i64>() || (count != 0 && input.is_null()) { return 0; }
    let fields = if count == 0 { &[] } else { unsafe { slice::from_raw_parts(input, count) } };
    let Some(sum) = sum_volumes(fields) else { return 0 };
    unsafe { output.write(sum) };
    1
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn package_and_chart_keep_their_denominators() {
        let report = reconcile(0, &[400,400,90,-1,-1,-1,-1,260,0,0,0,0,0,0,0]).unwrap();
        assert_eq!(&report[..10], &[400,90,-1,400,1,0,140,800,310,1]);
        assert_eq!(report[10], -1);
    }
    #[test]
    fn logical_other_volume_and_unavailable_install() {
        let input = [400,417,90,400,400,90,20,130,25,5,40,-1,-1,0,10];
        let report = reconcile(1,&input).unwrap();
        assert_eq!(&report[..10], &[817,90,400,417,1,0,-1,800,310,1]);
        assert_eq!(&report[10..], &[400,120,25,5,40,50,177,0]);
        let mut partial = input;
        partial[..3].fill(-1);
        let partial = reconcile(1,&partial).unwrap();
        assert_eq!(&partial[..10], &[210,-1,-1,-1,0,1,-1,800,310,1]);
    }
    #[test]
    fn empty_unknown_overflow_and_cache_mismatch_are_distinct() {
        assert_eq!(reconcile(0,&[-1;15]).unwrap()[0],-1);
        assert_eq!(reconcile(0,&[0;15]).unwrap()[0],0);
        assert_eq!(reconcile(1,&[i64::MAX,1,0,-1,-1,-1,0,0,0,0,0,0,0,0,0]).unwrap()[0],-1);
        let result = reconcile(0,&[2,400,80,-1,-1,-1,-1,200,0,0,90,0,0,0,0]).unwrap();
        assert_eq!((result[0],result[4],result[6]),(400,0,-1));
        assert_eq!(sum_volumes(&[i64::MAX,1,0]),None);
        assert_eq!(sum_volumes(&[1,2,3]),None);
        assert_eq!(sum_volumes(&[1,2,1,4,5,0]),Some([5,7,1]));
    }
}

/// Add one bounded page of file measurements. The scanner passes logical lengths or allocated 512-byte blocks.
/// A negative value, unknown unit, or total beyond the signed byte domain makes the category unavailable.
///
/// # Safety
/// input must point to count initialized i64 values and remain readable for the duration of this call.
#[no_mangle]
pub unsafe extern "C" fn mail_storage_add_file_sizes_v1(previous: i64, allocated_blocks: i32, input: *const i64, count: usize) -> i64 {
    if previous < 0 || count > 128 || (count != 0 && input.is_null()) { return UNKNOWN; }
    let multiplier = match allocated_blocks { 0 => 1, 1 => 512, _ => return UNKNOWN };
    let values = if count == 0 { &[] } else { unsafe { slice::from_raw_parts(input, count) } };
    values.iter().try_fold(previous, |sum, &value| {
        (value >= 0).then_some(value)?.checked_mul(multiplier)?.checked_add(sum)
    }).unwrap_or(UNKNOWN)
}

#[cfg(test)]
mod file_sum_tests {
    use super::*;
    fn add(previous: i64, unit: i32, sizes: &[i64]) -> i64 {
        unsafe { mail_storage_add_file_sizes_v1(previous, unit, sizes.as_ptr(), sizes.len()) }
    }
    #[test]
    fn file_lengths_and_blocks_keep_distinct_units_and_checked_limits() {
        assert_eq!(add(0,0,&[]),0);
        assert_eq!(add(7,0,&[1,2,9]),19);
        assert_eq!(add(4096,1,&[8,0,8]),12288);
        assert_eq!(add(0,1,&[i64::MAX]),UNKNOWN);
        assert_eq!(add(i64::MAX,0,&[1]),UNKNOWN);
        assert_eq!(add(-1,0,&[1]),UNKNOWN);
        assert_eq!(add(1,0,&[-1]),UNKNOWN);
        assert_eq!(add(1,3,&[]),UNKNOWN);
        assert_eq!(add(0,0,&[1;129]),UNKNOWN);
    }
}

/// Accumulate a batch without publishing partial totals on overflow. The low flag bit
/// selects attachment/body. Remaining bits indicate shared storage, inline and eligible.
fn accumulate_parts(mut state: [i64; 6], rows: &[[i64; 2]]) -> Option<[i64; 6]> {
    for &[bytes, flags] in rows {
        if !(0..16).contains(&flags) { return None; }
        let category = (flags & 1) as usize;
        state[category] = state[category].checked_add(bytes)?;
        if flags & 2 != 0 { state[5] |= 1 << category; }
        if flags & 4 != 0 { state[4] = state[4].checked_add(bytes)?; }
        if flags & 8 != 0 { state[2 + category] = state[2 + category].checked_add(bytes)?; }
    }
    Some(state)
}

#[no_mangle]
pub unsafe extern "C" fn mail_storage_accumulate_parts_v1(
    state: *mut [i64; 6], rows: *const [i64; 2], count: usize,
) -> i32 {
    if state.is_null() || rows.is_null() || count > 128 { return 0; }
    // JNI passes six initialized state words and count complete rows for this call.
    let current = unsafe { state.read() };
    let batch = unsafe { slice::from_raw_parts(rows, count) };
    let Some(next) = accumulate_parts(current, batch) else { return 0 };
    unsafe { state.write(next) };
    1
}

#[test]
fn part_categories_preserve_eligibility_inline_and_shared_flags_across_batches() {
    let first = accumulate_parts([0; 6], &[[9, 8], [4, 7]]).unwrap();
    assert_eq!(accumulate_parts(first, &[[7, 14], [5, 9]]), Some([16, 9, 16, 5, 11, 3]));
    assert_eq!(accumulate_parts([0; 6], &[]), Some([0; 6]));
    for (prior, flags) in [(0, 0), (1, 1), (2, 8), (3, 9), (4, 4)] {
        let mut state = [0; 6];
        state[prior] = i64::MAX;
        assert!(accumulate_parts(state, &[[1, flags]]).is_none());
    }
}
