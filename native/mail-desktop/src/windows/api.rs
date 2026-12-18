//! Windows LLP64 declarations for the native Mail window.
#![allow(non_snake_case)]

use std::ffi::c_void;

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct Guid(pub u32, pub u16, pub u16, pub [u8; 8]);
#[link(name = "ole32")]
unsafe extern "system" {
    pub(super) fn CoInitializeEx(reserved: *mut c_void, flags: u32) -> i32;
    pub(super) fn CoUninitialize();
    pub(super) fn CoCreateInstance(
        class: *const Guid, outer: *mut c_void, context: u32, iid: *const Guid, out: *mut *mut c_void,
    ) -> i32;
}

pub type Hwnd = isize;
pub type WndProc = unsafe extern "system" fn(Hwnd, u32, usize, isize) -> isize;

#[repr(C)]
pub struct WndClass {
    pub style: u32, pub wnd_proc: Option<WndProc>, pub cls_extra: i32, pub wnd_extra: i32,
    pub instance: isize, pub icon: isize, pub cursor: isize, pub background: isize,
    pub menu_name: *const u16, pub class_name: *const u16,
}

#[repr(C)]
#[derive(Default, Clone, Copy)]
pub struct Point { pub x: i32, pub y: i32 }

#[repr(C)]
#[derive(Default, Clone, Copy)]
pub struct Rect { pub left: i32, pub top: i32, pub right: i32, pub bottom: i32 }

#[repr(C)]
struct MonitorInfo { size: u32, monitor: Rect, work: Rect, flags: u32 }

pub(super) fn monitor_work_area(w: Hwnd) -> Option<Rect> {
    let mut info = MonitorInfo { size: std::mem::size_of::<MonitorInfo>() as u32,
        monitor: Rect::default(), work: Rect::default(), flags: 0 };
    let monitor = unsafe { MonitorFromWindow(w, 2) }; // MONITOR_DEFAULTTONEAREST
    (monitor != 0 && unsafe { GetMonitorInfoW(monitor, &mut info) } != 0).then_some(info.work)
}

#[repr(C)]
#[derive(Default)]
pub struct Msg {
    pub hwnd: Hwnd, pub message: u32, pub w_param: usize, pub l_param: isize,
    pub time: u32, pub pt: Point,
    // Reserved SDK field. Occupies the final four bytes (the tail padding on Win64).
    pub private: u32,
}

#[repr(C)]
pub struct CreateStruct {
    pub create_params: *mut c_void, pub instance: isize, pub menu: isize, pub parent: Hwnd,
    pub cy: i32, pub cx: i32, pub y: i32, pub x: i32, pub style: i32,
    pub name: *const u16, pub class: *const u16, pub ex_style: u32,
}

pub fn wide(value: &str) -> Vec<u16> {
    // A NUL in message text should display as a replacement, not truncate the control.
    value.encode_utf16().map(|u| if u == 0 { 0xfffd } else { u }).chain(Some(0)).collect()
}

pub fn last_error(context: &str) -> String {
    format!("{context}: {}", std::io::Error::last_os_error())
}

