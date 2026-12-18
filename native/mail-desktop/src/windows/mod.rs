mod api;
mod body;
mod drafts;
mod feed;
mod fonts;
mod folder_descriptions;
mod imap_setup;
mod job;
mod locale;
mod participants;
mod prefs;
pub(crate) mod quote_date;
use smallthingz_native_ui::mail::windows::folder_rail as rail;
mod reader;
mod reader_find;
mod folder_search;
mod rows;
mod service;
mod source;
mod splitters;
mod subject;
mod storage;
mod surface;
use smallthingz_native_ui::desktop_appearance::windows as theme;
#[cfg(test)]
mod ui_tests;
mod view;
mod welcome_icons;

use crate::App;
use api::*;
use std::{
    cell::{Cell, RefCell},
    path::Path,
    ptr,
};
use theme::Theme;
use view::{Modal, View};
struct Slot {
    view: RefCell<Option<View>>,
    palette: Cell<Theme>,
    surfaces: RefCell<surface::Surfaces>,
    rows: std::rc::Rc<RefCell<rows::Rows>>,
    rtl: Cell<bool>,
    detail_visit: RefCell<Option<crate::reader_navigation::ReaderVisit>>,
    picking_source: Cell<bool>,
    link_popup: Cell<bool>,
    inline_edit: Cell<bool>,
    close_after_edit: Cell<bool>,
    deferred_reader: Cell<Option<usize>>,
}
impl Slot {
    fn new() -> Self {
        let theme = Theme::read();
        Self {
            view: RefCell::new(None),
            palette: Cell::new(theme),
            surfaces: RefCell::new(surface::Surfaces::new(&theme)),
            rows: Default::default(),
            rtl: Cell::new(prefs::rtl()),
            detail_visit: RefCell::new(None),
            picking_source: Cell::new(false),
            link_popup: Cell::new(false),
            inline_edit: Cell::new(false),
            close_after_edit: Cell::new(false),
            deferred_reader: Cell::new(None),
        }
    }

    unsafe fn show_details(&self, root: Hwnd, details:participants::Details) -> Option<String> {
        if self.detail_visit.borrow().is_some() || self.picking_source.get()
            || GetWindowLongPtrW(root,GWLP_USERDATA) != self as *const Slot as isize
            || GetWindowLongPtrW(root,-16) as u32 & 0x0800_0000 != 0 { return None; }
        let focus = GetFocus();
        self.detail_visit.replace(Some(details.visit.clone()));
        let result = details.show(root, &self.surfaces).err();
        let same_visit = self.detail_visit.take().is_some_and(|visit| self.view.try_borrow().ok()
            .is_some_and(|v|v.as_ref().is_some_and(|v|v.matches_detail_visit(&visit))));
        if same_visit && GetActiveWindow() == root && GetWindowLongPtrW(root,GWLP_USERDATA) == self as *const Slot as isize
            && matches!(GetFocus(), h if h == 0 || h == root) && IsChild(root,focus) != 0
            && GetWindowLongPtrW(focus,-16) as u32 & (WS_VISIBLE | 0x0800_0000) == WS_VISIBLE {
            SetFocus(focus);
        }
        result
    }

    #[cfg(test)]
    unsafe fn pick_source(&self, root: Hwnd, request: source::Pick, pick: impl FnOnce(Hwnd) -> Result<Option<std::path::PathBuf>, String>) -> Option<String> {
        self.select_source(root, request, |w| pick(w).map(source::Choice::File))
    }

