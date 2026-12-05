//! Native link notifications contain text ranges, not destinations. Resolve
//! against the still-selected document, and leave copying/dragging untouched.
use super::super::{api::*, locale::Catalogs, Slot};
use super::{
    gestures::{self, Controller},
    links::NativeLink,
    ReaderControl,
};
use mail_reader_document::ReaderDocument;
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::{
    cell::{Cell, RefCell},
    ptr,
};

#[derive(Default)]
pub(super) struct LinkState {
    ranges: RefCell<Vec<NativeLink>>,
    press: RefCell<Controller>,
    generation: Cell<u64>,
}
impl LinkState {
    pub(super) fn clear(&self) {
        self.press.borrow_mut().cancel();
        self.generation.set(self.generation.get().wrapping_add(1));
        self.ranges.borrow_mut().clear();
    }
    pub(super) fn replace(&self, ranges: Vec<NativeLink>) {
        self.ranges.replace(ranges);
    }
}

#[repr(C)]
#[derive(Default, Copy, Clone)]
struct Range {
    start: i32,
    end: i32,
}
#[repr(C)]
#[derive(Copy, Clone)]
struct Header {
    window: Hwnd,
    id: usize,
    code: u32,
}
#[repr(C, packed(4))]
#[derive(Copy, Clone)]
struct EnLink {
    header: Header,
    message: u32,
    wp: usize,
    lp: isize,
    range: Range,
}
const _: () = assert!(size_of::<EnLink>() == if size_of::<usize>() == 8 { 52 } else { 32 });

#[link(name = "user32")]
unsafe extern "system" {
    fn GetKeyState(key: i32) -> i16;
    fn GetSystemMetricsForDpi(index: i32, dpi: u32) -> i32;
    fn GetCaretPos(point: *mut Point) -> i32;
    fn ClientToScreen(window: Hwnd, point: *mut Point) -> i32;
    fn TrackPopupMenuEx(
        menu: isize,
        flags: u32,
        x: i32,
        y: i32,
        owner: Hwnd,
        params: *const std::ffi::c_void,
    ) -> i32;
}
const DOWN: u32 = 0x201;
const UP: u32 = 0x202;
const MOVE: u32 = 0x200;
const DOUBLE: u32 = 0x203;
fn point(p: isize) -> Point {
    Point {
        x: i32::from(p as i16),
        y: i32::from((p >> 16) as i16),
    }
}

unsafe fn selected(hwnd: Hwnd) -> Range {
    let mut range = Range::default();
    SendMessageW(hwnd, 0x434, 0, (&mut range as *mut Range) as isize); // EM_EXGETSEL
    range
}

enum Action {
    Pass,
    Handled,
    Open(String),
    Menu {
        generation: u64,
        link: NativeLink,
        point: Point,
    },
}
fn destination(doc: &ReaderDocument, link: NativeLink) -> Action {
    doc.links
        .get(link.index)
        .and_then(|v| v.web_target())
        .map_or(Action::Pass, |uri| Action::Open(uri.to_owned()))
}
fn modified(key: i32) -> bool {
    unsafe { GetKeyState(key) < 0 }
}

fn input(reader: &ReaderControl, doc: &ReaderDocument, msg: &Msg) -> Action {
    let state = &reader.links;
    let hwnd = reader.hwnd();
    match msg.message {
        DOWN | DOUBLE | 0x1f | 0x215 => {
            state.press.borrow_mut().cancel();
        }
        MOVE => {
            if !state.press.borrow().is_armed() {
                return Action::Pass;
            }
            if msg.hwnd != hwnd || msg.w_param & 1 == 0 {
                state.press.borrow_mut().cancel();
            } else {
                let p = point(msg.l_param);
                unsafe {
                    let dpi = GetDpiForWindow(hwnd).max(96);
                    state.press.borrow_mut().moved(
                        p.x,
                        p.y,
                        GetSystemMetricsForDpi(68, dpi),
                        GetSystemMetricsForDpi(69, dpi),
                    );
                }
            }
        }
        WM_KEYDOWN if msg.hwnd == hwnd && unsafe { GetFocus() } == hwnd => {
            state.press.borrow_mut().cancel();
            let key = msg.w_param;
            let tab = key == 9 && !modified(0x11) && !modified(0x12);
            let enter = key == 0x0d && !modified(0x10) && !modified(0x12);
            let menu = (key == 0x5d || (key == 0x79 && modified(0x10)))
                && !modified(0x11)
                && !modified(0x12);
            if !tab && !enter && !menu {
                return Action::Pass;
            }
            let range = unsafe { selected(hwnd) };
            let links = state.ranges.borrow();
            if tab {
                if let Some(next) =
                    gestures::tab_link(&links, range.start, range.end, modified(0x10)).copied()
                {
                    drop(links);
                    unsafe {
                        SendMessageW(hwnd, 0xb1, next.start as usize, next.end as isize);
                        SendMessageW(hwnd, 0xb7, 0, 0);
                    }
                    return Action::Handled;
                }
            } else if menu || modified(0x11) || range.start != range.end {
                // Ctrl+Enter at a caret, or Enter on an explicitly selected link.
                if let Some(link) = gestures::keyboard_link(&links, range.start, range.end).copied()
                {
                    return if msg.l_param & (1 << 30) != 0 {
                        Action::Handled
                    } else if menu {
                        let mut point = Point::default();
                        unsafe {
                            GetCaretPos(&mut point);
                            ClientToScreen(hwnd, &mut point);
                        }
                        Action::Menu {
                            generation: state.generation.get(),
                            link,
                            point,
                        }
                    } else {
                        destination(doc, link)
                    };
                }
            }
        }
        _ => {}
    }
    Action::Pass
}