pub const CW_USEDEFAULT: i32 = i32::MIN;
pub const GWLP_USERDATA: i32 = -21;
pub const WS_OVERLAPPEDWINDOW: u32 = 0x00cf0000;
pub const WS_CHILD: u32 = 0x40000000;
pub const WS_VISIBLE: u32 = 0x10000000;
pub const WS_CLIPCHILDREN: u32 = 0x02000000;
pub const WS_VSCROLL: u32 = 0x00200000;
pub const WS_TABSTOP: u32 = 0x00010000;
pub const WS_EX_CLIENTEDGE: u32 = 0x00000200;
pub const LBS_NOTIFY: u32 = 1;
pub const LBS_NOINTEGRALHEIGHT: u32 = 0x0100;
pub const ES_MULTILINE: u32 = 4;
pub const ES_AUTOVSCROLL: u32 = 0x0040;
pub const ES_READONLY: u32 = 0x0800;
pub const SW_HIDE: i32 = 0;
pub const SW_SHOW: i32 = 5;
pub const WM_CREATE: u32 = 1;
pub const WM_DESTROY: u32 = 2;
pub const WM_SIZE: u32 = 5;
pub const WM_CLOSE: u32 = 0x10;
pub const WM_SETTINGCHANGE: u32 = 0x1a;
pub const WM_SETFONT: u32 = 0x30;
pub const WM_NCCREATE: u32 = 0x81;
pub const WM_NCDESTROY: u32 = 0x82;
pub const WM_KEYDOWN: u32 = 0x100;
pub const WM_COMMAND: u32 = 0x111;
pub const WM_CTLCOLOREDIT: u32 = 0x133;
pub const WM_CTLCOLORLISTBOX: u32 = 0x134;
pub const WM_CTLCOLORSTATIC: u32 = 0x138;
pub const WM_DPICHANGED: u32 = 0x2e0;
pub const WM_THEMECHANGED: u32 = 0x31a;
pub const WM_DWMCOLORIZATIONCOLORCHANGED: u32 = 0x320;
pub const LBN_SELCHANGE: u16 = 1;
pub const LB_ADDSTRING: u32 = 0x180;
pub const LB_RESETCONTENT: u32 = 0x184;
pub const LB_SETCURSEL: u32 = 0x186;
pub const LB_GETCURSEL: u32 = 0x188;
pub const LB_GETTOPINDEX: u32 = 0x18e;
pub const LB_SETTOPINDEX: u32 = 0x197;
pub const LOAD_LIBRARY_SEARCH_SYSTEM32: u32 = 0x0800;
pub const DEFAULT_GUI_FONT: i32 = 17;
pub const IDC_ARROW: usize = 32512;
pub const SWP_NOZORDER: u32 = 4;
pub const SWP_NOACTIVATE: u32 = 0x10;

#[link(name = "kernel32")]
unsafe extern "system" {
    pub fn LoadLibraryExW(name: *const u16, file: isize, flags: u32) -> isize;
    pub fn GetModuleHandleW(name: *const u16) -> isize;
}