    unsafe fn select_source(&self, root: Hwnd, request: source::Pick, pick: impl FnOnce(Hwnd) -> Result<source::Choice, String>) -> Option<String> {
        if self.picking_source.get() || GetWindowLongPtrW(root, GWLP_USERDATA) != self as *const Slot as isize
            || GetWindowLongPtrW(root, -16) as u32 & 0x0800_0000 != 0 { return None; }
        enum Origin {
            Maildir(crate::store::MaildirPickerOrigin),
            Imap(crate::store::MaildirPickerOrigin),
            Switch(crate::store::AccountPickerOrigin),
            Welcome,
        }
        let original = {
            let view = self.view.try_borrow().ok()?;
            let view = view.as_ref()?;
            if !view.can_pick(request) { return None; }
            match request {
                source::Pick::Maildir => Origin::Maildir(view.maildir_picker_origin()?),
                source::Pick::Imap { .. } | source::Pick::Manage { .. } => Origin::Imap(view.maildir_picker_origin()?),
                source::Pick::SwitchAccount { .. } => {
                    let Some(origin) = view.account_picker_origin() else { return Some(crate::store::SOURCE_CHANGED.into()); };
                    Origin::Switch(origin)
                }
                source::Pick::ExistingAccount { .. } => Origin::Welcome,
            }
        };
        let initial_focus = GetFocus();
        self.picking_source.set(true);
        let choice = pick(root);
        self.picking_source.set(false);
        // The shell dialog can synchronously close its owner before returning.
        if GetWindowLongPtrW(root, GWLP_USERDATA) != self as *const Slot as isize
            || GetWindowLongPtrW(root,-16) as u32 & 0x0800_0000 != 0 { return None; }
        let (error, committed_focus, same_visit) = {
            let mut borrow = self.view.try_borrow_mut().ok()?;
            let view = borrow.as_mut()?;
            if !view.can_pick(request) { return None; }
            let committed = match (original, choice) {
                (Origin::Imap(origin), Ok(source::Choice::Imap(Some(setup)))) => view.setup_imap(&origin, setup),
                (Origin::Imap(_), Ok(source::Choice::Imap(None))) => Ok(false),
                (Origin::Maildir(origin), Ok(source::Choice::File(choice))) => {
                    if choice.is_none() { return None; }
                    match view.maildir_picker_current(&origin) {
                        Ok(true) => { view.picked(Ok(choice)); Ok(false) }
                        Ok(false) => return None,
                        Err(e) => return Some(e.to_owned()),
                    }
                }
                (Origin::Welcome, Ok(source::Choice::File(choice))) => view.picked_account(Ok(choice)),
                (Origin::Switch(origin), Ok(source::Choice::File(choice))) => view.picked_another(&origin, Ok(choice)),
                (_, Err(error)) => Err(error),
                _ => return None,
            };
            let (target, error) = match committed {
                Ok(changed) => (changed.then(|| view.focus_target()), None),
                Err(e) => (None, Some(e)),
            };
            (error.or(view.take_error()), target, !matches!(request, source::Pick::Maildir) && view.can_pick(request))
        };
        // Shell return and repopulating/layout of the new Inbox can both transfer
        // focus synchronously. Do not take it back from a new child or another window.
        if GetWindowLongPtrW(root, GWLP_USERDATA) == self as *const Slot as isize
            && GetActiveWindow() == root && GetWindowLongPtrW(root, -16) as u32 & 0x0800_0000 == 0 {
            let now = GetFocus();
            let vacant = now == 0 || now == root;
            let target = match committed_focus {
                Some(h) if vacant || (now == initial_focus && IsChild(root, now) != 0) => Some(h),
                None if vacant && same_visit && initial_focus != root => Some(initial_focus),
                _ => None,
            };
            if let Some(h) = target {
                if h == root || (IsChild(root, h) != 0 &&
                    GetWindowLongPtrW(h, -16) as u32 & (WS_VISIBLE | 0x0800_0000) == WS_VISIBLE) {
                    SetFocus(h);
                }
            }
        }
        error
    }
}
#[link(name = "gdi32")]
extern "system" {
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
}

// Keep the native edit/list selection, buttons and focus cues. Return a stock
// brush directly from the dialog procedure; the DC owns its current color.
unsafe fn dialog_brush(msg: u32, wp: usize, colors: &Cell<Theme>) -> Option<isize> {
    use ::windows::Win32::{Graphics::Gdi::DC_BRUSH, UI::WindowsAndMessaging::WM_CTLCOLORDLG};
    if !matches!(msg, WM_CTLCOLOREDIT | WM_CTLCOLORLISTBOX | WM_CTLCOLORSTATIC | WM_CTLCOLORDLG) {
        return None;
    }
    let t = colors.get();
    let dc = wp as isize;
    SetTextColor(dc, t.text);
    SetBkColor(dc, t.background);
    SetDCBrushColor(dc, t.background);
    Some(GetStockObject(DC_BRUSH.0))
}

