//! Native named sliders; the shared pane state owns limits, direction and size preferences.
use super::api::{
    wide, CreateWindowExW, DestroyWindow, GetClientRect, GetDpiForWindow, GetModuleHandleW, Hwnd,
    LoadCursorW, Point, Rect as Bounds, SendMessageW, SetFocus, SetWindowPos, ShowWindow,
};
use crate::pane_drag::same_viewport;
use smallthingz_native_ui::mail::adaptive_layout::{Rect, Viewport};
use std::{io, ptr};

type Proc = unsafe extern "system" fn(Hwnd, u32, usize, isize, usize, usize) -> isize;
pub const BEGIN_DRAG: u32 = 0x8030;
pub const DRAG_TO: u32 = 0x8031;
pub const END_DRAG: u32 = 0x8032;
pub const NUDGE: u32 = 0x8033;
pub const SET_TO: u32 = 0x8034;
const SYNC_POSITION: u32 = 0x8035;
const FIRST_ID: i32 = 0x7300;
const SUBCLASS: usize = 1;
const INITIAL_RECEIPT: usize = 1;
// The last generation is reserved as a permanent fail-closed value. The
// low bit of the packed receipt is the divider index, including on 32-bit.
const EXHAUSTED_RECEIPT: usize = usize::MAX >> 1;

pub(super) fn pointer_message(message: u32) -> bool {
    matches!(message, BEGIN_DRAG | DRAG_TO | END_DRAG)
}
pub(super) const WM_SYSCOLORCHANGE: u32 = 0x0015;
const GETPOS: u32 = 0x0400;
const SETPOS: u32 = 0x0405;

#[repr(C)]
struct Init {
    size: u32,
    classes: u32,
}

#[link(name = "comctl32")]
unsafe extern "system" {
    fn InitCommonControlsEx(info: *const Init) -> i32;
    fn SetWindowSubclass(h: Hwnd, proc: Proc, id: usize, data: usize) -> i32;
    fn GetWindowSubclass(h: Hwnd, proc: Proc, id: usize, data: *mut usize) -> i32;
    fn RemoveWindowSubclass(h: Hwnd, proc: Proc, id: usize) -> i32;
    fn DefSubclassProc(h: Hwnd, msg: u32, w: usize, l: isize) -> isize;
}
#[link(name = "user32")]
unsafe extern "system" {
    fn GetParent(h: Hwnd) -> Hwnd;
    fn GetDlgItem(parent: Hwnd, id: i32) -> Hwnd;
    fn MapWindowPoints(src: Hwnd, dst: Hwnd, points: *mut Point, count: u32) -> i32;
    fn GetCapture() -> Hwnd;
    fn SetCapture(h: Hwnd) -> Hwnd;
    fn ReleaseCapture() -> i32;
    fn PostMessageW(h: Hwnd, msg: u32, w: usize, l: isize) -> i32;
    fn SetCursor(cursor: isize) -> isize;
    fn NotifyWinEvent(event: u32, h: Hwnd, object: i32, child: i32);
}

// WM_SYSCOLORCHANGE goes to top-level windows, not to their common controls.
// Resolve the live child for each send; no View borrow is held through a native
// callback, and the two trackbars keep their colors even while compact mode hides them.
pub(super) unsafe fn forward_system_colors(parent: Hwnd) {
    for id in [FIRST_ID, FIRST_ID + 1] {
        let h = GetDlgItem(parent, id);
        if h != 0 { SendMessageW(h, WM_SYSCOLORCHANGE, 0, 0); }
    }
}