#[link(name = "user32")]
unsafe extern "system" {
    pub fn RegisterClassW(class: *const WndClass) -> u16;
    pub fn UnregisterClassW(class: *const u16, instance: isize) -> i32;
    pub fn CreateWindowExW(ex_style: u32, class: *const u16, name: *const u16, style: u32,
        x: i32, y: i32, width: i32, height: i32, parent: Hwnd, menu: isize, instance: isize,
        param: *mut c_void) -> Hwnd;
    pub fn DefWindowProcW(window: Hwnd, message: u32, w_param: usize, l_param: isize) -> isize;
    pub fn GetMessageW(msg: *mut Msg, window: Hwnd, first: u32, last: u32) -> i32;
    pub fn TranslateMessage(msg: *const Msg) -> i32;
    pub fn DispatchMessageW(msg: *const Msg) -> isize;
    pub fn IsDialogMessageW(window: Hwnd, msg: *mut Msg) -> i32;
    pub fn PostQuitMessage(exit_code: i32);
    fn MonitorFromWindow(w: Hwnd, flags: u32) -> isize;
    fn GetMonitorInfoW(monitor: isize, info: *mut MonitorInfo) -> i32;
    pub fn SendMessageW(window: Hwnd, msg: u32, w_param: usize, l_param: isize) -> isize;
    #[cfg_attr(target_pointer_width = "32", link_name = "GetWindowLongW")]
    pub fn GetWindowLongPtrW(window: Hwnd, index: i32) -> isize;
    #[cfg_attr(target_pointer_width = "32", link_name = "SetWindowLongW")]
    pub fn SetWindowLongPtrW(window: Hwnd, index: i32, value: isize) -> isize;
    pub fn ShowWindow(window: Hwnd, command: i32) -> i32;
    pub fn DestroyWindow(window: Hwnd) -> i32;
    pub fn UpdateWindow(window: Hwnd) -> i32;
    pub fn MoveWindow(window: Hwnd, x: i32, y: i32, width: i32, height: i32, repaint: i32) -> i32;
    pub fn SetWindowPos(window: Hwnd, after: Hwnd, x: i32, y: i32, width: i32, height: i32, flags: u32) -> i32;
    pub fn SetWindowTextW(window: Hwnd, text: *const u16) -> i32;
    pub fn GetClientRect(window: Hwnd, rect: *mut Rect) -> i32;
    pub fn InvalidateRect(window: Hwnd, rect: *const Rect, erase: i32) -> i32;
    pub fn SetFocus(window: Hwnd) -> Hwnd;
    pub fn NotifyWinEvent(event: u32, window: Hwnd, object: i32, child: i32);
    pub fn GetFocus() -> Hwnd;
    pub fn LoadCursorW(instance: isize, name: *const u16) -> isize;
    pub fn GetDpiForWindow(window: Hwnd) -> u32;
    pub fn SetProcessDpiAwarenessContext(ctx: isize) -> i32;
    pub fn GetSysColorBrush(index: i32) -> isize;
    pub fn GetMenu(window: Hwnd) -> isize;
    pub fn GetMenuItemCount(menu: isize) -> i32;
    pub fn GetMenuItemID(menu: isize, position: i32) -> u32;
    pub fn GetMenuState(menu: isize, id: u32, flags: u32) -> u32;
    pub fn CreateMenu() -> isize;
    pub fn CreatePopupMenu() -> isize;
    pub fn InsertMenuW(menu: isize, at: u32, flags: u32, id: usize, text: *const u16) -> i32;
    pub fn DeleteMenu(menu: isize, item: u32, flags: u32) -> i32;
    pub fn AppendMenuW(menu: isize, flags: u32, id: usize, text: *const u16) -> i32;
    pub fn TrackPopupMenuEx(menu: isize, flags: u32, x: i32, y: i32, owner: Hwnd, params: *const c_void) -> i32;
    pub fn SetMenu(window: Hwnd, menu: isize) -> i32;
    pub fn DestroyMenu(menu: isize) -> i32;
    pub fn CheckMenuRadioItem(menu: isize, first: u32, last: u32, checked: u32, flags: u32) -> i32;
    pub fn CheckMenuItem(menu: isize, id: u32, flags: u32) -> u32;
    pub fn EnableMenuItem(menu: isize, id: u32, flags: u32) -> i32;
    pub fn ModifyMenuW(menu: isize, item: u32, flags: u32, id: usize, text: *const u16) -> i32;
    pub fn MessageBoxW(window: Hwnd, text: *const u16, title: *const u16, flags: u32) -> i32;
}

#[link(name = "gdi32")]
unsafe extern "system" {
    pub fn GetStockObject(index: i32) -> isize;
    pub fn CreateSolidBrush(color: u32) -> isize;
    pub fn DeleteObject(object: isize) -> i32;
    pub fn SetBkMode(dc: isize, mode: i32) -> i32;
    pub fn SetBkColor(dc: isize, color: u32) -> u32;
    pub fn SetTextColor(dc: isize, color: u32) -> u32;
}

#[cfg(target_pointer_width = "64")]
const _: () = {
    assert!(size_of::<WndClass>() == 72);
    assert!(std::mem::offset_of!(WndClass, wnd_proc) == 8);
    assert!(size_of::<Msg>() == 48);
    assert!(std::mem::offset_of!(Msg, pt) == 36);
    assert!(std::mem::offset_of!(Msg, private) == 44);
    assert!(size_of::<CreateStruct>() == 80);
    assert!(std::mem::offset_of!(CreateStruct, name) == 56);
};

#[cfg(target_pointer_width = "32")]
const _: () = {
    assert!(size_of::<WndClass>() == 40);
    assert!(size_of::<Msg>() == 32);
    assert!(size_of::<CreateStruct>() == 48);
};
