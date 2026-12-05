//! Win32 tooltip tools for the visible items of the icon-only folder list.
use super::super::api::{
    wide, CreateWindowExW, DestroyWindow, GetClientRect, Rect, SendMessageW, WM_NCDESTROY,
    WM_SETFONT, WM_SIZE,
};
use std::{
    cell::{Cell, RefCell},
    ffi::c_void,
    mem::{size_of, take},
    ptr::{null, null_mut},
    rc::Rc,
};

#[repr(C)]
struct ToolInfo {
    size: u32,
    flags: u32,
    window: isize,
    id: usize,
    rect: Rect,
    instance: isize,
    text: *mut u16,
    data: isize,
    reserved: *mut c_void,
}

const _: () = assert!(size_of::<ToolInfo>() == if usize::BITS == 64 { 72 } else { 48 });

#[repr(C)]
struct CommonControls {
    size: u32,
    classes: u32,
}

type Subclass = unsafe extern "system" fn(isize, u32, usize, isize, usize, usize) -> isize;

#[link(name = "comctl32")]
extern "system" {
    fn InitCommonControlsEx(init: *const CommonControls) -> i32;
    fn SetWindowSubclass(window: isize, proc: Subclass, id: usize, data: usize) -> i32;
    fn RemoveWindowSubclass(window: isize, proc: Subclass, id: usize) -> i32;
    fn DefSubclassProc(window: isize, message: u32, wparam: usize, lparam: isize) -> isize;
}

const LB_GETCOUNT: u32 = 0x018b;
const LB_GETTOPINDEX: u32 = 0x018e;
const LB_GETITEMRECT: u32 = 0x0198;
const LB_GETTEXT: u32 = 0x0189;
const LB_GETTEXTLEN: u32 = 0x018a;
const TTM_ADDTOOLW: u32 = 0x400 + 50;
const TTM_DELTOOLW: u32 = 0x400 + 51;
const TTM_POP: u32 = 0x400 + 28;

#[derive(Clone, Copy, PartialEq, Eq)]
struct Viewport {
    bounds: [i32; 4],
    top_index: usize,
    row_bounds: [i32; 4],
    count: usize,
}

fn bounds(r: Rect) -> [i32; 4] {
    [r.left, r.top, r.right, r.bottom]
}

struct Tool {
    id: usize,
    _name: Vec<u16>,
}
struct Tips {
    popup: isize,
    viewport: Cell<Option<Viewport>>,
    tools: RefCell<Vec<Tool>>,
    updating: Cell<bool>,
    destroyed: Cell<bool>,
}

fn tool(list: isize, id: usize, rect: Rect, text: *mut u16) -> ToolInfo {
    ToolInfo {
        // TTF_SUBCLASS lets the common control use its system hover delay and dismiss rules.
        size: size_of::<ToolInfo>() as u32,
        flags: 0x10,
        window: list,
        id,
        rect,
        instance: 0,
        text,
        data: 0,
        reserved: null_mut(),
    }
}