pub struct Splitters {
    folders: Hwnd,
    feed: Hwnd,
    geometry: Option<(Viewport, bool)>,
    receipt: usize,
}
impl Splitters {
    pub fn new(parent: Hwnd, folders_label: &str, feed_label: &str) -> Result<Self, String> {
        unsafe {
            let info = Init {
                size: std::mem::size_of::<Init>() as u32,
                classes: 4,
            }; // ICC_BAR_CLASSES
            if InitCommonControlsEx(&info) == 0 {
                return Err(io::Error::last_os_error().to_string());
            }
            let folders = create(parent, 0, folders_label)?;
            match create(parent, 1, feed_label) {
                Ok(feed) => Ok(Self { folders, feed, geometry: None, receipt: INITIAL_RECEIPT }),
                Err(e) => {
                    DestroyWindow(folders);
                    Err(e)
                }
            }
        }
    }
    pub(super) fn set_labels(&self, folders: &str, feed: &str) {
        for (hwnd, label) in [(self.folders, folders), (self.feed, feed)] {
            unsafe { super::api::SetWindowTextW(hwnd, wide(label).as_ptr()); }
        }
    }
    pub(super) fn contains(&self, window: Hwnd) -> bool {
        window == self.folders || window == self.feed
    }

    pub(super) unsafe fn sync_receipt(&mut self, viewport: Viewport, split: bool) -> bool {
        if self.geometry.is_some_and(|(before, offered)| offered == split && same_viewport(before, viewport)) {
            return false;
        }
        self.geometry = Some((viewport, split));
        self.receipt = (self.receipt + 1).min(EXHAUSTED_RECEIPT);
        // End capture in the retiring coordinate space; its asynchronously
        // queued END carries the old receipt and cannot end a new gesture.
        if self.contains(GetCapture()) { ReleaseCapture(); }
        // The same UI-thread callback/id pair changes only its reference data.
        // If an update fails, that child retains a token the receiver rejects.
        for (index, hwnd) in [self.folders, self.feed].into_iter().enumerate() {
            SetWindowSubclass(hwnd, events, SUBCLASS, (self.receipt << 1) | index);
        }
        true
    }

    pub(super) fn drag_index(&self, token: usize, viewport: Viewport) -> Option<usize> {
        (self.receipt < EXHAUSTED_RECEIPT && token >> 1 == self.receipt
            && self.geometry.is_some_and(|(placed, split)| split && same_viewport(placed, viewport)))
            .then_some(token & 1)
    }

    pub fn place(&self, folder: Rect, feed: Rect) {
        for (h, r) in [(self.folders, folder), (self.feed, feed)] {
            unsafe {
                if r.width <= 0 || r.height <= 0 {
                    if GetCapture() == h {
                        ReleaseCapture();
                    }
                    ShowWindow(h, 0);
                } else {
                    let mut bounds = Bounds::default();
                    GetClientRect(GetParent(h), &mut bounds);
                    SetWindowPos(h, 0, r.x, r.y, r.width, r.height, 0x0054);
                    SendMessageW(h, SYNC_POSITION, bounds.right.max(1) as usize, r.x as isize);
                }
            }
        }
    }
}

unsafe fn create(parent: Hwnd, index: usize, label: &str) -> Result<Hwnd, String> {
    let class = wide("msctls_trackbar32");
    let label = wide(label);
    let h = CreateWindowExW(
        0,
        class.as_ptr(),
        label.as_ptr(),
        0x4001_0010, // WS_CHILD | WS_TABSTOP | TBS_NOTICKS
        0,
        0,
        0,
        0,
        parent,
        FIRST_ID as isize + index as isize,
        GetModuleHandleW(ptr::null()),
        ptr::null_mut(),
    );
    if h == 0 {
        return Err(io::Error::last_os_error().to_string());
    }
    if SetWindowSubclass(h, events, SUBCLASS, (INITIAL_RECEIPT << 1) | index) == 0 {
        let e = io::Error::last_os_error().to_string();
        DestroyWindow(h);
        return Err(e);
    }
    Ok(h)
}

unsafe fn physical_x(h: Hwnd, l: isize) -> i32 {
    let mut p = Point {
        x: l as i16 as i32,
        y: (l >> 16) as i16 as i32,
    };
    MapWindowPoints(h, 0, &mut p, 1);
    let parent = GetParent(h);
    let mut bounds = Bounds::default();
    GetClientRect(parent, &mut bounds);
    let mut edges = [
        Point { x: 0, y: 0 },
        Point {
            x: bounds.right,
            y: 0,
        },
    ];
    MapWindowPoints(parent, 0, edges.as_mut_ptr(), 2);
    p.x.saturating_sub(edges[0].x.min(edges[1].x))
}

