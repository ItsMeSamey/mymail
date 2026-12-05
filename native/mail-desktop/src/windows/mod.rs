mod api;
mod body;
mod feed;
mod fonts;
mod locale;
mod prefs;
mod rail;
mod reader;
mod rows;
mod service;
mod source;
mod splitters;
mod theme;
#[cfg(test)]
mod ui_tests;
mod view;

use crate::App;
use api::*;
use std::{
    cell::{Cell, RefCell},
    path::Path,
    ptr,
};
use theme::Theme;
use view::View;
struct Slot {
    view: RefCell<Option<View>>,
    palette: Cell<Theme>,
    rows: std::rc::Rc<RefCell<rows::Rows>>,
    rtl: Cell<bool>,
}
impl Slot {
    fn new() -> Self {
        Self {
            view: RefCell::new(None),
            palette: Cell::new(Theme::read()),
            rows: Default::default(),
            rtl: Cell::new(prefs::rtl()),
        }
    }
}
#[link(name = "gdi32")]
extern "system" {
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
}
#[link(name = "user32")]
extern "system" {
    fn FillRect(dc: isize, rect: *const Rect, brush: isize) -> i32;
}
pub(crate) use service::wake;

#[link(name = "user32")]
extern "system" {
    fn LoadIconW(instance: isize, id: *const u16) -> isize;
}

pub fn background(profile: &Path) -> Result<(), String> {
    service::background(profile)
}

pub fn run(app: App) -> Result<(), String> {
    unsafe {
        SetProcessDpiAwarenessContext(-4);
        let class = wide("SmallThingz.Mail.Window");
        let instance = GetModuleHandleW(ptr::null());
        let wc = WndClass {
            style: 3,
            wnd_proc: Some(window_proc),
            cls_extra: 0,
            wnd_extra: 0,
            instance,
            icon: LoadIconW(instance, 1 as *const u16),
            cursor: LoadCursorW(0, IDC_ARROW as *const u16),
            background: GetSysColorBrush(5),
            menu_name: ptr::null(),
            class_name: class.as_ptr(),
        };
        if RegisterClassW(&wc) == 0 {
            return Err(last_error("Register Mail window"));
        }
        let slot = Slot::new();
        let window = CreateWindowExW(
            0x10000,
            class.as_ptr(),
            wide("Email").as_ptr(),
            WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            980,
            720,
            0,
            0,
            instance,
            (&slot as *const Slot).cast_mut().cast(),
        );
        let result = if window == 0 {
            Err(last_error("Create Mail window"))
        } else {
            let result =
                View::new(window, app, slot.palette.get(), slot.rows.clone()).and_then(|view| {
                    *slot.view.borrow_mut() = Some(view);
                    if let Some(v) = slot.view.borrow_mut().as_mut() {
                        v.layout();
                        v.focus();
                    }
                    ShowWindow(window, SW_SHOW);
                    UpdateWindow(window);
                    let mut msg = Msg::default();
                    loop {
                        match GetMessageW(&mut msg, 0, 0, 0) {
                            -1 => break Err(last_error("Read window messages")),
                            0 => break Ok(()),
                            _ => {}
                        }
                        if msg.message == WM_KEYDOWN && msg.w_param == 0x1b {
                            if let Some(v) = slot.view.borrow_mut().as_mut() {
                                if v.back() {
                                    continue;
                                }
                            }
                        }
                        if IsDialogMessageW(window, &mut msg) == 0 {
                            TranslateMessage(&msg);
                            DispatchMessageW(&msg);
                        }
                    }
                });
            if result.is_err() {
                DestroyWindow(window);
            }
            result
        };
        UnregisterClassW(class.as_ptr(), instance);
        result
    }
}

unsafe extern "system" fn window_proc(w: Hwnd, m: u32, wp: usize, lp: isize) -> isize {
    match m {
        WM_NCCREATE => {
            let cs = &*(lp as *const CreateStruct);
            SetWindowLongPtrW(w, GWLP_USERDATA, cs.create_params as isize);
        }
        WM_NCDESTROY => {
            SetWindowLongPtrW(w, GWLP_USERDATA, 0);
        }
        WM_DESTROY => {
            if let Some(slot) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Slot).as_ref() {
                if let Ok(borrowed) = slot.view.try_borrow() {
                    if let Some(view) = borrowed.as_ref() {
                        view.retire();
                    }
                }
            }
            PostQuitMessage(0);
            return 0;
        }
        0x2c if rail::measure_item(lp, view::RAIL) || rows::measure_item(lp, view::FEED) => {
            return 1
        }
        _ => {}
    }
    if let Some(slot) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Slot).as_ref() {
        // Native children paint synchronously while the view is laying them out.
        // Painting must never require a second borrow of the model.
        if Theme::is_change_message(m) {
            slot.palette.set(Theme::read());
            slot.rtl.set(prefs::rtl());
        }
        let theme = slot.palette.get();
        match m {
            0x2b if rail::draw_item(lp, view::RAIL, Some(&theme)) => return 1,
            0x2b if slot
                .rows
                .try_borrow()
                .is_ok_and(|rows| rows.draw_item(lp, view::FEED, &theme, slot.rtl.get())) =>
            {
                return 1
            }
            WM_CTLCOLOREDIT | WM_CTLCOLORLISTBOX | WM_CTLCOLORSTATIC => {
                SetTextColor(wp as isize, theme.text);
                SetBkColor(wp as isize, theme.background);
                SetDCBrushColor(wp as isize, theme.background);
                return GetStockObject(18);
            }
            0x14 => {
                let mut r = Rect::default();
                GetClientRect(w, &mut r);
                SetDCBrushColor(wp as isize, theme.background);
                FillRect(wp as isize, &r, GetStockObject(18));
                return 1;
            }
            _ => {}
        }
        let result = slot.view.try_borrow_mut().ok().and_then(|mut borrowed| {
            let v = borrowed.as_mut()?;
            let reply = v.message(m, wp, lp, theme);
            Some((reply, v.take_error(), v.take_picker()))
        });
        if let Some((reply, error, pick)) = result {
            if pick {
                let choice = source::pick(w);
                if GetWindowLongPtrW(w, GWLP_USERDATA) != slot as *const Slot as isize {
                    return 0;
                }
                let error = slot.view.borrow_mut().as_mut().and_then(|v| {
                    v.picked(choice);
                    v.take_error()
                });
                if let Some(e) = error {
                    MessageBoxW(w, wide(&e).as_ptr(), wide("Open mailbox").as_ptr(), 0x10);
                }
            }
            // Release the borrow before entering the modal's nested message loop.
            if let Some(error) = error {
                MessageBoxW(w, wide(&error).as_ptr(), wide("Email").as_ptr(), 0x10);
            }
            if let Some(reply) = reply {
                return reply;
            }
        }
    }
    DefWindowProcW(w, m, wp, lp)
}
