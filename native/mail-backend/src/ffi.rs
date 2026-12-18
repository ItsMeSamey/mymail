use crate::imap::{plan, PlanError};
use core::{ffi::c_void, mem::size_of, slice};

/// Plan one complete batch. The callback consumes a temporary NUL-terminated
/// ASCII plan before this function returns. Status codes: 0 success, 1 empty
/// input, 2 no groups, 3 budget exceeded, 4 allocation failure.
///
/// # Safety
/// ids must reference count initialized and exclusively owned i64 values.
/// The caller must provide a valid synchronous callback and its context.
#[no_mangle]
pub unsafe extern "C" fn mail_imap_plan_v1(
    ids: *mut i64,
    count: usize,
    budget: i64,
    context: *mut c_void,
    receive: unsafe extern "C" fn(*mut c_void, *const u8),
) -> i32 {
    if count == 0 || ids.is_null() || count > isize::MAX as usize / size_of::<i64>() {
        return 1;
    }
    let ids = unsafe { slice::from_raw_parts_mut(ids, count) };
    match plan(ids, budget) {
        Ok(mut bytes) => {
            if bytes.try_reserve(1).is_err() {
                return 4;
            }
            bytes.push(0);
            unsafe { receive(context, bytes.as_ptr()) };
            0
        }
        Err(PlanError::EmptyInput) => 1,
        Err(PlanError::NoGroups) => 2,
        Err(PlanError::TooLong) => 3,
        Err(PlanError::OutOfMemory) => 4,
    }
}