#[test]
fn native_dialog_brush_tracks_the_palette_without_taking_over_buttons() {
    use ::windows::Win32::{
        Graphics::Gdi::{CreateCompatibleDC, DC_BRUSH, DeleteDC, GetBkColor, GetDCBrushColor, GetTextColor},
        UI::WindowsAndMessaging::{WM_CTLCOLORBTN, WM_CTLCOLORDLG},
    };
    unsafe {
        let dc = CreateCompatibleDC(None);
        assert!(!dc.0.is_null());
        let wp = dc.0 as usize;
        let colors = Cell::new(Theme { dark: true, high_contrast: false, text: 0xeeddcc,
            background: 0x181511, accent: 0, accent_text: 0xffffff });
        for msg in [WM_CTLCOLORDLG, WM_CTLCOLOREDIT, WM_CTLCOLORSTATIC, WM_CTLCOLORLISTBOX] {
            for high_contrast in [false, true] {
                let t = Theme { high_contrast, text: if high_contrast { 0x33ee22 } else { 0xeeddcc },
                    background: if high_contrast { 0x220000 } else { 0x181511 }, ..colors.get() };
                colors.set(t);
                assert_eq!(dialog_brush(msg, wp, &colors), Some(GetStockObject(DC_BRUSH.0)));
                assert_eq!((GetTextColor(dc).0, GetBkColor(dc).0, GetDCBrushColor(dc).0),
                    (t.text, t.background, t.background));
            }
        }
        assert_eq!(dialog_brush(WM_CTLCOLORBTN, wp, &colors), None);
        assert!(DeleteDC(dc).as_bool());
    }
}

#[link(name = "user32")]
extern "system" {
    fn GetDlgCtrlID(window: Hwnd) -> i32;
}
pub(crate) use service::wake;

#[link(name = "user32")]
extern "system" {
    fn GetKeyState(key: i32) -> i16;
    fn GetCapture() -> Hwnd;
    fn GetActiveWindow() -> Hwnd;
    fn IsChild(parent: Hwnd, child: Hwnd) -> i32;
    fn LoadIconW(instance: isize, id: *const u16) -> isize;
    fn LoadAcceleratorsW(instance: isize, id: *const u16) -> isize;
    fn TranslateAcceleratorW(window: Hwnd, table: isize, msg: *const Msg) -> i32;
}

pub(super) fn reader_image_label() -> &'static str {
    let ids = locale::preferred_ids();
    smallthingz_native_ui::mail::image_label(&ids.iter().map(String::as_str).collect::<Vec<_>>())
}

pub fn background(profile: &Path) -> Result<(), String> {
    service::background(profile)
}