unsafe fn receipt_matches(h: Hwnd, id: usize, token: usize) -> bool {
    let mut current = 0;
    GetWindowSubclass(h, events, id, &mut current) != 0 && current == token
}

unsafe extern "system" fn events(
    h: Hwnd,
    msg: u32,
    w: usize,
    l: isize,
    id: usize,
    token: usize,
) -> isize {
    let index = token & 1;
    let parent = GetParent(h);
    match msg {
        SYNC_POSITION => {
            let old = DefSubclassProc(h, GETPOS, 0, 0);
            DefSubclassProc(h, 0x0407, 0, 0); // TBM_SETRANGEMIN
            DefSubclassProc(h, 0x0408, 0, w as isize); // TBM_SETRANGEMAX
            if old != l {
                DefSubclassProc(h, SETPOS, 1, l);
                NotifyWinEvent(0x800e, h, -4, 0); // VALUECHANGE on OBJID_CLIENT
            }
            0
        }
        SETPOS | 0x0422 => {
            // TBM_SETPOS, TBM_SETPOSNOTIFY
            PostMessageW(parent, SET_TO, index, l);
            0
        }
        0x0087 => DefSubclassProc(h, msg, w, l) | 1, // WM_GETDLGCODE, DLGC_WANTARROWS
        0x0100 if w == 0x25 || w == 0x27 => {
            let step = (GetDpiForWindow(h).max(96) / 12) as isize;
            PostMessageW(parent, NUDGE, index, if w == 0x25 { -step } else { step });
            0
        }
        0x0100 if matches!(w, 0x24 | 0x23 | 0x21 | 0x22 | 0x26 | 0x28) => {
            let mut bounds = Bounds::default();
            GetClientRect(parent, &mut bounds);
            match w {
                0x24 => {
                    PostMessageW(parent, SET_TO, index, 0);
                } // Home
                0x23 => {
                    PostMessageW(parent, SET_TO, index, bounds.right as isize);
                } // End
                _ => {
                    let step = (GetDpiForWindow(h).max(96) / 12) as isize;
                    let delta = match w {
                        0x21 => -step * 8,
                        0x22 => step * 8,
                        0x26 => -step,
                        _ => step,
                    };
                    PostMessageW(parent, NUDGE, index, delta);
                }
            }
            0
        }
        // Don't let the system slider move its thumb independently of the pane model.
        0x020a => 0,
        0x0201 => {
            // l belongs to the child geometry at dispatch. Focus or capture
            // may synchronously resize it; never retag this press afterward.
            let x = physical_x(h, l);
            SetFocus(h);
            if !receipt_matches(h, id, token) { return 0; }
            SetCapture(h);
            if GetCapture() != h { return 0; }
            if !receipt_matches(h, id, token) {
                ReleaseCapture(); // the check above excludes another owner
                return 0;
            }
            PostMessageW(parent, BEGIN_DRAG, token, x as isize);
            0
        }
        0x0200 if GetCapture() == h => {
            PostMessageW(parent, DRAG_TO, token, physical_x(h, l) as isize);
            0
        }
        0x0202 if GetCapture() == h => {
            PostMessageW(parent, DRAG_TO, token, physical_x(h, l) as isize);
            ReleaseCapture();
            0
        }
        0x0215 => {
            PostMessageW(parent, END_DRAG, token, 0);
            0
        } // WM_CAPTURECHANGED
        0x001f if GetCapture() == h => {
            ReleaseCapture();
            0
        } // WM_CANCELMODE
        0x0020 => {
            SetCursor(LoadCursorW(0, 32644usize as *const u16));
            1
        } // IDC_SIZEWE
        0x0082 => {
            // WM_NCDESTROY
            RemoveWindowSubclass(h, events, id);
            DefSubclassProc(h, msg, w, l)
        }
        _ => DefSubclassProc(h, msg, w, l),
    }
}