unsafe fn visible_tools(list: isize, tips: &Tips) {
    if tips.destroyed.get() || tips.updating.replace(true) {
        return;
    }
    let count = SendMessageW(list, LB_GETCOUNT, 0, 0).max(0) as usize;
    let top_index = SendMessageW(list, LB_GETTOPINDEX, 0, 0).max(0) as usize;
    let mut client = Rect::default();
    GetClientRect(list, &mut client);
    let mut first_row = Rect::default();
    if top_index < count {
        SendMessageW(list, LB_GETITEMRECT, top_index, &mut first_row as *mut Rect as isize);
    }
    let viewport =
        Viewport { bounds: bounds(client), top_index, row_bounds: bounds(first_row), count };
    if tips.viewport.replace(Some(viewport)) != Some(viewport) {
        SendMessageW(tips.popup, TTM_POP, 0, 0);
        let previous = take(&mut *tips.tools.borrow_mut());
        for old in &previous {
            let info = tool(list, old.id, Rect::default(), null_mut());
            SendMessageW(tips.popup, TTM_DELTOOLW, 0, &info as *const ToolInfo as isize);
        }
        drop(previous);
        let mut next = Vec::new();
        for index in top_index..count {
            let mut row = Rect::default();
            if SendMessageW(list, LB_GETITEMRECT, index, &mut row as *mut Rect as isize) < 0
                || row.top >= client.bottom
                || row.bottom <= row.top
            {
                break;
            }
            row.left = row.left.max(client.left);
            row.right = row.right.min(client.right);
            row.top = row.top.max(client.top);
            row.bottom = row.bottom.min(client.bottom);
            if row.left >= row.right || row.top >= row.bottom {
                continue;
            }
            let length = SendMessageW(list, LB_GETTEXTLEN, index, 0);
            if length <= 0 {
                continue;
            }
            let mut name = vec![0u16; length as usize + 1];
            if SendMessageW(list, LB_GETTEXT, index, name.as_mut_ptr() as isize) < 0 {
                continue;
            }
            let id = index + 1;
            let info = tool(list, id, row, name.as_mut_ptr());
            if SendMessageW(tips.popup, TTM_ADDTOOLW, 0, &info as *const ToolInfo as isize) != 0 {
                next.push(Tool { id, _name: name });
            }
        }
        *tips.tools.borrow_mut() = next;
    }
    tips.updating.set(false);
}

unsafe extern "system" fn list_proc(
    list: isize,
    msg: u32,
    wp: usize,
    lp: isize,
    id: usize,
    data: usize,
) -> isize {
    const WM_PAINT: u32 = 0x000f;
    // Acquire a callback-local reference before calling the next window procedure. Synchronous
    // native notifications can tear down the list even while this callback is on the stack.
    let p = data as *const Tips;
    if msg == WM_NCDESTROY {
        let owner = Rc::from_raw(p);
        owner.destroyed.set(true);
        RemoveWindowSubclass(list, list_proc, id);
        DestroyWindow(owner.popup);
        return DefSubclassProc(list, msg, wp, lp);
    }
    if matches!(msg, 0x0180..=0x0182 | 0x0184 | 0x01a0 | 0x01a7 | WM_SETFONT) {
        // Item mutations, row height and WM_SETFONT may replace labels without changing size.
        (*p).viewport.set(None);
    }
    if matches!(msg, WM_PAINT | WM_SIZE | 0x0115 | 0x020a | 0x0197) {
        Rc::increment_strong_count(p);
        let alive = Rc::from_raw(p);
        let result = DefSubclassProc(list, msg, wp, lp);
        visible_tools(list, &alive);
        return result;
    }
    DefSubclassProc(list, msg, wp, lp)
}

pub(super) fn install(list: isize) -> Result<(), String> {
    unsafe {
        let init = CommonControls { size: size_of::<CommonControls>() as u32, classes: 0x4 };
        if InitCommonControlsEx(&init) == 0 {
            return Err("Could not initialize folder tooltips.".into());
        }
        let class = wide("tooltips_class32");
        // WS_POPUP | TTS_ALWAYSTIP | TTS_NOPREFIX preserves literal ampersands in folder names.
        let popup = CreateWindowExW(
            0x0800_0008,
            class.as_ptr(),
            null(),
            0x8000_0003,
            0,
            0,
            0,
            0,
            list,
            0,
            0,
            null_mut(),
        );
        if popup == 0 {
            return Err("Could not create folder tooltips.".into());
        }
        let owner = Rc::new(Tips {
            popup,
            tools: RefCell::new(Vec::new()),
            viewport: Cell::new(None),
            updating: Cell::new(false),
            destroyed: Cell::new(false),
        });
        let raw = Rc::into_raw(owner);
        if SetWindowSubclass(list, list_proc, 1, raw as usize) == 0 {
            DestroyWindow(popup);
            drop(Rc::from_raw(raw));
            return Err("Could not attach folder tooltips.".into());
        }
    }
    Ok(())
}