pub fn run(app: App, compose: Option<crate::draft::DraftSession>) -> Result<(), String> {
    unsafe {
        SetProcessDpiAwarenessContext(-4);
        // Lives past destruction of every RichEdit HWND in this UI loop.
        let _ole = reader::images::Apartment::start();
        let class = wide("SmallThingz.Mail.Window");
        let instance = GetModuleHandleW(ptr::null());
        let shortcuts = LoadAcceleratorsW(instance, 2 as *const u16);
        if shortcuts == 0 {
            return Err(last_error("Load Mail keyboard shortcuts"));
        }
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
        let compose = compose.map(|seed| (app.draft_target(), seed));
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
                    }
                    ShowWindow(window, SW_SHOW);
                    if let Some(v) = slot.view.borrow().as_ref() {
                        v.focus();
                    }
                    UpdateWindow(window);
                    if let Some((profile, seed)) = compose {
                        if let Err(error) = drafts::compose(window, &profile, Some(seed)) {
                            MessageBoxW(window, wide(&error).as_ptr(), wide("Email").as_ptr(), 0x10);
                        }
                    }
                    let mut msg = Msg::default();
                    loop {
                        match GetMessageW(&mut msg, 0, 0, 0) {
                            -1 => break Err(last_error("Read window messages")),
                            0 => break Ok(()),
                            _ => {}
                        }
                        if reader_find::dispatch(&slot, window, &msg) || reader::dispatch_input(&slot, window, &msg) {
                            continue;
                        }
                        if TranslateAcceleratorW(window, shortcuts, &msg) != 0 {
                            continue;
                        }
                        if subject::dispatch_key(&slot, window, &msg) || dispatch_back(&slot, window, &msg) || dispatch_feed_key(&slot, &msg) || dispatch_reader_key(&slot, &msg) {
                            continue;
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

unsafe fn modified_key() -> bool {
    [0x10, 0x11, 0x12, 0x5b, 0x5c].iter().any(|&key| GetKeyState(key) < 0)
}

#[link(name = "imm32")]
unsafe extern "system" {
    fn ImmGetContext(hwnd: Hwnd) -> isize;
    fn ImmGetOpenStatus(context: isize) -> i32;
    fn ImmReleaseContext(hwnd: Hwnd, context: isize) -> i32;
}

unsafe fn ime_open(hwnd: Hwnd) -> bool {
    let context = ImmGetContext(hwnd);
    if context == 0 { return false; }
    let open = ImmGetOpenStatus(context) != 0;
    ImmReleaseContext(hwnd, context);
    open
}

enum FeedKey { CheckMail, Sort(crate::reader_navigation::SortShortcut) }

unsafe fn dispatch_feed_key(slot: &Slot, msg: &Msg) -> bool {
    use crate::reader_navigation::ReaderShortcut;
    let key = match (msg.message,msg.w_param) {
        (WM_KEYDOWN,0x74) => FeedKey::CheckMail, // desktop F5, never WM_CHAR 't' (same numeric value)
        (0x0102,letter) => match u32::try_from(letter).ok().and_then(ReaderShortcut::letter) {
            Some(ReaderShortcut::Sort(action)) => FeedKey::Sort(action), _ => return false,
        },
        _ => return false,
    };
    if msg.l_param & (1 << 29) != 0 || slot.picking_source.get() || modified_key()
        || GetFocus() != msg.hwnd || GetCapture() != 0 { return false; }
    let target = slot.view.try_borrow().ok().and_then(|view| view.as_ref()?.feed_key_target(msg.hwnd,key));
    let Some((root,menu,pos)) = target else { return false };
    // An open input method owns its input, including commits that arrive as WM_CHAR.
    if ime_open(msg.hwnd) { return false; }
    // Consume repeats on an offered command without starting another operation.
    if msg.l_param & (1 << 30) == 0 {
        SendMessageW(root,0x126,pos,menu);
    }
    true
}

unsafe fn dispatch_reader_key(slot: &Slot, msg: &Msg) -> bool {
    use crate::reader_navigation::{ReaderShortcut, Step};
    // WM_CHAR contains the character produced by the current keyboard layout.
    let shortcut = match (msg.message, msg.w_param) {
        (WM_KEYDOWN, 0x25) => ReaderShortcut::Move(Step::Previous),
        (WM_KEYDOWN, 0x27) => ReaderShortcut::Move(Step::Next),
        (0x0102, value) => match u32::try_from(value).ok().and_then(ReaderShortcut::letter) {
            Some(action) => action, None => return false,
        },
        _ => return false,
    };
    if slot.picking_source.get() || msg.l_param & (1 << 29) != 0 || modified_key()
        || GetFocus() != msg.hwnd || GetCapture() != 0 { return false; }
    // WM_CHAR can be committed input from an IME rather than a fresh shortcut.
    // Decide before navigation mutates the reader, not just before opening a draft.
    if msg.message == 0x0102 && ime_open(msg.hwnd) { return false; }
    let target = {
        let Ok(mut borrowed) = slot.view.try_borrow_mut() else { return false };
        let Some(view) = borrowed.as_mut() else { return false };
        if !view.shortcut_input_offered(msg.hwnd) { return false; }
        match shortcut {
            ReaderShortcut::Compose if msg.l_param & (1 << 30) == 0 =>
                view.compose_shortcut_target(msg.hwnd).map(|root| (root, view::NEW_DRAFT, 0)),
            ReaderShortcut::Compose | ReaderShortcut::Sort(_) => return false, // sorting belongs exclusively to the feed
            _ if !view.reader_key_owner(msg.hwnd, msg.message == WM_KEYDOWN) => return false,
            ReaderShortcut::Move(step) => return view.adjacent(step),
            ReaderShortcut::Reply | ReaderShortcut::Forward if msg.l_param & (1 << 30) == 0 => {
                let id = if matches!(shortcut, ReaderShortcut::Reply) { view::REPLY } else { view::FORWARD };
                view.reader_action_target(id)
            }
            ReaderShortcut::Reply | ReaderShortcut::Forward => return false,
        }
    };
    let Some((root, command, control)) = target else { return false };
    // Opening a modal dialog can reenter the window procedure.
    let notify = usize::from(command == view::NEW_DRAFT) << 16; // fresh keyboard command, not a menu notification
    SendMessageW(root, WM_COMMAND, usize::from(command) | notify, control);
    true
}

unsafe fn dispatch_back(slot: &Slot, window: Hwnd, msg: &Msg) -> bool {
    if msg.message != WM_KEYDOWN || msg.w_param != 0x1b
        || slot.picking_source.get() || GetFocus() != msg.hwnd || GetCapture() != 0
        || (msg.hwnd != window && IsChild(window, msg.hwnd) == 0)
        || modified_key()
    {
        return false;
    }
    let Ok(mut borrowed) = slot.view.try_borrow_mut() else { return false };
    borrowed.as_mut().is_some_and(|view| view.escape(msg.hwnd))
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
        if slot.inline_edit.get() {
            if m == WM_CLOSE { slot.close_after_edit.set(true); return 0; }
            // No reader navigation or menu dispatch during a TOM mutation.
            // Defer only the scalar wake cookie; never replay stale UI commands.
            if matches!(m, WM_COMMAND | feed::ACTIVATE) { return 0; }
            if m == body::READY { slot.deferred_reader.set(Some(wp)); return 0; }
            if matches!(m, 0x117 | 0x126 | 0x7b | 0x4e | reader::POINTER_MENU) { return 0; }
        }
        // The shell pumps messages before the selected file or folder is returned.
        // Do not start a picker or refresh beneath it. Close/destruction and paint stay live.
        if slot.picking_source.get() && matches!(m, WM_COMMAND | 0x117 | 0x126 | 0x7b | feed::ACTIVATE) { return 0; }
        if m == 0x4e {
            if let Some(result)=reader::dispatch_notify(slot,w,lp) { return result; }
        }
        if m == reader::POINTER_MENU { reader::dispatch_popup(slot,w,wp,lp); return 0; }
        // Native children paint synchronously while the view is laying them out.
        // Painting must never require a second borrow of the model.
        if Theme::is_change_message(m) {
            let next = Theme::read();
            if let Ok(mut surfaces) = slot.surfaces.try_borrow_mut() {
                surfaces.retheme(&next);
                slot.palette.set(next);
            }
            slot.rtl.set(prefs::rtl());
        }
        if m == splitters::WM_SYSCOLORCHANGE {
            splitters::forward_system_colors(w);
        }
        let theme = slot.palette.get();
        // Native edit/form controls and authored document content retain their
        // own background. Grain is restricted to Mail-owned chrome.
        if matches!(m, 0x2b | WM_CTLCOLOREDIT | WM_CTLCOLORLISTBOX | WM_CTLCOLORSTATIC | 0x14) {
            if let Ok(surfaces) = slot.surfaces.try_borrow() {
                match m {
                    0x2b if participants::activation::draw_item(lp, &theme, &surfaces, slot.rtl.get()) => return 1,
                    0x2b if rail::draw_item(lp, view::RAIL,
                        |dc, [left, top, right, bottom], active| surfaces.fill(
                            dc, &Rect { left, top, right, bottom },
                            if active { surface::Role::Selected } else { surface::Role::Base }),
                        |active, width| surfaces.folder_stroke(active, width,
                            if active { theme.accent_text } else { theme.text })) => return 1,
                    0x2b if slot.rows.try_borrow().is_ok_and(|rows|
                        rows.draw_item(lp, view::FEED, slot.rtl.get(), &surfaces)) => return 1,
                    WM_CTLCOLOREDIT | WM_CTLCOLORLISTBOX | WM_CTLCOLORSTATIC => {
                        let dc = wp as isize;
                        let id = GetDlgCtrlID(lp);
                        let role = if m == WM_CTLCOLORLISTBOX && id == i32::from(view::FEED) {
                            surface::Role::FeedPage
                        } else { surface::Role::Base };
                        SetTextColor(dc, surfaces.ink(role));
                        SetBkColor(dc, surfaces.color(role));
                        if m != WM_CTLCOLOREDIT && view::grain_chrome(id) {
                            SetBkMode(dc, 1); // TRANSPARENT glyph backgrounds
                            return surfaces.brush(dc, role);
                        }
                        SetDCBrushColor(dc, theme.background);
                        return GetStockObject(18);
                    }
                    0x14 => {
                        let mut r = Rect::default();
                        GetClientRect(w, &mut r);
                        surfaces.fill(wp as isize, &r, surface::Role::Base);
                        return 1;
                    }
                    _ => {}
                }
            }
        }
        if slot.inline_edit.get() { return DefWindowProcW(w, m, wp, lp); }
        let result = slot.view.try_borrow_mut().ok().and_then(|mut borrowed| {
            let v = borrowed.as_mut()?;
            let reply = v.message(m, wp, lp, theme);
            let stale = slot.detail_visit.borrow().as_ref().is_some_and(|visit| !v.matches_detail_visit(visit));
            Some((reply, v.take_error(), v.take_modal(), stale, v.take_images()))
        });
        if let Some((reply, error, modal, stale, images)) = result {
            if let Some(job) = images { reader::images::publish(slot, w, job); }
            if stale { slot.detail_visit.take(); participants::close_if_showing(w); }
            // DialogBoxParamW and the shell picker run nested message loops.
            // All view borrows must end first; native dialogs restore owner focus.
            let error = match modal {
                Some(Modal::Pick(request)) => slot.select_source(w, request, |root| source::pick(root, request)),
                Some(Modal::Storage(profile)) => storage::show(w, &profile).err(),
                Some(Modal::Participants(snapshot)) => slot.show_details(w,snapshot),
                Some(Modal::SubjectMenu(menu)) => match menu.chosen(w) {
                    Some(subject::Choice::Copy) =>
                        subject::publish(slot,w,&menu.offer,|h,s|participants::clipboard::publish(h,s)).err().map(|e|e.to_string()),
                    Some(subject::Choice::Headers) if GetWindowLongPtrW(w,GWLP_USERDATA) == slot as *const Slot as isize
                        && !slot.picking_source.get() && slot.detail_visit.borrow().is_none() => {
                        let snapshot = slot.view.try_borrow().ok().and_then(|v| v.as_ref()?.subject_headers(&menu.offer));
                        snapshot.and_then(|s| slot.show_details(w,s))
                    }
                    _ => None,
                },
                Some(Modal::SenderMenu(menu)) => {
                    let Some(action) = menu.chosen(w) else { return 0 };
                    if GetWindowLongPtrW(w, GWLP_USERDATA) != slot as *const Slot as isize {
                        return 0;
                    }
                    // Recheck the offer after the menu loop and release the borrow
                    // before entering the clipboard or opening the editor.
                    match action {
                        participants::SenderAction::Compose => {
                            let draft = slot.view.try_borrow().ok().and_then(|v| v.as_ref()?.sender_compose(&menu));
                            draft.and_then(|(profile, seed)| drafts::compose(w, &profile, Some(seed)).err())
                        }
                        participants::SenderAction::Copy(copy) => {
                            let text = slot.view.try_borrow().ok().and_then(|v| v.as_ref()?.sender_copy(&menu, copy));
                            text.and_then(|s| participants::clipboard::publish(w, &s).err()).map(|e| e.to_string())
                        }
                    }
                }
                Some(Modal::Compose(profile, seed)) => {
                    let from_button = m == WM_COMMAND && wp == usize::from(view::NEW_DRAFT) && lp != 0 && GetFocus() == lp;
                    let result = drafts::compose(w, &profile, seed).err();
                    // DialogBox can return focus to its owner rather than the child that
                    // opened it. Don't override a new focus, view, or retired window.
                    if from_button && GetWindowLongPtrW(w, GWLP_USERDATA) == slot as *const Slot as isize
                        && slot.view.borrow().as_ref().is_some_and(|view| view.should_restore_compose_focus(lp)) {
                        SetFocus(lp);
                    }
                    result
                }
                Some(Modal::Drafts(profile)) => drafts::drafts(w, &profile).err(),
                None => None,
            }
            .or(error);
            if let Some(error) = error {
                if GetWindowLongPtrW(w, GWLP_USERDATA) == slot as *const Slot as isize {
                    MessageBoxW(w, wide(&error).as_ptr(), wide("Email").as_ptr(), 0x10);
                }
            }
            if let Some(reply) = reply {
                return reply;
            }
        }
    }
    DefWindowProcW(w, m, wp, lp)
}
