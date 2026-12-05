//! Give the stock readonly edit a localized accessible name without duplicating
//! its visible dialog caption. Fall back to native Edit accessibility if MSAA is unavailable.
use super::Hwnd;
use crate::windows::api::{CoCreateInstance, CoInitializeEx, CoUninitialize, Guid};
use std::{ffi::c_void, ptr};

const CLASS: Guid = Guid(
    0xb5f8350b,
    0x0548,
    0x48b1,
    [0xa6, 0xee, 0x88, 0xbd, 0x00, 0xb4, 0xa5, 0xe7],
);
const INTERFACE: Guid = Guid(
    0x6e26e776,
    0x04f0,
    0x495d,
    [0x80, 0xe4, 0x33, 0x30, 0x35, 0x2e, 0x31, 0x69],
);
const NAME: Guid = Guid(
    0x608d3df8,
    0x8128,
    0x4aa7,
    [0xa4, 0x28, 0xf5, 0x5e, 0x49, 0x26, 0x72, 0x91],
);
const CLIENT: u32 = (-4i32) as u32;
type Object = *mut *const Vtbl;
#[repr(C)]
struct Vtbl {
    iunknown: [*const c_void; 2],
    release: unsafe extern "system" fn(Object) -> u32,
    preceding: [*const c_void; 4],
    set: unsafe extern "system" fn(Object, Hwnd, u32, u32, Guid, *const u16) -> i32,
    server: *const c_void,
    clear: unsafe extern "system" fn(Object, Hwnd, u32, u32, *const Guid, i32) -> i32,
}
const _: () = {
    assert!(size_of::<Guid>() == 16);
    assert!(std::mem::offset_of!(Vtbl, set) == 7 * size_of::<Object>());
    assert!(std::mem::offset_of!(Vtbl, clear) == 9 * size_of::<Object>());
};

pub(super) struct Name {
    edit: Hwnd,
    service: Object,
    uninit: bool,
}
impl Name {
    pub(super) unsafe fn attach(edit: Hwnd, name: &[u16]) -> Option<Self> {
        let hr = CoInitializeEx(ptr::null_mut(), 2);
        if hr < 0 && hr != 0x80010106u32 as i32 {
            return None;
        }
        let mut this = Self {
            edit: 0,
            service: ptr::null_mut(),
            uninit: hr >= 0,
        };
        if CoCreateInstance(&CLASS, ptr::null_mut(), 1, &INTERFACE, ptr::addr_of_mut!(this.service).cast()) < 0
            || this.service.is_null()
        {
            return None;
        }
        if ((**this.service).set)(this.service, edit, CLIENT, 0, NAME, name.as_ptr()) < 0 {
            return None;
        }
        this.edit = edit; // Only a successfully published name is ours to clear.
        Some(this)
    }
}
impl Drop for Name {
    fn drop(&mut self) {
        unsafe {
            if !self.service.is_null() {
                if self.edit != 0 {
                    ((**self.service).clear)(self.service, self.edit, CLIENT, 0, &NAME, 1);
                }
                ((**self.service).release)(self.service);
            }
            if self.uninit {
                CoUninitialize();
            }
        }
    }
}