// Consume only a recognized keyboard gesture. Return ordinary mouse messages
// to RichEdit, so the native caret, clipboard, and text selection keep working.
pub(in super::super) fn dispatch_input(slot: &Slot, root: Hwnd, msg: &Msg) -> bool {
    if !matches!(
        msg.message,
        DOWN | DOUBLE | MOVE | WM_KEYDOWN | 0x1f | 0x215
    ) {
        return false;
    }
    let action = {
        let Ok(view) = slot.view.try_borrow() else {
            return false;
        };
        let Some(view) = view.as_ref() else {
            return false;
        };
        let (reader, doc) = view.reader_content();
        input(reader, doc, msg)
    };
    finish(slot, root, action)
}

unsafe fn notification(reader: &ReaderControl, doc: &ReaderDocument, lp: isize) -> Option<Action> {
    if lp == 0 {
        return None;
    }
    let header = ptr::read_unaligned(lp as *const Header);
    let hwnd = reader.hwnd();
    if header.window != hwnd || header.code != 0x70b {
        return None;
    }
    let event = ptr::read_unaligned(lp as *const EnLink);
    let state = &reader.links;
    if event.message != DOWN && event.message != UP {
        if event.message == DOUBLE {
            state.press.borrow_mut().cancel();
        }
        return Some(Action::Pass);
    }
    let p = point(event.lp);
    let cp = SendMessageW(hwnd, 0xd7, 0, (&p as *const Point) as isize) as i32;
    let bound = event.range;
    let link = if cp >= bound.start && cp < bound.end {
        gestures::at(&state.ranges.borrow(), cp).copied()
    } else {
        None
    };
    let Some(link) = link else {
        state.press.borrow_mut().cancel();
        return Some(Action::Pass);
    };
    if modified(0x10) || modified(0x11) || modified(0x12) {
        state.press.borrow_mut().cancel();
        return Some(Action::Pass);
    }
    if event.message == DOWN {
        state.press.borrow_mut().press(link.index, p.x, p.y);
        return Some(Action::Pass);
    }
    let range = selected(hwnd);
    let dpi = GetDpiForWindow(hwnd).max(96);
    state.press.borrow_mut().moved(
        p.x,
        p.y,
        GetSystemMetricsForDpi(68, dpi),
        GetSystemMetricsForDpi(69, dpi),
    );
    let selection_ok =
        range.start == range.end || (range.start == link.start && range.end == link.end);
    if state.press.borrow_mut().release(link.index) && selection_ok {
        Some(destination(doc, link))
    } else {
        Some(Action::Pass)
    }
}

pub(in super::super) unsafe fn dispatch_notify(slot: &Slot, root: Hwnd, lp: isize) -> bool {
    let action = {
        let Ok(view) = slot.view.try_borrow() else {
            return false;
        };
        let Some(view) = view.as_ref() else {
            return false;
        };
        let (reader, doc) = view.reader_content();
        notification(reader, doc, lp)
    };
    // Never call out to another application while the model is borrowed.
    if let Some(action) = action {
        finish(slot, root, action);
        true
    } else {
        false
    }
}

fn finish(slot: &Slot, root: Hwnd, act: Action) -> bool {
    match act {
        Action::Pass => false,
        Action::Handled => true,
        Action::Menu {
            generation,
            link,
            point,
        } => {
            let picked = unsafe {
                let menu = CreatePopupMenu();
                if menu == 0 {
                    return true;
                }
                let name = Catalogs::current().pane(PaneLabel::OpenLink);
                let chosen = AppendMenuW(menu, 0, 1, wide(name).as_ptr()) != 0
                    && TrackPopupMenuEx(menu, 0x180, point.x, point.y, root, ptr::null()) == 1;
                DestroyMenu(menu);
                chosen && GetWindowLongPtrW(root, GWLP_USERDATA) == slot as *const Slot as isize
            };
            if picked {
                // The native menu pumps messages. Never open a stale target
                // if a different body was displayed while the menu was up.
                let current = slot.view.try_borrow().ok().and_then(|view| {
                    let (reader, doc) = view.as_ref()?.reader_content();
                    (reader.links.generation.get() == generation).then(|| destination(doc, link))
                });
                if let Some(Action::Open(url)) = current {
                    finish(slot, root, Action::Open(url));
                }
            }
            true
        }
        Action::Open(uri) => {
            if !open_web(root, &uri) {
                unsafe {
                    MessageBoxW(
                        root,
                        wide("Windows could not open this web link.").as_ptr(),
                        wide(Catalogs::current().pane(PaneLabel::Link)).as_ptr(),
                        0x10,
                    );
                }
            }
            true
        }
    }
}
#[cfg(not(test))]
fn open_web(root: Hwnd, uri: &str) -> bool {
    #[link(name = "shell32")]
    unsafe extern "system" {
        fn ShellExecuteW(
            parent: Hwnd,
            operation: *const u16,
            file: *const u16,
            parameters: *const u16,
            dir: *const u16,
            show: i32,
        ) -> isize;
    }
    unsafe {
        let hr = CoInitializeEx(ptr::null_mut(), 6);
        if hr < 0 && hr != 0x80010106u32 as i32 {
            return false;
        }
        let result = ShellExecuteW(
            root,
            wide("open").as_ptr(),
            wide(uri).as_ptr(),
            ptr::null(),
            ptr::null(),
            1,
        );
        if hr >= 0 {
            CoUninitialize();
        }
        result > 32
    }
}
#[cfg(test)]
fn open_web(_root: Hwnd, _uri: &str) -> bool {
    true
} // Never start another program from a test.
