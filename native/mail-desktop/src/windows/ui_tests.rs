//! These cases require a Windows desktop and its actual common controls and SQLite.
//! Windows stay hidden or offscreen; only the test's private database is used.
use super::{api::*, body, feed, view::View, window_proc, Slot};
use crate::{tests::Fixture, App};
use std::{
    cell::{Cell, RefCell},
    ptr,
    sync::atomic::{AtomicU32, Ordering},
    time::{Duration, Instant},
};

#[link(name = "imm32")]
unsafe extern "system" { fn ImmAssociateContext(hwnd: Hwnd, context: isize) -> isize; }

#[link(name = "user32")]
extern "system" {
    fn GetDlgItem(root: Hwnd, id: i32) -> Hwnd;
    fn GetClassNameW(window: Hwnd, output: *mut u16, size: i32) -> i32;
    fn GetPropW(window: Hwnd, key: *const u16) -> Hwnd;
    fn EnableWindow(window: Hwnd, enabled: i32) -> i32;
    fn MsgWaitForMultipleObjects(
        count: u32,
        handles: *const isize,
        all: i32,
        timeout: u32,
        wake: u32,
    ) -> u32;
    fn GetWindowRect(window: Hwnd, bounds: *mut Rect) -> i32;
    fn GetSubMenu(menu: isize, position: i32) -> isize;
    fn GetMenuStringW(menu: isize, item: u32, text: *mut u16, size: i32, flags: u32) -> i32;
    fn PeekMessageW(message: *mut Msg, window: Hwnd, first: u32, last: u32, remove: u32) -> i32;
    fn PostMessageW(window: Hwnd, msg: u32, wp: usize, lp: isize) -> i32;
}

const RAIL: i32 = 100;
const FOLDERS: i32 = 101;
const FEED: i32 = 102;
const READER: i32 = 103;
const BACK: i32 = 104;
const STATUS: i32 = 105;
const SUBJECT: i32 = 106;
const SENDER: i32 = 107;
const SENDER_ADDRESS: i32 = 0x7312;
const NOTICE: i32 = 108;
const CHOOSE: i32 = 114;
const COMPOSE: i32 = super::view::NEW_DRAFT as i32;
const OPEN_ACCOUNT: i32 = super::view::OPEN_ACCOUNT as i32;
const REFRESH: usize = 115;
const FOLDER_DIVIDER: i32 = 0x7300;
const FEED_DIVIDER: i32 = 0x7301;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum DetailsKey {
    Off,
    Tab,
    Escape,
    SentEscape,
    ReadAndClose,
}

// Observe only a details dialog attached to our own synthetic window. The
// callback must not assert or retain a borrow across nested SendMessage calls.
thread_local! {
    static READ_ONLY_SELECTION: Cell<bool> = const { Cell::new(false) };
    static OBSERVE_DETAILS: Cell<Hwnd> = const { Cell::new(0) };
    static DETAILS_KEY: Cell<DetailsKey> = const { Cell::new(DetailsKey::Off) };
    static OBSERVE_REPLY: Cell<Hwnd> = const { Cell::new(0) };
    static CLOSE_WITHOUT_SAVE: Cell<bool> = const { Cell::new(false) };
    static RESUME_ONLY_DRAFT: Cell<Hwnd> = const { Cell::new(0) };
    static EDITOR_TITLE: RefCell<Option<(Option<String>, Option<String>, bool, Option<i32>)>> = const { RefCell::new(None) };
    static MOVE_LINK_CARET_IN_MENU: Cell<Hwnd> = const { Cell::new(0) };
    static OBSERVE_SENDER_MENU: Cell<Option<(Hwnd, Option<usize>)>> = const { Cell::new(None) };
    static SENDER_ITEMS: RefCell<Vec<String>> = const { RefCell::new(Vec::new()) };
    static REPLY_FIELDS: RefCell<Option<[Option<String>; 5]>> = const { RefCell::new(None) };
    static OBSERVED: RefCell<Option<(String, String)>> = const { RefCell::new(None) };
}

unsafe fn control_text(child: Hwnd) -> Option<String> {
    if child == 0 {
        return None;
    }
    let len = SendMessageW(child, 0x0e, 0, 0);
    if !(0..=8192).contains(&len) {
        return None;
    }
    let mut buf = vec![0; len as usize + 1];
    let got = SendMessageW(child, 0x0d, buf.len(), buf.as_mut_ptr() as isize);
    if !(0..=len).contains(&got) {
        return None;
    }
    String::from_utf16(&buf[..got as usize]).ok()
}

// Production handles every control message. Only remove normal desktop monitor
// tracking bounds, so the same offscreen window can cover wide mode on small hosts.
unsafe extern "system" fn fixture_proc(h: Hwnd, m: u32, w: usize, l: isize) -> isize {
    if m == 0x117 { // WM_INITMENUPOPUP on our window only
        if let Some((_, selection)) = OBSERVE_SENDER_MENU.get().filter(|(owner, _)| *owner == h) {
            OBSERVE_SENDER_MENU.set(None);
            let reader=MOVE_LINK_CARET_IN_MENU.replace(0);
            if reader!=0 { SendMessageW(reader,0xb1,0,0); } // actual RichEdit selection changed during popup
            SENDER_ITEMS.replace((0..GetMenuItemCount(w as isize).clamp(0, 8)).map(|index| {
                let mut text = [0u16; 256];
                let n = GetMenuStringW(w as isize, index as u32, text.as_mut_ptr(), text.len() as i32, 0x400);
                String::from_utf16_lossy(&text[..n.max(0) as usize])
            }).collect());
            if let Some(index) = selection {
                PostMessageW(h, WM_KEYDOWN, 0x24, 1); // Home: first item independent of pointer position
                for _ in 0..index { PostMessageW(h, WM_KEYDOWN, 0x28, 1); }
                PostMessageW(h, WM_KEYDOWN, 0x0d, 1);
            } else { PostMessageW(h, WM_KEYDOWN, 0x1b, 1); }
        }
    }
    if m == 0x0121 && w == 0 && l != 0 && RESUME_ONLY_DRAFT.get() == h && GetDlgItem(l, 100) != 0 {
        RESUME_ONLY_DRAFT.set(0);
        SendMessageW(GetDlgItem(l, 1), 0xf5, 0, 0); // chooser's Resume
        return 0;
    }
    if m == 0x0121 && w == 0 && l != 0 && OBSERVE_REPLY.get() == h && GetDlgItem(l, 204) != 0 {
        OBSERVE_REPLY.set(0);
        let (before, focus) = (control_text(l), GetFocus());
        SetWindowTextW(l, wide("fixture: stale title").as_ptr());
        SendMessageW(l, WM_SETTINGCHANGE, 0, 0);
        let field = (200..=204).find(|&id| focus == GetDlgItem(l, id));
        EDITOR_TITLE.replace(Some((before, control_text(l), GetFocus() == focus, field)));
        REPLY_FIELDS.replace(Some([200,201,202,203,204].map(|id| control_text(GetDlgItem(l, id)))));
        let id = if CLOSE_WITHOUT_SAVE.replace(false) { 2 } else { 1 };
        SendMessageW(GetDlgItem(l,id), 0xf5, 0, 0); // stock Close or Save and close
        return 0;
    }
    if m == 0x0121 && w == 0 && l != 0 && OBSERVE_DETAILS.get() == h // WM_ENTERIDLE, MSGF_DIALOGBOX
        && GetPropW(h, wide("SmallThingz.Mail.MessageDetails.Dialog").as_ptr()) == l
    {
        // Post keys to the focused child so the real dialog manager handles them.
        // Check focus on its next idle turn, not while Tab is being dispatched.
        let step = DETAILS_KEY.get();
        if matches!(step, DetailsKey::Tab | DetailsKey::Escape) {
            let (id, key, next) = if step == DetailsKey::Tab {
                (10, 9, DetailsKey::Escape)
            } else {
                (1, 0x1b, DetailsKey::SentEscape)
            };
            let child = GetDlgItem(l, id);
            if child != 0 && GetFocus() == child
                && (id != 10 || GetWindowLongPtrW(child, -16) as u32 & ES_READONLY != 0)
            {
                DETAILS_KEY.set(next);
                if next == DetailsKey::SentEscape {
                    OBSERVE_DETAILS.set(0);
                }
                if PostMessageW(child, WM_KEYDOWN, key, 1) != 0 {
                    return 0;
                }
            }
            // Report a failure outside the callback instead of leaving it modal.
            DETAILS_KEY.set(DetailsKey::Off);
            OBSERVE_DETAILS.set(0);
            SendMessageW(l, WM_CLOSE, 0, 0);
            return 0;
        }
        OBSERVE_DETAILS.set(0);
        OBSERVED.replace(control_text(l).zip(control_text(GetDlgItem(l, 10))));
        if step == DetailsKey::ReadAndClose {
            let edit = GetDlgItem(l,10);
            SendMessageW(edit,0xb1,0,7); // EM_SETSEL: the original native EDIT, not a copied surrogate
            READ_ONLY_SELECTION.set(GetFocus()==edit && GetWindowLongPtrW(edit,-16) as u32 & ES_READONLY != 0
                && SendMessageW(edit,0xb0,0,0) == 7 << 16);
            DETAILS_KEY.set(DetailsKey::Off);
            SendMessageW(l,WM_CLOSE,0,0);
            return 0;
        }
        // Simulate a source selection change in the owning window. The product
        // must close the now-stale window, not the test.
        let folders = GetDlgItem(h, FOLDERS);
        let archive = SendMessageW(
            folders,
            0x158,
            usize::MAX,
            wide("Archive").as_ptr() as isize,
        );
        if archive >= 0 {
            SendMessageW(folders, 0x14e, archive as usize, 0);
            SendMessageW(h, WM_COMMAND, FOLDERS as usize | (9 << 16), folders);
        }
        return 0;
    }
    if m == 0x24 {
        // WM_GETMINMAXINFO
        let info = &mut *(l as *mut [Point; 5]);
        info[4] = Point {
            x: 32_767,
            y: 32_767,
        };
        return 0;
    }
    window_proc(h, m, w, l)
}

struct Window {
    hwnd: Hwnd,
    instance: isize,
    class: Vec<u16>,
    slot: Box<Slot>,
}

impl Drop for Window {
    fn drop(&mut self) {
        unsafe {
            if self.hwnd != 0 {
                DestroyWindow(self.hwnd); // Production WM_DESTROY retires both workers.
                let mut msg = Msg::default();
                PeekMessageW(&mut msg, 0, 0x12, 0x12, 1); // Remove this test thread's WM_QUIT.
            }
            UnregisterClassW(self.class.as_ptr(), self.instance);
        }
    }
}

impl Window {
    unsafe fn new(app: App) -> Self {
        static NEXT: AtomicU32 = AtomicU32::new(0);
        let class = wide(&format!(
            "SmallThingz.Mail.UiTest.{}",
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        let instance = GetModuleHandleW(ptr::null());
        let wc = WndClass {
            style: 0,
            wnd_proc: Some(fixture_proc),
            cls_extra: 0,
            wnd_extra: 0,
            instance,
            icon: 0,
            cursor: 0,
            background: 0,
            menu_name: ptr::null(),
            class_name: class.as_ptr(),
        };
        assert_ne!(
            RegisterClassW(&wc),
            0,
            "{}",
            last_error("register test class")
        );
        let slot = Box::new(Slot::new());
        let mut window = Self {
            hwnd: 0,
            instance,
            class,
            slot,
        };
        window.hwnd = CreateWindowExW(
            0,
            window.class.as_ptr(),
            wide("Mail test").as_ptr(),
            WS_OVERLAPPEDWINDOW,
            0,
            0,
            320,
            640,
            0,
            0,
            instance,
            (&*window.slot as *const Slot).cast_mut().cast(),
        );
        assert_ne!(
            window.hwnd,
            0,
            "{}",
            last_error("create hidden test window")
        );
        let mut view = View::new(
            window.hwnd,
            app,
            window.slot.palette.get(),
            window.slot.rows.clone(),
        )
        .unwrap();
        view.layout();
        *window.slot.view.borrow_mut() = Some(view);
        window
    }

    unsafe fn item(&self, id: i32) -> Hwnd {
        let child = GetDlgItem(self.hwnd, id);
        assert_ne!(child, 0, "child {id} not created");
        child
    }

    unsafe fn mail_enabled(&self, id: u32) -> bool {
        let state = GetMenuState(GetSubMenu(GetMenu(self.hwnd), 0), id, 0); // MF_BYCOMMAND
        assert_ne!(state, u32::MAX);
        state & 3 == 0 // Neither MF_GRAYED nor MF_DISABLED.
    }

    unsafe fn show_offscreen(&self) {
        assert_ne!(SetWindowPos(self.hwnd, 0, -30_000, -30_000, 320, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        ShowWindow(self.hwnd, SW_SHOW);
    }

    unsafe fn visible(&self, id: i32) -> bool {
        // Inspect the layout's child visibility even when a test hides the root.
        GetWindowLongPtrW(self.item(id), -16) as u32 & WS_VISIBLE != 0
    }

    unsafe fn is_header_button(&self) -> bool {
        let button = self.item(SENDER);
        let mut name = [0u16; 16];
        let len = GetClassNameW(button, name.as_mut_ptr(), name.len() as i32).max(0) as usize;
        String::from_utf16_lossy(&name[..len]).eq_ignore_ascii_case("button")
            && GetWindowLongPtrW(button, -16) as u32 & WS_TABSTOP != 0
            && GetWindowLongPtrW(self.item(SUBJECT), -16) as u32 & WS_TABSTOP == 0
    }

    unsafe fn text(&self, id: i32) -> String {
        control_text(self.item(id)).expect("invalid synthetic control text")
    }

    // Production bodies can finish before or after this method is called. Dispatch
    // only this window's worker posts; wait on the OS queue rather than sleeping.
    unsafe fn await_body(&self, text: &str) {
        self.await_reader(|| self.text(READER).contains(text));
    }

    unsafe fn await_reader(&self, ready: impl Fn() -> bool) {
        let deadline = Instant::now() + Duration::from_secs(8);
        loop {
            let mut msg = Msg::default();
            while PeekMessageW(&mut msg, self.hwnd, body::READY, body::READY, 1) != 0 {
                DispatchMessageW(&msg);
            }
            if ready() {
                return;
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            assert!(
                !remaining.is_zero(),
                "Windows reader never published the expected selection"
            );
            let wait = MsgWaitForMultipleObjects(
                0,
                ptr::null(),
                0,
                remaining.as_millis().max(1) as u32,
                0x0008,
            ); // QS_POSTMESSAGE
            assert_ne!(wait, u32::MAX, "{}", last_error("wait for reader message"));
        }
    }

    unsafe fn take_post(&self, kind: u32) -> Msg {
        let mut msg = Msg::default();
        let deadline = Instant::now() + Duration::from_secs(8);
        while PeekMessageW(&mut msg, self.hwnd, kind, kind, 1) == 0 {
            let left = deadline.saturating_duration_since(Instant::now());
            assert!(!left.is_zero(), "Mail window did not receive message {kind}");
            let wait = MsgWaitForMultipleObjects(0, ptr::null(), 0, left.as_millis().max(1) as u32, 0x0008);
            assert_ne!(wait, u32::MAX);
        }
        msg
    }

    unsafe fn finish_source(&self) -> Option<String> {
        let completed = super::source::COMPLETED;
        let msg = self.take_post(completed);
        let mut view = self.slot.view.borrow_mut();
        let view = view.as_mut().unwrap();
        assert_eq!(view.message(completed, msg.w_param, msg.l_param, self.slot.palette.get()), Some(0));
        view.take_error() // Inspect the error before the native modal opens.
    }

    unsafe fn take_open(&self) -> Msg {
        let mut msg = Msg::default();
        assert_ne!(
            PeekMessageW(&mut msg, self.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1),
            0,
            "real list control did not request activation"
        );
        msg
    }

    unsafe fn consume_open(&self) {
        let mut msg = self.take_open();
        DispatchMessageW(&msg);
        assert_eq!(
            PeekMessageW(&mut msg, self.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1),
            0,
            "one interaction requested multiple opens"
        );
    }
}

#[test]
fn native_inline_png_waits_for_paint_and_rejects_changed_selection_or_revision() {
    use ::windows::{core::Interface, Win32::UI::Controls::RichEdit::{IRichEditOle, EM_GETOLEINTERFACE}};
    unsafe fn objects(hwnd: Hwnd) -> i32 {
        let mut raw = ptr::null_mut();
        SendMessageW(hwnd, EM_GETOLEINTERFACE, 0, (&raw mut raw) as isize);
        assert!(!raw.is_null());
        IRichEditOle::from_raw(raw).GetObjectCount()
    }

    #[derive(PartialEq, Eq)]
    enum BeforeDelivery { None, Selection, Revision }

    let _ole = super::reader::images::Apartment::start().expect("Test requires a Windows STA");
    for before in [BeforeDelivery::None, BeforeDelivery::Selection, BeforeDelivery::Revision] {
        let fixture = Fixture::new();
        fixture.populate_inline_png();
        unsafe {
            let w = Window::new(App::open(&fixture.path()));
            let width = (2200 * GetDpiForWindow(w.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            ShowWindow(w.hwnd, SW_SHOW);
            let feed = w.item(FEED);
            SetFocus(feed);
            SendMessageW(feed, LB_SETCURSEL, 0, 0);
            SendMessageW(feed, WM_KEYDOWN, 13, 1);
            w.consume_open();

            // Dispatch the two wakes separately: the worker cannot publish
            // pictures until the original RichEdit body has actually painted.
            let text = w.take_post(body::READY);
            DispatchMessageW(&text);
            let reader = w.item(READER);
            assert!(w.text(READER).contains("Badge"));
            assert_eq!(objects(reader), 0);
            let images = w.take_post(body::READY);
            match before {
                BeforeDelivery::None => {}
                BeforeDelivery::Selection => { SendMessageW(reader, 0xb1, 0, 2); }
                BeforeDelivery::Revision => fixture.exec(c"UPDATE messages SET subject='Changed' WHERE id=10"),
            }
            DispatchMessageW(&images);
            assert_eq!(reader, w.item(READER));
            assert_ne!(GetWindowLongPtrW(reader, -16) as u32 & ES_READONLY, 0);
            assert_eq!(objects(reader), if before == BeforeDelivery::None { 2 } else { 0 });
            assert!(w.text(READER).contains("Repeat"));
            if before == BeforeDelivery::Selection {
                assert_eq!(SendMessageW(reader, 0xb0, 0, 0), 2 << 16);
            }
        }
    }
}

#[test]
fn selected_empty_body_is_a_success_and_load_failures_stay_in_the_reader() {
    let fixture = Fixture::new();
    unsafe {
        let window = Window::new(fixture.selected_body_states());
        let width = (1400 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        assert_ne!(SetWindowPos(window.hwnd, 0, 0, 0, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        let feed = window.item(FEED);
        let reply = super::view::REPLY.into();
        let open = |index| {
            SendMessageW(feed, LB_SETCURSEL, index, 0);
            SendMessageW(feed, WM_KEYDOWN, 13, 1);
            window.consume_open();
        };
        open(0);
        window.await_body("Fixture body.");
        open(1);
        assert!(window.text(READER).is_empty() && !window.visible(reply));
        // Reply becomes available only after the successful zero-byte read is dispatched.
        window.await_reader(|| window.visible(reply));
        assert!(window.text(READER).is_empty() && window.text(STATUS).is_empty());
        open(2);
        assert!(window.text(READER).is_empty() && !window.visible(reply));
        let failure = "No readable message body";
        window.await_body(failure);
        assert_eq!(window.text(READER), failure);
        assert!(window.text(STATUS).is_empty() && window.text(NOTICE).is_empty());
        assert!(!window.visible(reply));
        let key = || window.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        let prior = key();
        let sort = crate::store::InboxSort::default().with_order(crate::store::DateOrder::EarliestFirst);
        window.slot.view.borrow_mut().as_mut().unwrap().change_sort(sort, |_,_| Ok(()));
        let next = key();
        assert_eq!((next.folder,next.id), (prior.folder,prior.id));
        assert_ne!(next.generation, prior.generation);
        assert!(window.text(NOTICE).is_empty() && !window.visible(NOTICE));
        // The old error isn't attributed to the new visit. Its own body load
        // independently publishes its own error, not a sort success.
        window.await_body(failure);
        assert!(window.text(NOTICE).is_empty());
    }
}

unsafe fn refuse_next_feed_row(feed: Hwnd) {
    type Sub = unsafe extern "system" fn(Hwnd,u32,usize,isize,usize,usize)->isize;
    #[link(name = "comctl32")]
    unsafe extern "system" {
        fn SetWindowSubclass(h:Hwnd, proc:Sub, id:usize, data:usize)->i32;
        fn RemoveWindowSubclass(h:Hwnd, proc:Sub, id:usize)->i32;
        fn DefSubclassProc(h:Hwnd,m:u32,w:usize,l:isize)->isize;
    }
    unsafe extern "system" fn refuse(h:Hwnd,m:u32,w:usize,l:isize,id:usize,_:usize)->isize {
        if m == LB_ADDSTRING { RemoveWindowSubclass(h,refuse,id); return -2; }
        DefSubclassProc(h,m,w,l)
    }
    assert_ne!(SetWindowSubclass(feed,refuse,1,0),0);
}

unsafe fn menu_leaf(root:Hwnd, id:u16) -> (isize,usize) {
    (0..2).map(|i| GetSubMenu(GetMenu(root),i)).find_map(|menu|
        (0..GetMenuItemCount(menu)).find(|&pos| GetMenuItemID(menu,pos) == u32::from(id))
            .map(|pos| (menu,pos as usize))).expect("missing Mail or Settings command")
}

#[test]
fn imap_setup_requires_a_live_welcome_offer_and_never_dispatches_a_refresh() {
    use super::{source::{Pick, Choice}, view::ADD_IMAP};
    let f = Fixture::new();
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let button = w.item(i32::from(ADD_IMAP));
        let offer = || {
            let mut borrowed = w.slot.view.borrow_mut();
            let view = borrowed.as_mut().unwrap();
            view.message(WM_COMMAND, ADD_IMAP.into(), button, w.slot.palette.get());
            match view.take_modal() {
                Some(super::Modal::Pick(p @ Pick::Imap { .. })) => Some(p),
                _ => None,
            }
        };
        let request = offer().unwrap();
        assert!(w.slot.select_source(w.hwnd, request, |_| Ok(Choice::Imap(None))).is_none());
        assert!(!f.path().exists());
        let setup = crate::sync::ImapSetup::parse("mail.example.invalid", "993", "Example", "INBOX").unwrap();
        assert!(w.slot.select_source(w.hwnd, offer().unwrap(), |_| Ok(Choice::Imap(Some(crate::store::login::Entry::Preauth(setup))))).is_none());
        assert!(f.path().exists() && offer().is_none());
        assert!(w.slot.select_source(w.hwnd, request, |_| panic!("retired setup")).is_none());
    }
}

#[test]
fn active_account_settings_switch_is_read_only_and_retires_only_the_committed_source() {
    use super::{locale, prefs, source::Pick, view::{NEW_DRAFT, RETRY, SWITCH_ACCOUNT, SORT_SUBJECT, SUBJECT_ALPHA, SUBJECT_REVERSE}};
    let a = Fixture::new();
    let b = Fixture::new();
    a.populate(); b.populate();
    a.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES (12,1,'A browse',0,0,1000)");
    b.exec(c"UPDATE messages SET subject='B same id' WHERE id=10;
        UPDATE message_parts SET data=CAST('Other account body.' AS BLOB) WHERE id=20;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(12,1,'Z oldest',0,0,1000)");
    let alias = a.path().with_file_name("alias.db");
    std::fs::hard_link(a.path(), &alias).unwrap();
    let invalid = a.path().with_file_name("not-an-account");
    std::fs::write(&invalid,b"unchanged").unwrap();
    let ka = crate::profile_path::inbox_order_pref_key(&a.path()).unwrap();
    let kb = crate::profile_path::inbox_order_pref_key(&b.path()).unwrap();
    let sort_b = crate::store::InboxSort::default().with_order(crate::store::DateOrder::EarliestFirst);
    prefs::save_inbox_sort(&kb,sort_b).unwrap();
    unsafe {
        let app = App::open(&a.path());
        let has_subject = app.sort_field_available(crate::store::SortField::Subject);
        let w = Window::new(app);
        w.show_offscreen();
        let (root,feed,body) = (w.hwnd,w.item(FEED),w.item(READER));
        let dpi = GetDpiForWindow(root).max(96) as i32;
        SetWindowPos(root,0,-30000,-30000,2200*dpi/96,480*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
        let modal = |id:u16,l| {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            if l == 0 {
                let (menu,pos) = menu_leaf(root,id);
                view.message(0x126,pos,menu,w.slot.palette.get());
            } else { view.message(WM_COMMAND,id.into(),l,w.slot.palette.get()); }
            view.take_modal()
        };
        let offer = || match modal(SWITCH_ACCOUNT,0) {
            Some(super::Modal::Pick(p @ Pick::SwitchAccount {..})) => Some(p), _ => None,
        };
        let visit = || w.slot.view.borrow().as_ref().unwrap().header_key();
        let open = |idx| {
            SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,idx,0); SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
        };
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(locale::Catalogs::resolve(&["he"]));
        let sort_menu = |window| {
            let settings = GetSubMenu(GetMenu(window),1);
            (0..GetMenuItemCount(settings)).map(|i| GetSubMenu(settings,i))
                .find(|&h| h != 0 && [super::view::ORDER_LATEST,SUBJECT_ALPHA].into_iter()
                    .any(|id| GetMenuState(h,id.into(),0) != u32::MAX)).unwrap()
        };
        let position = |h,id:u16| (0..GetMenuItemCount(h)).find(|&p| GetMenuItemID(h,p)==u32::from(id)).unwrap() as usize;
        let former_sort = sort_menu(root);
        assert_eq!(GetMenuState(former_sort,SORT_SUBJECT.into(),0) != u32::MAX,has_subject);
        let former_subject = has_subject.then(|| position(former_sort,SORT_SUBJECT));
        let settings = GetSubMenu(GetMenu(root),1);
        let mut text = [0;128];
        let n = GetMenuStringW(settings,SWITCH_ACCOUNT.into(),text.as_mut_ptr(),128,0);
        let label = crate::catalog::StockLabel::ChooseAccount.label(&["he"]);
        assert!(n>0); assert_eq!(String::from_utf16(&text[..n as usize]).unwrap(),locale::mnemonic(label,'o'));
        assert!(modal(OPEN_ACCOUNT as u16,w.item(OPEN_ACCOUNT)).is_none()); // not the first-use button
        open(0);
        let mut old_wake = w.take_post(body::READY);
        DispatchMessageW(&mut old_wake);
        assert!(w.text(READER).contains("Fixture body."));
        SetFocus(body); SendMessageW(feed,LB_SETCURSEL,1,0); // separately browsed A row
        let old = visit().unwrap();
        let a_rows = feed_subjects(&w);
        let unchanged = || {
            assert_eq!(visit(),Some(old));
            assert_eq!(feed_subjects(&w),a_rows);
            assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),1);
            assert_eq!(GetFocus(),body);
            assert!(w.text(READER).contains("Fixture body."));
        };
        EnableWindow(root,0); assert!(offer().is_none()); EnableWindow(root,1); SetFocus(body);
        let request = offer().unwrap();
        assert!(matches!(request,Pick::SwitchAccount {title,..} if title==label)); // native picker title, not mnemonic
        assert!(w.slot.pick_source(root,request,|owner| {
            SendMessageW(owner,WM_COMMAND,NEW_DRAFT.into(),0);
            assert!(w.slot.pick_source(owner,request,|_| panic!("nested source chooser")).is_none());
            Ok(None)
        }).is_none()); unchanged();
        for path in [a.path(),alias.clone()] {
            assert!(w.slot.pick_source(root,request,|_| Ok(Some(path))).is_none()); unchanged();
        }
        assert_eq!(w.slot.pick_source(root,request,|_| Ok(Some(invalid.clone()))).as_deref(),Some(crate::store::NOT_LOCAL_ACCOUNT));
        assert_eq!(std::fs::read(&invalid).unwrap().as_slice(), b"unchanged"); unchanged();

        // Inject one real LISTBOX refusal. The following old-page restore is not intercepted.
        refuse_next_feed_row(feed);
        assert_eq!(w.slot.pick_source(root,request,|_| Ok(Some(b.path()))).as_deref(),Some("Unable to display all messages."));
        unchanged();
        let old_epoch = GetWindowLongPtrW(feed,GWLP_USERDATA);
        w.slot.view.borrow_mut().as_mut().unwrap().present_worker_state(Some(&super::service::State {
            enabled:true,running:false,failed:true,more:false }));
        assert!(w.slot.pick_source(root,request,|_| Ok(Some(b.path()))).is_none());
        assert!(visit().is_none() && !w.visible(OPEN_ACCOUNT));
        assert_eq!(GetFocus(),feed);
        assert_eq!(feed_subjects(&w),["Z oldest","B same id"]);
        assert_eq!(prefs::inbox_sort(&ka).unwrap(),crate::store::InboxSort::default());
        assert_eq!(prefs::inbox_sort(&kb).unwrap(),sort_b);
        assert!(w.slot.pick_source(root,request,|_| panic!("retired A request")).is_none());
        SendMessageW(root,feed::ACTIVATE,0,old_epoch);
        assert!(visit().is_none());
        assert!(!w.slot.view.borrow_mut().as_mut().unwrap().take_worker_action(RETRY));
        assert!(matches!(modal(NEW_DRAFT,0), Some(super::Modal::Compose(profile,None)) if profile.path==b.path()));
        open(1);
        let mut new_wake = w.take_post(body::READY);
        assert_ne!(old_wake.w_param,new_wake.w_param);
        SendMessageW(root,body::READY,old_wake.w_param,0); // cannot even consume B's ready result
        assert!(!w.text(READER).contains("Other account body."));
        DispatchMessageW(&mut new_wake);
        assert!(w.text(READER).contains("Other account body."));
        assert_eq!(visit().unwrap().id,old.id);
        // Only B's current native (popup, position) may change its saved sort.
        let sort_h = sort_menu(root);
        assert_ne!(sort_h,former_sort);
        if let Some(pos) = former_subject { SendMessageW(root,0x126,pos,former_sort); }
        SendMessageW(root,WM_COMMAND,SORT_SUBJECT.into(),0);
        assert_eq!(prefs::inbox_sort(&kb).unwrap(),sort_b);
        assert_eq!(GetMenuState(sort_h,SORT_SUBJECT.into(),0) != u32::MAX,has_subject);
        let alpha = sort_b.choose(crate::store::SortField::Subject);
        let reverse = alpha.with_order(crate::store::DateOrder::EarliestFirst);
        if has_subject {
            SetFocus(feed);
            SendMessageW(feed,LB_SETCURSEL,0,0); // separately browse id 12, keep reader id 10
            SendMessageW(root,0x126,position(sort_h,SORT_SUBJECT),sort_h);
            assert_eq!(feed_subjects(&w),["B same id","Z oldest"]);
            assert_eq!(GetFocus(),feed); assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),1);
            assert_eq!(visit().unwrap().id,10);
            assert_eq!(prefs::inbox_sort(&kb).unwrap(),alpha);
            let h = sort_menu(root);
            assert_ne!(h,sort_h); // stale Date direction position must not become a Subject direction
            for (id,label,key) in [(SUBJECT_ALPHA,crate::catalog::StockLabel::SortSubjectAlpha, 'p'),
                (SUBJECT_REVERSE,crate::catalog::StockLabel::SortSubjectReverseAlpha, 'v')] {
                let mut text = [0u16;128];
                let n = GetMenuStringW(h,id.into(),text.as_mut_ptr(),128,0);
                assert!(n > 0);
                assert_eq!(String::from_utf16(&text[..n as usize]).unwrap(),locale::mnemonic(label.label(&["he"]),key));
            }
            assert_ne!(GetMenuState(h,SUBJECT_ALPHA.into(),0) & 8,0);
            SendMessageW(root,0x126,position(h,SUBJECT_REVERSE),sort_h);
            assert_eq!(prefs::inbox_sort(&kb).unwrap(),alpha);
            let context = ImmAssociateContext(feed,0);
            assert!(super::dispatch_feed_key(&w.slot,&Msg { hwnd:feed,message:0x102,w_param:b'i' as usize,l_param:1,..Default::default() }));
            ImmAssociateContext(feed,context);
            assert_eq!(prefs::inbox_sort(&kb).unwrap(),reverse);
            assert_eq!(sort_menu(root),h); // check changes, but positions do not
            assert_ne!(GetMenuState(h,SUBJECT_REVERSE.into(),0) & 8,0);
            assert_eq!(feed_subjects(&w),["Z oldest","B same id"]);
            assert_eq!(GetFocus(),feed); assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),0);
            assert_eq!(visit().unwrap().id,10); w.await_body("Other account body.");
        }
        assert_eq!(prefs::inbox_sort(&ka).unwrap(),crate::store::InboxSort::default());
        let from_b = offer().unwrap();
        assert!(w.slot.pick_source(root,from_b,|_| {
            // Simulate a newer *published* local revision arriving during the
            // nested picker. A callback owned by the old visit cannot switch it.
            let mut slot = w.slot.view.borrow_mut();
            let (menu,pos) = menu_leaf(root,REFRESH as u16);
            slot.as_mut().unwrap().message(0x126,pos,menu,w.slot.palette.get());
            Ok(Some(a.path()))
        }).is_none());
        assert_eq!(feed_subjects(&w),["Z oldest","B same id"]);
        assert_eq!(visit().unwrap().id,old.id);
        assert!(w.slot.pick_source(root,offer().unwrap(),|_| Ok(Some(a.path()))).is_none());
        assert_eq!(feed_subjects(&w),a_rows);
        assert!(w.slot.pick_source(root,request,|_| panic!("A -> B -> A reused an old offer")).is_none());
        let fresh = offer().unwrap();
        w.slot.view.borrow_mut().as_mut().unwrap().reserve_source_for_fixture(); // existing Job slot only
        let state = GetMenuState(GetSubMenu(GetMenu(root),1),SWITCH_ACCOUNT.into(),0);
        assert!(state != u32::MAX && state & 3 != 0);
        assert!(offer().is_none() && w.slot.pick_source(root,fresh,|_| panic!("source operation already in progress")).is_none());
        // Equal folded subjects use B's remembered Date (earliest first),
        // then descending ID on a date tie. Reopen from the persisted DWORD.
        b.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES
            (15,1,'b SAME id',0,0,1001),(16,1,'B Same ID',0,0,1001),(17,1,'A later group',0,0,500);");
        if !has_subject {
            // An account can retain Subject from a more capable Windows host.
            prefs::save_inbox_sort(&kb,reverse).unwrap();
        }
        let restored = Window::new(App::open(&b.path()));
        let h = sort_menu(restored.hwnd);
        assert_eq!(GetMenuState(h,SORT_SUBJECT.into(),0) != u32::MAX,has_subject);
        if has_subject {
            assert_eq!(feed_subjects(&restored),["Z oldest","B Same ID","b SAME id","B same id","A later group"]);
            assert_ne!(GetMenuState(h,SUBJECT_REVERSE.into(),0) & 8,0);
        } else {
            assert_eq!(feed_subjects(&restored),["A later group","Z oldest","B Same ID","b SAME id","B same id"]);
            assert_ne!(GetMenuState(h,super::view::ORDER_EARLIEST.into(),0) & 8,0);
        }
        assert_eq!(prefs::inbox_sort(&kb).unwrap(),reverse); // restore/fallback is never a write
    }
}

#[test]
fn welcome_reload_withdraws_old_commands_if_the_new_native_child_cannot_be_created() {
    thread_local! { static REJECT: Cell<Hwnd> = const { Cell::new(0) }; }
    #[link(name="user32")]
    unsafe extern "system" {
        fn SetWindowsHookExW(kind:i32, hook:unsafe extern "system" fn(i32,usize,isize)->isize, module:isize, thread:u32)->isize;
        fn CallNextHookEx(hook:isize, code:i32, wp:usize, lp:isize)->isize;
        fn UnhookWindowsHookEx(hook:isize)->i32;
    }
    #[link(name="kernel32")]
    unsafe extern "system" { fn GetCurrentThreadId()->u32; }
    unsafe extern "system" fn reject_button(code:i32,wp:usize,lp:isize)->isize {
        if code == 3 && lp != 0 { // HCBT_CREATEWND: CBT_CREATEWNDW begins with LPCREATESTRUCTW
            let create = &**(lp as *const *const CreateStruct);
            if create.menu == CHOOSE as isize && create.parent != 0 && REJECT.get() == create.parent { return 1; }
        }
        CallNextHookEx(0,code,wp,lp)
    }
    let profile = Fixture::new();
    let path = profile.path();
    let source = path.with_file_name("Pending first scan");
    unsafe {
        let w = Window::new(App::open(&path));
        w.show_offscreen();
        let root = w.hwnd;
        let old = w.item(CHOOSE);
        let (mail,pos) = menu_leaf(root,CHOOSE as u16);
        for dir in ["new","cur","tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
        std::fs::write(source.join("new/not-requested"),crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        crate::sync::configure_maildir(&path,&source).unwrap();
        let before = std::fs::read(&path).unwrap();
        REJECT.set(root);
        let hook = SetWindowsHookExW(5,reject_button,0,GetCurrentThreadId());
        assert_ne!(hook,0);
        let mut slot = w.slot.view.borrow_mut();
        let view = slot.as_mut().unwrap();
        view.reload_published_profile(); // normal completion publication, without starting a job
        REJECT.set(0);
        assert_ne!(UnhookWindowsHookEx(hook),0);
        assert!(view.take_error().unwrap().starts_with("Create Mail control:"));
        assert_eq!(old,w.item(CHOOSE));
        assert!(w.visible(CHOOSE) && GetWindowLongPtrW(old,-16) as u32 & 0x0800_0000 != 0);
        assert!(!w.mail_enabled(CHOOSE as u32) && !w.mail_enabled(REFRESH as u32));
        for (m,wp,lp) in [(0x126,pos,mail),(WM_COMMAND,CHOOSE as usize,old),(WM_COMMAND,REFRESH,0),(0x117,mail as usize,0)] {
            assert!(view.menu_input(m,wp,lp).is_none());
        }
        assert!(view.retry_from(old).is_none());
        view.message(0x212,0,0,w.slot.palette.get()); // natural menu exit can publish, never activate
        assert!(view.take_error().is_none());
        let fresh = w.item(CHOOSE);
        assert_ne!(fresh,old);
        assert_ne!(mail,GetSubMenu(GetMenu(root),0));
        assert!(view.menu_input(0x126,pos,mail).is_none() && view.retry_from(old).is_none());
        assert_eq!(view.retry_from(fresh).unwrap().source,source.canonicalize().unwrap());
        assert!(w.mail_enabled(REFRESH as u32));
        assert_eq!(before,std::fs::read(&path).unwrap());
        assert!(App::open(&path).maildir_first_scan_pending());
    }
}

#[test]
fn welcome_and_settings_open_pending_maildir_caches_without_reusing_another_accounts_retry() {
    use super::{source::Pick,view::{RETRY,SERVICE,SWITCH_ACCOUNT}};
    let missing = Fixture::new();
    let physical = Fixture::new();
    physical.populate();
    let mirrors = [Fixture::new(),Fixture::new()];
    let mut sources = Vec::new();
    let mut bytes = Vec::new();
    for f in &mirrors {
        let source = f.path().with_file_name("Existing Maildir");
        for name in ["cur","new","tmp"] { std::fs::create_dir_all(source.join(name)).unwrap(); }
        std::fs::write(source.join("new/not-requested"),crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        crate::sync::configure_maildir(&f.path(),&source).unwrap(); // register only; never run the writer
        sources.push(source.canonicalize().unwrap());
        bytes.push(std::fs::read(f.path()).unwrap());
    }
    // An existing mirror stays readable while its registered mailbox is offline.
    let offline = sources[1].with_file_name("temporarily offline");
    std::fs::rename(&sources[1],&offline).unwrap();
    unsafe {
        let w = Window::new(App::open(&missing.path()));
        w.show_offscreen();
        let root = w.hwnd;
        let switch = |path| {
            let (menu,pos) = menu_leaf(root,SWITCH_ACCOUNT);
            let request = {
                let mut slot = w.slot.view.borrow_mut();
                let view = slot.as_mut().unwrap();
                view.message(0x126,pos,menu,w.slot.palette.get());
                let Some(super::Modal::Pick(p @ Pick::SwitchAccount {..})) = view.take_modal() else { panic!("no account choice"); };
                p
            };
            assert!(w.slot.pick_source(root,request,|_| Ok(Some(path))).is_none());
        };
        let mail = || GetSubMenu(GetMenu(root),0);
        let settings = || GetSubMenu(GetMenu(root),1);
        let legacy_mail = mail();
        let first = {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.message(WM_COMMAND,OPEN_ACCOUNT as usize,w.item(OPEN_ACCOUNT),w.slot.palette.get());
            let Some(super::Modal::Pick(p @ Pick::ExistingAccount {..})) = view.take_modal() else { panic!("no welcome choice"); };
            p
        };
        assert!(w.slot.pick_source(root,first,|_| Ok(Some(mirrors[0].path()))).is_none());
        assert!(!missing.path().exists()); // welcome consumed the registered cache, not its mailbox or a new profile
        let (former_mail,former_settings) = (mail(),settings());
        assert!((0..GetMenuItemCount(former_settings)).map(|i|GetSubMenu(former_settings,i))
            .filter(|&h|h!=0).all(|h|[super::view::SORT_SUBJECT,super::view::SORT_ATTACHMENT].into_iter()
                .all(|id|GetMenuState(h,id.into(),0)==u32::MAX)));
        let retry_a = w.item(CHOOSE);
        assert!(w.visible(CHOOSE) && GetFocus()==retry_a && !w.visible(OPEN_ACCOUNT));
        assert_eq!(w.text(CHOOSE),super::locale::Catalogs::current().pane(smallthingz_native_ui::mail::pane_labels::PaneLabel::Retry));
        let old_pos = menu_leaf(root,REFRESH as u16).1;
        let former_service = menu_leaf(root,SERVICE).1;
        {
            let v = w.slot.view.borrow();
            assert_eq!(v.as_ref().unwrap().retry_from(retry_a).unwrap().source,sources[0]);
        }
        switch(mirrors[1].path());
        let retry_b = w.item(CHOOSE);
        assert_ne!(retry_a,retry_b);
        assert_ne!(former_mail,mail()); assert_ne!(former_settings,settings());
        assert_eq!(GetFocus(),retry_b);
        {
            // Test native admission before the worker/service branches. No producer
            // is launched, including while checking a genuine enabled Refresh / Retry.
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            assert!(view.retry_from(retry_a).is_none());
            assert_eq!(view.retry_from(retry_b).unwrap().source,sources[1]);
            for (msg,wp,lp) in [(WM_COMMAND,REFRESH,0),(0x126,old_pos,former_mail),
                (0x126,former_service,former_settings),(WM_COMMAND,usize::from(RETRY),0),
                (0x117,former_settings as usize,0),(0x117,legacy_mail as usize,0)] {
                assert!(view.menu_input(msg,wp,lp).is_none());
            }
            let (live,pos) = menu_leaf(root,REFRESH as u16);
            assert_eq!(view.menu_input(0x126,pos,live),Some((WM_COMMAND,REFRESH,0)));
            assert_eq!(view.menu_input(0x117,mail() as usize,0),Some((0x117,mail() as usize,0)));
            assert_eq!(view.menu_input(0x117,settings() as usize,0),Some((0x117,settings() as usize,0)));
            assert!(!view.take_worker_action(RETRY));
        }
        let (live, pos) = menu_leaf(root, REFRESH as u16);
        EnableWindow(root, 0);
        {
            let slot = w.slot.view.borrow();
            let view = slot.as_ref().unwrap();
            assert!(view.menu_input(0x126, pos, live).is_none());
            assert!(view.menu_input(0x117, settings() as usize, 0).is_none());
            assert_eq!(view.menu_input(WM_SIZE, 0, 0), Some((WM_SIZE, 0, 0)));
        }
        EnableWindow(root, 1);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().menu_input(0x126, pos, live), Some((WM_COMMAND, REFRESH, 0)));
        switch(physical.path());
        assert!(!w.visible(CHOOSE) && w.visible(FEED));
        assert_eq!(GetFocus(),w.item(FEED)); assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert!(w.slot.view.borrow().as_ref().unwrap().retry_from(retry_b).is_none());
        for (i,f) in mirrors.iter().enumerate() {
            let app = App::open(&f.path());
            assert!(app.maildir_first_scan_pending() && app.messages.is_empty());
            assert_eq!(crate::sync::source_path(&f.path()).unwrap().as_ref(),Some(&sources[i]));
            assert_eq!(std::fs::read(f.path()).unwrap(),bytes[i]);
            let on_disk = if i == 1 { &offline } else { &sources[i] };
            assert_eq!(std::fs::read(on_disk.join("new/not-requested")).unwrap().as_slice(),crate::tests::LINKED_MAILDIR_MESSAGE);
            if i == 1 { assert!(!sources[i].exists()); }
        }
    }
}

#[test]
fn welcome_and_settings_commit_only_the_current_imap_cache_and_retire_the_old_reader() {
    use super::{source::Pick, view::{SERVICE,SWITCH_ACCOUNT}};
    let welcome = Fixture::new();
    let physical = Fixture::new();
    physical.populate();
    let cache = Fixture::new();
    // Only setup creates the registration. Never open a transport, start a Check mail
    // job, or configure a provider from the picker; all reader bytes are local.
    crate::sync::configure_imap(&cache.path(),"example.invalid",993,"fixture","INBOX").unwrap();
    cache.exec(c"UPDATE remote SET active=1,epoch=2,through_uid=1;
        WITH header(h) AS (VALUES('Content-Type: text/plain; charset=utf-8'||char(13,10,13,10))),
            payload(id,epoch,subject,body) AS (VALUES(11,1,'Old cached epoch','Old cache body.'),
                                                (10,2,'Current cached epoch','Current cache body.'))
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,text_start)
        SELECT id,epoch,1,4,subject,CAST(h||body AS BLOB),1,0,length(h)+1 FROM payload CROSS JOIN header;
        INSERT INTO imap_dates(id,date_ms) VALUES(11,NULL),(10,NULL);");
    type Sub = unsafe extern "system" fn(Hwnd,u32,usize,isize,usize,usize)->isize;
    #[link(name="comctl32")]
    unsafe extern "system" {
        fn SetWindowSubclass(h:Hwnd,proc:Sub,id:usize,data:usize)->i32;
        fn RemoveWindowSubclass(h:Hwnd,proc:Sub,id:usize)->i32;
        fn DefSubclassProc(h:Hwnd,m:u32,w:usize,l:isize)->isize;
    }
    unsafe extern "system" fn change_target(h:Hwnd,m:u32,w:usize,l:isize,id:usize,data:usize)->isize {
        if m == LB_ADDSTRING {
            RemoveWindowSubclass(h,change_target,id);
            // Stack-owned input outlives this synchronous picker call. Don't let a
            // failing fixture assertion unwind through a Win32 callback.
            let (fixture,change,applied) = &*(data as *const (&Fixture,&std::ffi::CStr,Cell<bool>));
            applied.set(std::panic::catch_unwind(|| fixture.exec(change)).is_ok());
        }
        DefSubclassProc(h,m,w,l)
    }
    unsafe {
        let w = Window::new(App::open(&welcome.path()));
        w.show_offscreen();
        let root = w.hwnd;
        let feed = w.item(FEED);
        let dpi = GetDpiForWindow(root).max(96) as i32;
        SetWindowPos(root,0,-30000,-30000,1800*dpi/96,520*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
        let pick = |first:bool| {
            let mut slot = w.slot.view.borrow_mut();
            let v = slot.as_mut().unwrap();
            if first { v.message(WM_COMMAND,OPEN_ACCOUNT as usize,w.item(OPEN_ACCOUNT),w.slot.palette.get()); }
            else {
                let (menu,pos) = menu_leaf(root,SWITCH_ACCOUNT);
                v.message(0x126,pos,menu,w.slot.palette.get());
            }
            let Some(super::Modal::Pick(p)) = v.take_modal() else { panic!("no account picker"); };
            assert!(matches!((first,p),(true,Pick::ExistingAccount {..}) | (false,Pick::SwitchAccount {..})));
            p
        };
        let visit = || w.slot.view.borrow().as_ref().unwrap().header_key();
        let open = || {
            SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,0,0);
            SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.take_post(body::READY)
        };
        let changed_during_native_bind = |request: Pick, change: &std::ffi::CStr| {
            let race = (&cache,change,Cell::new(false));
            assert_ne!(SetWindowSubclass(feed,change_target,1,(&race as *const _) as usize),0);
            let refused = w.slot.pick_source(root,request,|owner| {
                if matches!(request,Pick::ExistingAccount { .. }) { SetFocus(owner); } // shell returned focus to owner
                Ok(Some(cache.path()))
            });
            RemoveWindowSubclass(feed,change_target,1); // harmless after one-shot removal
            assert!(race.2.get()); assert_eq!(refused.as_deref(),Some(crate::store::SOURCE_CHANGED));
        };
        let initial = pick(true);
        let file = w.item(OPEN_ACCOUNT);
        SetFocus(file);
        let status = w.text(STATUS);
        changed_during_native_bind(initial,c"UPDATE remote SET instance=CASE instance WHEN 0 THEN 1 ELSE 0 END");
        assert!(w.visible(OPEN_ACCOUNT) && w.visible(CHOOSE) && !w.visible(FEED));
        assert!(visit().is_none() && !welcome.path().exists());
        assert_eq!(w.text(STATUS),status); assert_eq!(GetFocus(),file);
        let before = std::fs::read(cache.path()).unwrap();
        assert!(w.slot.pick_source(root,pick(true),|_| Ok(Some(cache.path()))).is_none());
        assert_eq!(feed_subjects(&w),["Old cached epoch"]);
        assert!(!w.visible(OPEN_ACCOUNT) && !w.visible(CHOOSE) && GetFocus()==feed);
        assert!(w.slot.pick_source(root,initial,|_| panic!("retired welcome picker")).is_none());
        let mut first_wake = open(); DispatchMessageW(&mut first_wake);
        assert_eq!(visit().unwrap().id,11); assert!(w.text(READER).contains("Old cache body."));
        assert!(!welcome.path().exists()); assert_eq!(std::fs::read(cache.path()).unwrap(),before);
        assert!(w.slot.pick_source(root,pick(false),|_| Ok(Some(physical.path()))).is_none());
        let mut wake_a = open(); DispatchMessageW(&mut wake_a);
        let a = visit().unwrap();
        assert_eq!(a.id,10); assert!(w.text(READER).contains("Fixture body."));
        SetFocus(w.item(READER));
        let request = pick(false);
        let (old_settings,service_pos) = menu_leaf(root,SERVICE);
        changed_during_native_bind(request,c"UPDATE remote SET active=2");
        assert_eq!(visit(),Some(a)); assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert!(w.text(READER).contains("Fixture body.")); assert_eq!(GetFocus(),w.item(READER));
        let committed = std::fs::read(cache.path()).unwrap();
        assert!(w.slot.pick_source(root,pick(false),|_| Ok(Some(cache.path()))).is_none());
        assert_eq!(feed_subjects(&w),["Current cached epoch"]);
        assert!(visit().is_none() && !w.visible(CHOOSE) && !w.visible(OPEN_ACCOUNT));
        assert!(w.slot.pick_source(root,request,|_| panic!("retired account picker")).is_none());
        let mut wake_b = open();
        assert_ne!(wake_a.w_param,wake_b.w_param);
        SendMessageW(root,body::READY,wake_a.w_param,0);
        assert!(!w.text(READER).contains("Current cache body."));
        DispatchMessageW(&mut wake_b);
        assert_eq!(visit().unwrap().id,a.id); assert!(w.text(READER).contains("Current cache body."));
        {
            let mut slot = w.slot.view.borrow_mut();
            let v = slot.as_mut().unwrap();
            assert!(v.menu_input(0x126,service_pos,old_settings).is_none());
            assert!(v.menu_input(WM_COMMAND,REFRESH,0).is_none()); // stale bare command, not a manual Check mail
        }
        assert!(w.slot.pick_source(root,pick(false),|_| Ok(Some(physical.path()))).is_none());
        assert!(visit().is_none()); assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert_eq!(std::fs::read(cache.path()).unwrap(),committed);
    }
}

#[test]
fn same_row_ids_do_not_publish_another_account_body_or_reply() {
    let a = Fixture::new();
    let b = Fixture::new();
    for f in [&a, &b] {
        f.populate();
        f.exec(c"UPDATE folders SET visible=0 WHERE id=2;
            UPDATE message_parts SET header=CAST('From: Surveyor <surveyor@example.invalid>'||char(13,10) AS BLOB);");
    }
    b.exec(c"UPDATE message_parts SET data=CAST('Other account body.' AS BLOB),
        header=CAST('From: Surveyor <surveyor@example.invalid>'||char(13,10)||
        'To: private-b@example.invalid'||char(13,10) AS BLOB);");
    unsafe {
        for (foreign, presented, expected) in [(true, &a, crate::store::ACCOUNT_FILE_CHANGED), (false, &b, "Other account body.")] {
            let w = Window::new(App::open(&presented.path()));
            w.show_offscreen();
            if foreign {
                // The Windows SQLite VFS need not permit renaming a live DB. Bind
                // only the real worker's open path to B; A is still present and
                // held by the UI, just as after a replace/restore before delivery.
                w.slot.view.borrow_mut().as_mut().unwrap().bind_fixture_body_source(&b.path());
            }
            let feed = w.item(FEED);
            SendMessageW(feed, LB_SETCURSEL, 0, 0);
            SendMessageW(feed, WM_KEYDOWN, 13, 1);
            w.consume_open();
            w.await_body(expected); // actual worker and HWND READY dispatch
            assert_eq!(w.text(READER), expected);
            assert_eq!(w.visible(super::view::REPLY.into()), !foreign);
            let name = i32::from(super::view::RECIPIENT_NAMES);
            assert_eq!(w.visible(name), !foreign);
            assert_eq!(w.text(name).contains("private-b@example.invalid"), !foreign);
            assert!(w.text(STATUS).is_empty());
        }
    }
}

#[test]
fn explicit_refresh_repairs_the_open_maildir_notice_not_the_highlighted_row() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let source = profile.with_file_name("Maildir");
    for dir in ["new", "cur", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
    std::fs::write(source.join("new/report"), concat!(
        "From: Postmaster <postmaster@fixture.invalid>\r\nSubject: Delivery notice\r\n",
        "MIME-Version: 1.0\r\nContent-Type: multipart/report; report-type=delivery-status; boundary=r\r\n\r\n",
        "--r\r\nContent-Type: text/plain\r\n\r\nDelivery was delayed.\r\n",
        "--r\r\nContent-Type: message/delivery-status\r\n\r\nDiagnostic-Code: machine-only\r\n",
        "--r\r\nContent-Type: message/rfc822\r\n\r\nSubject: Returned original\r\n\r\noriginal-only\r\n--r--\r\n"
    )).unwrap();
    std::fs::write(source.join("new/other"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
    crate::sync::configure_maildir(&profile, &source).unwrap();
    crate::sync::run_pending(&profile).unwrap();
    // Model a previously indexed profile: unchanged source files, no bodies or remaining checkpoint.
    fixture.exec(c"DELETE FROM maildir_bodies; DELETE FROM maildir_repair");
    let app = App::open(&profile);
    assert_eq!(app.messages.len(), 2);
    let opened = app.messages.iter().position(|r| r.1 == "Delivery notice").unwrap();
    let cursor = 1 - opened;
    unsafe {
        let window = Window::new(app);
        let width = (2200 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, opened, 0);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        window.consume_open();
        let missing = "No supported offline message body is available.";
        window.await_body(missing);
        SendMessageW(feed, LB_SETCURSEL, cursor, 0);
        SetFocus(feed);
        SendMessageW(window.hwnd, WM_COMMAND, REFRESH, 0);
        assert_eq!(window.finish_source(), None);
        window.await_body("Delivery was delayed.");
        assert_eq!(window.text(SUBJECT), "Delivery notice");
        let body = window.text(READER);
        assert!(!body.contains("machine-only") && !body.contains("original-only"));
        assert_eq!(GetFocus(), feed);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), cursor as isize);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        window.consume_open();
        window.await_body(missing); // No unrelated body was repaired.
        assert_eq!(window.text(SUBJECT), "Tide table for Thursday");
    }
}

#[test]
fn compact_foreground_refresh_withdraws_a_changed_folder_epoch_without_reopening_the_same_row() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"PRAGMA journal_mode=WAL;
        ALTER TABLE messages ADD COLUMN uid TEXT;
        UPDATE messages SET uid='42' WHERE id=10;
        CREATE TABLE folder_extra_values(folder_id INTEGER NOT NULL,name TEXT NOT NULL,
            value_text TEXT,value_integer INTEGER,PRIMARY KEY(folder_id,name));
        INSERT INTO folder_extra_values(folder_id,name,value_integer) VALUES(1,'imapUidValidity',217)");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen(); // compact: the actual reader owns focus, the feed is hidden
        let (feed,body) = (w.item(FEED),w.item(READER));
        let visit = || w.slot.view.borrow().as_ref().unwrap().header_key();
        let open = || { SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body."); };
        SendMessageW(feed,LB_SETCURSEL,0,0);
        open();
        let old = visit().unwrap();
        assert_eq!((old.folder,old.id),(1,10));
        SetFocus(body); assert_eq!(GetFocus(),body);
        assert!(w.visible(READER) && !w.visible(FEED));
        let epoch = GetWindowLongPtrW(feed,GWLP_USERDATA);
        assert_ne!(epoch,0);
        // Only the folder's server generation changes. Same database, UID, row ID,
        // subject, body and LISTBOX selection; none authorize the previous reader.
        f.exec(c"UPDATE folder_extra_values SET value_integer=218 WHERE folder_id=1 AND name='imapUidValidity'");
        SendMessageW(w.hwnd,WM_COMMAND,REFRESH,0);
        assert!(visit().is_none() && w.visible(FEED) && !w.visible(READER) && !w.visible(BACK));
        assert!(!w.text(READER).contains("Fixture body."));
        assert_eq!(GetFocus(),feed); assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),0);
        assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert_ne!(GetWindowLongPtrW(feed,GWLP_USERDATA),epoch);
        SendMessageW(w.hwnd,feed::ACTIVATE,0,epoch); // queued pre-refresh acceptance is no longer valid
        assert!(visit().is_none() && w.visible(FEED));
        open(); // a genuine new Enter opens the new visit, not an automatic selection
        let new = visit().unwrap();
        assert_eq!((new.folder,new.id),(old.folder,old.id)); assert_ne!(new,old);
    }
}

#[test]
fn reply_quote_style_is_account_scoped_and_seeds_only_a_new_unsaved_reply() {
    use super::{prefs,source::Pick,view::{QUOTE_MENU,QUOTE_PREFIX,QUOTE_HEADER,REPLY,SWITCH_ACCOUNT}};
    use crate::{catalog::StockLabel,reply::QuoteStyle};
    let welcome = Fixture::new();
    let a = Fixture::new();
    let b = Fixture::new();
    a.populate(); b.populate();
    a.exec(c"ALTER TABLE messages ADD sender_list TEXT; ALTER TABLE messages ADD to_list TEXT;
        ALTER TABLE messages ADD cc_list TEXT;
        UPDATE messages SET sender_list='author@example.invalid',to_list='reader@example.invalid',cc_list=NULL WHERE id=10;
        UPDATE message_parts SET header=CAST('From: author@example.invalid'||char(13,10)||
            'Reply-To: writer@example.invalid'||char(13,10) AS BLOB) WHERE id=20");
    let key = |f:&Fixture| App::open(&f.path()).admitted_preference_name("reply-quote-style-").unwrap();
    let (ka,kb) = (key(&a),key(&b));
    unsafe {
        let w = Window::new(App::open(&welcome.path()));
        w.show_offscreen();
        let root = w.hwnd;
        let menu = |root| {
            let settings = GetSubMenu(GetMenu(root),1);
            (0..GetMenuItemCount(settings)).map(|i| GetSubMenu(settings,i))
                .find(|&h| h != 0 && GetMenuState(h,QUOTE_PREFIX.into(),0)!=u32::MAX)
        };
        let checked = |h,id:u16| { let state=GetMenuState(h,id.into(),0); state!=u32::MAX && state&8!=0 };
        assert!(menu(root).is_none()); // not a window/global preference at Welcome
        w.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(a.path()))).unwrap();
        let first = menu(root).unwrap();
        let present = |h:isize| {
            let mut slot = w.slot.view.borrow_mut();
            slot.as_mut().unwrap().message(0x117,h as usize,0,w.slot.palette.get());
        };
        assert!(checked(first,QUOTE_PREFIX) && !checked(first,QUOTE_HEADER));
        let labels = super::locale::Catalogs::resolve(&["fr"]);
        let shown = labels.quote_style.map(str::to_owned);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
        for (h,id,key,name) in [(GetSubMenu(GetMenu(root),1),QUOTE_MENU,'q',&shown[0]),
            (first,QUOTE_PREFIX,'p',&shown[1]),(first,QUOTE_HEADER,'h',&shown[2])] {
            let mut text=[0;128];
            let n=GetMenuStringW(h,id.into(),text.as_mut_ptr(),128,0);
            assert!(n>0); assert_eq!(String::from_utf16(&text[..n as usize]).unwrap(),super::locale::menu_caption(name,key));
        }
        let feed = w.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,0,0); SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body.");
        let seed = || {
            let mut slot = w.slot.view.borrow_mut();
            let v = slot.as_mut().unwrap();
            v.message(WM_COMMAND,usize::from(REPLY),w.item(REPLY.into()),w.slot.palette.get());
            let Some(super::Modal::Compose(profile,Some(seed))) = v.take_modal() else { panic!("missing native Reply"); };
            assert_eq!(profile.path,a.path()); assert_eq!(seed.fields().to,"writer@example.invalid");
            seed.fields().body.clone()
        };
        let visit = w.slot.view.borrow().as_ref().unwrap().header_key();
        let prefix = seed();
        assert!(prefix.ends_with("\n>Fixture body."));
        present(first);
        assert!(w.slot.view.borrow_mut().as_mut().unwrap().choose_quote_style(1,|_,_|Err("test save failed".into())).is_err());
        assert!(checked(first,QUOTE_PREFIX)); assert_eq!(prefs::quote_style(&ka).unwrap(),QuoteStyle::Prefix);
        present(first);
        prefs::save_quote_style(&ka,QuoteStyle::Header).unwrap(); // separate writer after the menu opened on Prefix
        assert!(w.slot.view.borrow_mut().as_mut().unwrap().choose_quote_style(0,|_,_|panic!("stale menu wrote")).is_err());
        assert!(checked(first,QUOTE_HEADER)); assert_eq!(prefs::quote_style(&ka).unwrap(),QuoteStyle::Header);
        present(first); SendMessageW(root,0x126,0,first);
        assert_eq!(prefs::quote_style(&ka).unwrap(),QuoteStyle::Prefix);
        present(first); SendMessageW(root,0x126,1,first);
        assert!(checked(first,QUOTE_HEADER)); assert_eq!(prefs::quote_style(&ka).unwrap(),QuoteStyle::Header);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(),visit);
        let header = seed();
        let langs = super::locale::preferred_ids();
        let ids = langs.iter().map(String::as_str).collect::<Vec<_>>();
        assert!(header.contains(StockLabel::QuoteSeparator.label(&ids)) && header.ends_with("\n\nFixture body."));
        assert!(header.contains("author@example.invalid") && header.contains("reader@example.invalid"));
        assert!(!header.contains("writer@example.invalid") && !header.contains("\n>Fixture body."));
        prefs::fixture_invalid_dword(&ka); // after Header was already bound
        assert_eq!(seed(),prefix);
        assert_eq!(w.slot.view.borrow_mut().as_mut().unwrap().take_error().as_deref(),Some("Unrecognized reply quoting style preference."));
        assert!(prefs::quote_style(&ka).is_err() && checked(first,QUOTE_PREFIX));
        present(first); SendMessageW(root,0x126,1,first); // explicit repair only
        assert_eq!(prefs::quote_style(&ka).unwrap(),QuoteStyle::Header);
        let from_a = {
            let (h,p) = menu_leaf(root,SWITCH_ACCOUNT);
            let mut slot = w.slot.view.borrow_mut();
            let v = slot.as_mut().unwrap();
            v.message(0x126,p,h,w.slot.palette.get());
            let Some(super::Modal::Pick(p @ Pick::SwitchAccount {..})) = v.take_modal() else { panic!("missing account picker"); };
            p
        };
        assert!(w.slot.pick_source(root,from_a,|_|Ok(Some(b.path()))).is_none());
        let second = menu(root).unwrap();
        assert_ne!(first,second); assert!(checked(second,QUOTE_PREFIX));
        present(second);
        SendMessageW(root,0x126,1,first); SendMessageW(root,WM_COMMAND,QUOTE_HEADER.into(),0);
        assert_eq!(prefs::quote_style(&kb).unwrap(),QuoteStyle::Prefix);
        w.slot.view.borrow_mut().as_mut().unwrap().reserve_source_for_fixture();
        SendMessageW(root,0x126,1,second);
        assert_eq!(prefs::quote_style(&kb).unwrap(),QuoteStyle::Prefix);
        let reopened = Window::new(App::open(&a.path()));
        assert!(checked(menu(reopened.hwnd).unwrap(),QUOTE_HEADER));
        prefs::fixture_invalid_dword(&kb); // existing isolated fixture writes an invalid DWORD
        let damaged = Window::new(App::open(&b.path()));
        assert!(checked(menu(damaged.hwnd).unwrap(),QUOTE_PREFIX));
        assert_eq!(damaged.slot.view.borrow_mut().as_mut().unwrap().take_error().as_deref(),Some("Unrecognized reply quoting style preference."));
        assert!(prefs::quote_style(&kb).is_err()); // default used without overwriting saved data
    }
}

#[test]
fn feed_f5_uses_the_current_check_mail_command_once_and_only_on_the_feed() {
    let missing = Fixture::new();
    let local = Fixture::new();
    local.populate();
    unsafe {
        let w = Window::new(App::open(&missing.path()));
        w.show_offscreen();
        let (root,feed) = (w.hwnd,w.item(FEED));
        let send = |hwnd,message,w_param,l_param| super::dispatch_feed_key(&w.slot,
            &Msg {hwnd,message,w_param,l_param,..Default::default()});
        let f5 = |h,lp| send(h,WM_KEYDOWN,0x74,lp);
        let (retired,pos) = menu_leaf(root,REFRESH as u16);
        assert!(!f5(GetFocus(),1)); // no feed at welcome
        w.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(local.path()))).unwrap();
        assert_eq!(feed_subjects(&w),["Fixture subject"]);
        let (mail,_) = menu_leaf(root,REFRESH as u16);
        assert_ne!(mail,retired);
        let context = ImmAssociateContext(feed,0);
        SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,0,0);
        local.exec(c"UPDATE messages SET subject='First change' WHERE id=10");
        SendMessageW(root,0x126,pos,retired);
        SendMessageW(root,WM_COMMAND,REFRESH,0); // both receipt-less paths are retired
        assert!(!send(feed,0x102,0x74,1)); // a real translated 't', not the virtual F5 key
        assert!(!send(feed,0x104,0x74,1)); // WM_SYSKEYDOWN
        assert!(!f5(feed,1 | (1<<29))); // Alt context
        w.slot.picking_source.set(true); assert!(!f5(feed,1)); w.slot.picking_source.set(false);
        EnableMenuItem(mail,REFRESH as u32,3); assert!(!f5(feed,1)); EnableMenuItem(mail,REFRESH as u32,0);
        assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert!(f5(feed,1)); // real bound popup→REFRESH→synchronous read-only rebind
        assert_eq!(feed_subjects(&w),["First change"]);
        assert_eq!(GetFocus(),feed); assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),0);
        local.exec(c"UPDATE messages SET subject='Second change' WHERE id=10");
        assert!(f5(feed,1 | (1<<30)));
        assert_eq!(feed_subjects(&w),["First change"]); // no reread on auto-repeat
        assert!(f5(feed,1)); assert_eq!(feed_subjects(&w),["Second change"]);
        // Open from a current page. Then change it on disk while compact hides the feed.
        SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body.");
        let body = w.item(READER);
        local.exec(c"UPDATE messages SET subject='After reader' WHERE id=10");
        assert!(!w.visible(FEED)); SetFocus(body);
        assert!(!f5(body,1)); assert!(!f5(feed,1));
        assert_eq!(feed_subjects(&w),["Second change"]); assert_eq!(GetFocus(),body);
        SendMessageW(root,WM_COMMAND,BACK as usize,w.item(BACK));
        assert_eq!(GetFocus(),feed); assert!(f5(feed,1));
        assert_eq!(feed_subjects(&w),["After reader"]);
        w.slot.view.borrow_mut().as_mut().unwrap().reserve_source_for_fixture(); // occupy the existing slot, no worker
        local.exec(c"UPDATE messages SET subject='Not while busy' WHERE id=10");
        assert!(!f5(feed,1)); assert_eq!(feed_subjects(&w),["After reader"]);
        ImmAssociateContext(feed,context);
    }
}

#[test]
fn late_first_launch_actions_do_not_open_a_picker_or_editor_behind_a_modal() {
    use super::{source::Pick, view::{LOCAL_DRAFTS, NEW_DRAFT}};
    let fixture = Fixture::new();
    unsafe {
        let w = Window::new(App::open(&fixture.path()));
        w.show_offscreen();
        let folder = w.item(CHOOSE);
        assert_ne!(folder, 0);
        assert!(w.visible(CHOOSE));
        let activate = |command, control| {
            let mut view = w.slot.view.borrow_mut();
            let view = view.as_mut().unwrap();
            view.message(WM_COMMAND, command, control, w.slot.palette.get());
            view.take_modal()
        };
        let new_draft = usize::from(NEW_DRAFT) | (1 << 16); // translated accelerator
        EnableWindow(w.hwnd, 0);
        assert!(activate(new_draft, 0).is_none());
        assert!(activate(usize::from(LOCAL_DRAFTS), 0).is_none());
        assert!(activate(CHOOSE as usize, folder).is_none());
        EnableWindow(w.hwnd, 1);
        assert!(matches!(activate(new_draft, 0), Some(super::Modal::Compose(_, None))));
        assert!(matches!(activate(usize::from(LOCAL_DRAFTS), 0), Some(super::Modal::Drafts(_))));
        assert!(matches!(activate(CHOOSE as usize, folder), Some(super::Modal::Pick(Pick::Maildir))));
        assert!(!fixture.path().exists());
    }
}

#[test]
fn delayed_check_mail_does_not_republish_a_disabled_owner() {
    let f = Fixture::new();
    f.populate();
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let rows = feed_subjects(&w);
        assert!(rows.iter().any(|s| s == "Fixture subject"));
        f.exec(c"UPDATE messages SET subject='After modal dismissal' WHERE id=10");
        EnableWindow(w.hwnd, 0);
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert_eq!(feed_subjects(&w), rows);
        EnableWindow(w.hwnd, 1);
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert!(feed_subjects(&w).iter().any(|s| s == "After modal dismissal"));
    }
}

#[test]
fn foreground_refresh_rereads_the_presented_offline_account_without_a_source_job() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(0) UNION ALL SELECT x+1 FROM n WHERE x<59)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT 40+x,1,'Offline row '||x,0,0,1699999900-x FROM n;");
    let mut app = App::open(&f.path());
    app.select_folder(1);
    unsafe {
        let w = Window::new(app);
        let width = (2200 * GetDpiForWindow(w.hwnd).max(96) / 96) as i32;
        assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        ShowWindow(w.hwnd, SW_SHOW);
        let feed = w.item(FEED);
        assert!(w.mail_enabled(REFRESH as u32) && !w.visible(CHOOSE));
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        let reader_key = || w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!((reader_key().folder, reader_key().id), (1, 10));
        // A focused visible row is the native keyboard target, independently of
        // reader 10. A whole viewport of arrivals must not scroll it out of sight.
        let row_rect = |index: usize| {
            let mut r = Rect::default();
            assert_ne!(SendMessageW(feed, 0x0198, index, (&mut r as *mut Rect) as isize), -1);
            r
        };
        let mut viewport = Rect::default();
        assert_ne!(GetClientRect(feed, &mut viewport), 0);
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        SendMessageW(feed, LB_SETTOPINDEX, 0, 0);
        let before = row_rect(1);
        assert!(before.top < viewport.bottom && before.bottom > viewport.top);
        let target = feed_subjects(&w)[1].clone();
        let burst = (viewport.bottom - viewport.top) / (before.bottom - before.top) + 3;
        f.exec(&std::ffi::CString::new(format!("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL
            SELECT x+1 FROM n WHERE x<{burst}) INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            SELECT 2000+x,1,'Earlier arrival '||x,0,0,1710000000+x FROM n")).unwrap());
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        let moved = SendMessageW(feed, LB_GETCURSEL, 0, 0);
        assert_eq!(moved, 1 + burst as isize);
        assert_eq!(feed_subjects(&w)[moved as usize], target);
        assert!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0) > 0);
        let after = row_rect(moved as usize);
        assert!(after.top < viewport.bottom && after.bottom > viewport.top);
        assert_eq!(GetFocus(), feed);
        w.await_reader(|| w.slot.view.borrow().as_ref().unwrap().header_key().is_some());
        assert_eq!((reader_key().folder, reader_key().id), (1, 10));

        // Browse far down the native list, then scroll back to the top without
        // changing that highlight. Prepending must expose the arrival, not the
        // former first row or the offscreen cursor restored by LB_SETCURSEL.
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 40, 0);
        SendMessageW(feed, LB_SETTOPINDEX, 0, 0);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 40);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 0);
        assert!(row_rect(40).top >= viewport.bottom);
        let cursor_subject = feed_subjects(&w)[40].clone();
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            VALUES(4999,1,'Arrival visible at the top',0,0,1750000000)");
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        let subjects = feed_subjects(&w);
        let cursor = SendMessageW(feed, LB_GETCURSEL, 0, 0);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 0);
        assert_eq!(subjects[0], "Arrival visible at the top");
        assert_eq!(cursor, 41);
        assert_eq!(subjects[cursor as usize], cursor_subject);
        assert_eq!(GetFocus(), feed);
        w.await_reader(|| w.slot.view.borrow().as_ref().unwrap().header_key().is_some());
        assert_eq!((reader_key().folder, reader_key().id), (1, 10));

        SendMessageW(feed, LB_SETCURSEL, 6, 0); // browsed row differs from the open reader
        SendMessageW(feed, LB_SETTOPINDEX, 3, 0);
        SetFocus(feed);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 3);
        let count = SendMessageW(feed, 0x18b, 0, 0);
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            VALUES(5000,1,'New arrival in this account',0,0,1800000000);
            UPDATE message_parts SET data=CAST('Refreshed offline body.' AS BLOB) WHERE id=20;");
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        // This change is visible before pumping any worker completion.
        assert_eq!(SendMessageW(feed, 0x18b, 0, 0), count + 1);
        assert!(w.mail_enabled(REFRESH as u32) && !w.visible(CHOOSE));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 7);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 4);
        w.await_body("Refreshed offline body.");
        assert_eq!((reader_key().folder, reader_key().id), (1, 10));
        assert_eq!(w.text(SENDER), "Fixture subject"); // no From: the title occupies the Details button
        assert_eq!(GetFocus(), feed);

        // Browse Archive without committing it. An independent feed update
        // must not reset the popup to Inbox, dismiss it, or consume its focus.
        let chooser = w.item(FOLDERS);
        let rail = w.item(RAIL);
        let generation = || GetWindowLongPtrW(rail, GWLP_USERDATA);
        let dropped = || SendMessageW(chooser, 0x157, 0, 0) != 0;
        let browsed = || SendMessageW(chooser, 0x147, 0, 0);
        let start = generation();
        assert_ne!(start, 0);
        SetFocus(chooser);
        SendMessageW(chooser, WM_KEYDOWN, 0x73, 1); // F4, then End
        SendMessageW(chooser, WM_KEYDOWN, 0x23, 1);
        assert!(dropped());
        assert_eq!(browsed(), 1);
        let dropdown_focus = GetFocus();
        assert_ne!(dropdown_focus, 0);
        f.exec(c"UPDATE messages SET subject='Revised arrival' WHERE id=5000");
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert!(dropped());
        assert_eq!(GetFocus(), dropdown_focus);
        assert_eq!((generation(), browsed()), (start, 1));
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), 0);
        assert_eq!(reader_key().folder, 1);
        assert_eq!(String::from_utf16(w.slot.rows.borrow().paint_row(0).headline).unwrap(), "Revised arrival");

        // Same folder IDs but a different displayed option: dismiss and rebind.
        f.exec(c"UPDATE folders SET name='New archive name' WHERE id=2");
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert!(!dropped());
        assert_ne!(generation(), start);
        assert_eq!((browsed(), SendMessageW(rail, LB_GETCURSEL, 0, 0)), (0, 0));
        assert_eq!(reader_key().folder, 1);

        // Do not retain half-mounted options, or accept a delayed notification
        // after the original folder input binding was retired.
        feed::unbind(rail);
        SendMessageW(chooser, 0x14e, 1, 0); // CB_SETCURSEL
        SendMessageW(w.hwnd, WM_COMMAND, FOLDERS as usize | 9 << 16, chooser);
        assert_eq!(reader_key().folder, 1);
        assert_eq!(browsed(), 0);
        SendMessageW(chooser, 0x14b, 0, 0); // CB_RESETCONTENT
        assert_eq!(SendMessageW(chooser, 0x146, 0, 0), 0);
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert_eq!((SendMessageW(chooser, 0x146, 0, 0), browsed()), (2, 0));
        assert_ne!(generation(), 0);
        SetFocus(feed);

        // Withdraw the registration identity without renaming a SQLite file
        // that the Windows VFS may deny sharing for deletion. The same rows
        // now belong to a foreign application, not the presented account.
        let original = reader_key();
        f.exec(c"PRAGMA application_id=12345;
            UPDATE messages SET subject='Foreign subject' WHERE id=10;
            UPDATE message_parts SET data=CAST('Foreign body.' AS BLOB) WHERE id=20;");
        assert!(w.mail_enabled(REFRESH as u32)); // still the previously published view
        let error = {
            // Inspect the same WM_COMMAND handler before the owner displays
            // its native modal, as finish_source does for worker rejections.
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            assert_eq!(view.message(WM_COMMAND, REFRESH, 0, w.slot.palette.get()), Some(0));
            view.take_error()
        };
        assert_eq!(error.as_deref(), Some("The mailbox source changed. Reopen the intended profile."));
        assert_eq!(reader_key(), original);
        assert_eq!(w.text(SENDER), "Fixture subject"); // no From: the title occupies the Details button
        assert!(w.text(READER).contains("Refreshed offline body."));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 7);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 4);
        assert!(w.mail_enabled(REFRESH as u32) && !w.visible(CHOOSE));
        assert_eq!(GetFocus(), feed);
    }
}

#[test]
fn first_use_offline_file_picker_only_installs_the_accepted_account_in_its_owner() {
    first_use_account_picker(Fixture::new(), None);
}

#[test]
fn rejected_initial_profile_only_offers_open_file_and_preserves_its_bytes() {
    let startup = Fixture::new();
    std::fs::write(startup.path(), b"This is not an account database.").unwrap();
    first_use_account_picker(startup, None);
}

#[test]
fn unreadable_first_page_preserves_the_initial_file_choice_and_its_page_error() {
    let startup = Fixture::new();
    startup.populate();
    startup.exec(c"ALTER TABLE messages RENAME COLUMN subject TO incompatible_subject");
    let page_error = {
        let db = crate::store::Store::open(&startup.path()).unwrap();
        // This is not a failed SQLite open or a missing folder table.
        assert_eq!(db.folder_list().unwrap().0.first().unwrap().id, 1);
        db.messages(1).unwrap_err()
    };
    first_use_account_picker(startup, Some(&page_error));
}

#[test]
fn opening_account_keeps_native_focus_claimed_while_the_picker_or_inbox_is_opening() {
    let account = Fixture::new();
    account.populate();
    unsafe {
        for another_window in [false, true] {
            let startup = Fixture::new();
            let other = Window::new(App::open(&account.path()));
            other.show_offscreen();
            let w = Window::new(App::open(&startup.path()));
            w.show_offscreen();
            let file = w.item(OPEN_ACCOUNT);
            SetFocus(file);
            let request = {
                let mut borrow = w.slot.view.borrow_mut();
                let view = borrow.as_mut().unwrap();
                view.message(WM_COMMAND, OPEN_ACCOUNT as usize, file, w.slot.palette.get());
                let Some(super::Modal::Pick(request)) = view.take_modal() else { panic!("missing account choice") };
                request
            };
            let target = if another_window { other.item(FEED) } else { w.item(COMPOSE) };
            let publish = || {
                assert!(w.slot.pick_source(w.hwnd, request, |_| {
                    if another_window { SetFocus(target); assert_eq!(GetFocus(), target); }
                    Ok(Some(account.path()))
                }).is_none());
            };
            if another_window { publish(); } else { focus_during_placement(target, publish); }
            assert!(w.visible(FEED) && !w.visible(OPEN_ACCOUNT));
            assert_eq!(GetFocus(), target);
        }
    }
}

fn first_use_account_picker(startup: Fixture, expected_error: Option<&str>) {
    use super::source::Pick;
    let account = Fixture::new();
    account.populate();
    account.exec(c"UPDATE folders SET visible=0 WHERE id=2;");
    let profile = startup.path();
    let initial = profile.try_exists().unwrap().then(|| std::fs::read(&profile).unwrap());
    let unchanged = || match initial.as_deref() {
        Some(bytes) => assert_eq!(std::fs::read(&profile).unwrap().as_slice(), bytes),
        None => assert!(!profile.exists()),
    };
    let app = App::open(&profile);
    let startup_error = app.status.text(&[]).to_owned();
    if let Some(expected) = expected_error { assert_eq!(startup_error, expected); }
    let missing = initial.is_none();
    assert_eq!(app.profile_missing, missing);
    assert!(app.can_choose_initial_account() && !startup_error.is_empty());
    unsafe {
        let w = Window::new(app);
        w.show_offscreen();
        let root = w.hwnd;
        let file = w.item(OPEN_ACCOUNT);
        let offer = || {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.message(WM_COMMAND, OPEN_ACCOUNT as usize, file, w.slot.palette.get());
            view.take_modal()
        };
        let check_welcome = || {
            assert!(w.visible(OPEN_ACCOUNT) && w.visible(STATUS));
            assert_eq!(w.visible(CHOOSE), missing);
            assert_eq!(w.mail_enabled(CHOOSE as u32), missing);
            assert_eq!(GetWindowLongPtrW(w.item(CHOOSE), -16) as u32 & 0x0800_0000 == 0, missing);
            assert!(!w.mail_enabled(REFRESH as u32));
            assert!([FEED, RAIL, FOLDERS, BACK, READER, COMPOSE].iter().all(|&id| !w.visible(id)));
            assert_eq!(w.text(STATUS), startup_error);
        };
        check_welcome();
        if !missing {
            let dpi = GetDpiForWindow(root).max(96) as i32;
            assert_ne!(SetWindowPos(root, 0, -30_000, -30_000, 1350*dpi/96, 640*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            check_welcome(); // No empty rail, Maildir slot or reader on wide rejected startup.
            let mut bounds = Rect::default();
            let mut client = Rect::default();
            assert_ne!(GetWindowRect(file, &mut bounds), 0);
            assert_ne!(GetClientRect(root, &mut client), 0);
            assert_eq!(bounds.right - bounds.left, client.right);
            for child in [0, w.item(CHOOSE)] { // menu command and stale hidden button
                let mut view = w.slot.view.borrow_mut();
                let view = view.as_mut().unwrap();
                view.message(WM_COMMAND, CHOOSE as usize, child, w.slot.palette.get());
                assert!(view.take_modal().is_none());
            }
            assert!(w.slot.pick_source(root, Pick::Maildir, |_| panic!("opened an unoffered Maildir picker")).is_none());
            w.show_offscreen();
        }
        w.slot.view.borrow().as_ref().unwrap().focus();
        assert_eq!(GetFocus(), if missing { w.item(CHOOSE) } else { file });
        assert_eq!(w.text(OPEN_ACCOUNT).replace('&', ""), crate::catalog::OPEN_ACCOUNT_FILE);
        assert_ne!(GetWindowLongPtrW(file, -16) as u32 & WS_TABSTOP, 0);
        EnableWindow(root, 0);
        assert!(offer().is_none()); // delayed command under a different modal
        EnableWindow(root, 1);
        SetFocus(file);
        let Some(super::Modal::Pick(request @ Pick::ExistingAccount { .. })) = offer() else { panic!("missing file choice"); };
        // Withdraw a still-current visit from inside the shell callback. The
        // selected path must not be opened after its actual control disappears.
        for (target, hide) in [(file, true), (file, false), (root, true)] {
            let before = w.text(STATUS);
            assert!(w.slot.pick_source(root, request, |_| {
                if hide { ShowWindow(target, SW_HIDE); } else { EnableWindow(target, 0); }
                Ok(Some(account.path()))
            }).is_none());
            assert_eq!(w.text(STATUS), before);
            assert!(offer().is_none());
            if hide { ShowWindow(target, SW_SHOW); } else { EnableWindow(target, 1); }
            check_welcome();
            unchanged();
        }
        SetFocus(file);
        let old_status = w.text(STATUS);
        let old_mail = GetSubMenu(GetMenu(root),0);
        let old_choose = w.item(CHOOSE);
        assert!(w.slot.pick_source(root, request, |owner| {
            SendMessageW(owner, WM_COMMAND, CHOOSE as usize, 0); // no nested modal
            SendMessageW(owner, WM_COMMAND, OPEN_ACCOUNT as usize, file);
            assert!(w.slot.pick_source(owner, request, |_| panic!("picker reentered")).is_none());
            Ok(None)
        }).is_none());
        assert_eq!(w.text(STATUS), old_status);
        assert_eq!(GetFocus(), file);
        let invalid = profile.with_file_name("invalid.db");
        std::fs::write(&invalid, b"Not an account").unwrap();
        assert_eq!(w.slot.pick_source(root, request, |_| Ok(Some(invalid.clone()))).as_deref(),
            Some(crate::store::NOT_LOCAL_ACCOUNT));
        assert_eq!(std::fs::read(invalid).unwrap().as_slice(), b"Not an account");
        check_welcome();
        assert_eq!(GetFocus(), file);
        assert_eq!(w.text(STATUS), old_status);
        unchanged();
        assert!(w.slot.pick_source(root, request, |_| Ok(Some(account.path()))).is_none());
        assert!(!w.visible(OPEN_ACCOUNT) && !w.visible(CHOOSE) && w.visible(FEED));
        for button in [file, w.item(CHOOSE)] {
            assert!(super::welcome_icons::fixture::binding(button).is_none()); // no stale image on later Retry
        }
        unchanged();
        assert!(w.mail_enabled(CHOOSE as u32) && w.mail_enabled(REFRESH as u32)); // admitted account
        assert!(offer().is_none()); // delayed BN_CLICKED is no longer offered
        assert!(w.slot.pick_source(root, request, |_| panic!("stale visit reopened")).is_none());
        assert_eq!(GetFocus(), w.item(FEED));
        // Inspect the normal settings and draft paths without opening either dialog.
        {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            assert_ne!(old_mail,GetSubMenu(GetMenu(root),0));
            assert_ne!(old_choose,w.item(CHOOSE));
            assert!(view.menu_input(WM_COMMAND,CHOOSE as usize,0).is_none());
            assert!(view.menu_input(WM_COMMAND,REFRESH,0).is_none());
            assert!(view.menu_input(0x117,old_mail as usize,0).is_none());
            // Only a notification from the live Compose control may share the menu command.
            view.message(WM_COMMAND, COMPOSE as usize, w.item(FEED), w.slot.palette.get());
            assert!(view.take_modal().is_none());
            assert!(w.visible(COMPOSE));
            for (command, sender) in [(231, 0), (COMPOSE as usize, w.item(COMPOSE)), (COMPOSE as usize, 0), (119, 0)] {
                if sender == 0 {
                    let (h,pos) = menu_leaf(root,command as u16);
                    view.message(0x126,pos,h,w.slot.palette.get());
                } else { view.message(WM_COMMAND,command,sender,w.slot.palette.get()); }
                let path = match view.take_modal().unwrap() {
                    super::Modal::Storage(p) => p,
                    super::Modal::Compose(p, None) | super::Modal::Drafts(p) => p.path,
                    _ => panic!("unexpected action"),
                };
                assert_eq!(path, account.path());
            }
        }
        let feed = w.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open();
        w.await_body("Fixture body."); // actual reader must use the selected file, not startup
        unchanged();
    }
}

#[test]
fn source_picker_cancel_blocks_reentrant_refresh_and_discards_return_after_owner_close() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let app = App::open(&profile);
    let status = app.status.text(&[]).to_owned();
    unsafe {
        let mut window = Window::new(app);
        let root = window.hwnd;
        let open = window.item(CHOOSE);
        window.show_offscreen();
        SetFocus(open);
        // Supply just IFileDialog::Show's outcome. The nested WM_COMMAND,
        // WM_CLOSE, window ownership cookie and result consumer are real.
        assert!(window.slot.pick_source(root, super::source::Pick::Maildir, |owner| {
            SendMessageW(owner, WM_COMMAND, REFRESH, 0);
            assert_eq!(window.text(STATUS), status);
            Ok(None)
        }).is_none());
        assert_eq!(GetFocus(), open);
        assert!(window.visible(CHOOSE) && !profile.exists());
        let mut view = window.slot.view.borrow_mut();
        let pending = view.as_mut().unwrap();
        pending.message(WM_COMMAND, CHOOSE as usize, open, window.slot.palette.get());
        assert!(matches!(pending.take_modal(), Some(super::Modal::Pick(super::source::Pick::Maildir))));
        drop(view);

        let source = profile.with_file_name("Chosen after close");
        for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
        let account = Fixture::new();
        account.populate();
        for (id, choice) in [(CHOOSE, Ok(Some(source))), (CHOOSE, Err("Late shell failure".to_owned())),
            (OPEN_ACCOUNT, Ok(Some(account.path())))] {
            if window.hwnd == 0 { window = Window::new(App::open(&profile)); }
            let root = window.hwnd;
            let request = {
                let mut view = window.slot.view.borrow_mut();
                let view = view.as_mut().unwrap();
                view.message(WM_COMMAND, id as usize, window.item(id), window.slot.palette.get());
                let Some(super::Modal::Pick(request)) = view.take_modal() else { panic!("missing source action") };
                request
            };
            assert!(window.slot.pick_source(root, request, |owner| {
                SendMessageW(owner, WM_CLOSE, 0, 0);
                choice
            }).is_none()); // Neither an accepted path nor an error targets a retired owner.
            assert_eq!(GetWindowLongPtrW(root, GWLP_USERDATA), 0);
            assert!(!profile.exists());
            window.hwnd = 0; // WM_CLOSE already destroyed this test window.
            let mut msg = Msg::default();
            assert_ne!(PeekMessageW(&mut msg, 0, 0x12, 0x12, 1), 0); // Consume WM_QUIT.
        }
    }
}

#[test]
fn folder_dialog_return_cannot_configure_a_new_occupant_of_the_welcome_path() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let folder = profile.with_file_name("Maildir");
    for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(folder.join(dir)).unwrap(); }
    let marker = b"synthetic other window";
    unsafe {
        let window = Window::new(App::open(&profile));
        window.show_offscreen();
        let pick = super::source::Pick::Maildir;
        let error = window.slot.pick_source(window.hwnd, pick, |_| {
            std::fs::write(&profile, marker).unwrap();
            Ok(Some(folder))
        });
        assert_eq!(error.as_deref(), Some(crate::store::SOURCE_CHANGED));
        assert!(window.slot.view.borrow().as_ref().unwrap().can_pick(pick)); // no worker was submitted
        assert!(window.slot.pick_source(window.hwnd, pick, |_| Ok(None)).is_none());
        assert_eq!(std::fs::read(&profile).unwrap().as_slice(), marker);
    }
}

#[test]
fn restarted_first_scan_retries_the_registered_maildir_and_completed_empty_stays_empty() {
    use smallthingz_native_ui::mail::pane_labels::PaneLabel;
    let fixture = Fixture::new();
    let profile = fixture.path();
    let source = profile.with_file_name("Registered first scan");
    for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
    for name in ["cur/same!2,S", "new/same"] {
        std::fs::write(source.join(name), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
    }
    crate::sync::configure_maildir(&profile, &source).unwrap();
    assert!(crate::sync::run_pending(&profile).is_err());
    unsafe {
        let app = App::open(&profile);
        assert!(app.maildir_first_scan_pending());
        let w = Window::new(app);
        w.show_offscreen();
        let retry = w.item(CHOOSE);
        assert_eq!(w.text(CHOOSE), super::locale::Catalogs::current().pane(PaneLabel::Retry));
        w.slot.view.borrow().as_ref().unwrap().focus();
        assert!(w.visible(CHOOSE) && GetFocus() == retry);
        // An empty source can complete successfully and must not prompt on the next launch.
        for name in ["cur/same!2,S", "new/same"] { std::fs::remove_file(source.join(name)).unwrap(); }
        SendMessageW(retry, 0x00f5, 0, 0); // BM_CLICK; no picker and no selected repair.
        assert!(w.finish_source().is_none());
        assert!(!w.visible(CHOOSE));
        drop(w);
        let reopened = App::open(&profile);
        assert!(!reopened.maildir_first_scan_pending() && reopened.messages.is_empty());
        let w = Window::new(reopened);
        assert!(!w.visible(CHOOSE));
        assert_eq!(crate::sync::source_path(&profile).unwrap(), Some(source.canonicalize().unwrap()));
    }
}

#[test]
fn rejected_first_scan_reloads_the_replacement_without_syncing_it() {
    let fixture = Fixture::new();
    let profile = fixture.path();
    let original = profile.with_file_name("Original Maildir");
    let replacement = profile.with_file_name("Replacement Maildir");
    let replacement_db = profile.with_file_name("replacement.db");
    for path in [&original, &replacement] {
        for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(path.join(dir)).unwrap(); }
    }
    crate::sync::configure_maildir(&profile, &original).unwrap();
    crate::sync::configure_maildir(&replacement_db, &replacement).unwrap();
    crate::sync::run_pending(&replacement_db).unwrap(); // The replacement is already initialized.
    std::fs::write(replacement.join("new/not-imported"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
    unsafe {
        let w = Window::new(App::open(&profile));
        w.show_offscreen();
        let retry = w.item(CHOOSE);
        SetFocus(retry);
        assert!(w.visible(CHOOSE));
        // Supersede only the published registration; the UI still holds the
        // original offer. Copy real writer-produced path bytes, not a display name.
        fixture.exec(&std::ffi::CString::new(format!(
            "ATTACH DATABASE '{}' AS newer; UPDATE mirror SET source=(SELECT source FROM newer.mirror),
             first_scan_pending=(SELECT first_scan_pending FROM newer.mirror); DETACH DATABASE newer;",
            replacement_db.to_str().unwrap().replace("'", "''")
        )).unwrap());
        SendMessageW(retry, 0x00f5, 0, 0);
        assert_eq!(w.finish_source().as_deref(), Some("The selected Maildir registration changed."));
        assert!(!w.visible(CHOOSE)); // Not the stale offer from the original registration.
        assert_eq!(GetFocus(), if w.visible(RAIL) { w.item(RAIL) } else { w.hwnd });
        assert_eq!(SendMessageW(w.item(FEED), 0x018b, 0, 0), 0); // No automatic scan of replacement.
        let reopened = App::open(&profile);
        assert!(!reopened.maildir_first_scan_pending() && reopened.messages.is_empty());
        assert_eq!(crate::sync::source_path(&profile).unwrap(), Some(replacement.canonicalize().unwrap()));
    }
}

#[test]
fn missing_screen_rejects_delivered_refresh_even_when_a_new_maildir_profile_appears() {
    let f = Fixture::new();
    let profile = f.path();
    let app = App::open(&profile);
    let missing = app.status.text(&[]).to_owned();
    unsafe {
        let w = Window::new(app);
        assert!(w.mail_enabled(CHOOSE as u32) && !w.mail_enabled(REFRESH as u32));
        let source = profile.with_file_name("Appeared");
        for name in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(name)).unwrap(); }
        std::fs::write(source.join("new/not-requested"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        crate::sync::configure_maildir(&profile, &source).unwrap();
        let before = std::fs::read(&profile).unwrap();
        let mail = GetSubMenu(GetMenu(w.hwnd), 0);
        SendMessageW(w.hwnd, 0x117, mail as usize, 0); // WM_INITMENUPOPUP: Mail, not Settings.
        assert!(!w.mail_enabled(REFRESH as u32));
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        assert_eq!(w.text(STATUS), missing);
        assert!(w.visible(CHOOSE) && w.mail_enabled(CHOOSE as u32) && !w.visible(FEED));
        // No job owns the window. The explicit chooser is still available.
        {
            let mut view = w.slot.view.borrow_mut();
            let view = view.as_mut().unwrap();
            view.message(WM_COMMAND, CHOOSE as usize, w.item(CHOOSE), w.slot.palette.get());
            assert!(matches!(view.take_modal(), Some(super::Modal::Pick(super::source::Pick::Maildir))));
        }
        let current = App::open(&profile);
        assert!(current.maildir_first_scan_pending() && current.messages.is_empty());
        assert!(std::fs::read(&profile).unwrap() == before);
        drop(w);
        // The very same DB is eligible once it has actually been presented.
        let live = Window::new(current);
        assert!(live.mail_enabled(REFRESH as u32));
        assert!(live.slot.pick_source(live.hwnd, super::source::Pick::Maildir, |root| {
            SendMessageW(root, WM_COMMAND, REFRESH, 0);
            assert!(live.mail_enabled(REFRESH as u32)); // No worker started beneath the modal picker.
            Ok(None)
        }).is_none());
    }
}

#[test]
fn welcome_actions_wrap_at_large_text_and_recover_on_widening() {
    #[link(name="gdi32")]
    unsafe extern "system" {
        fn CreateFontW(height:i32, width:i32, angle:i32, orient:i32, weight:i32, italic:u32,
            underline:u32, strike:u32, charset:u32, precision:u32, clip:u32, quality:u32,
            pitch:u32, face:*const u16) -> isize;
    }
    #[link(name="user32")]
    unsafe extern "system" { fn GetSystemMetricsForDpi(index:i32, dpi:u32) -> i32; }
    use super::welcome_icons::fixture::{binding, check_stock};
    let f = Fixture::new();
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        let px = |dip: i32| (dip * dpi + 48) / 96;
        let buttons = [w.item(CHOOSE), w.item(OPEN_ACCOUNT)];
        let prior = buttons.map(|h| SendMessageW(h, 0x31, 0, 0)); // WM_GETFONT
        let with_font = |points: i32| {
            let font = CreateFontW(-(points * dpi + 36)/72, 0,0,0,400,0,0,0,1,0,0,0,0,wide("Segoe UI").as_ptr());
            assert_ne!(font, 0);
            for h in buttons { SendMessageW(h, WM_SETFONT, font as usize, 1); }
            font
        };
        let rect = |h| {
            let mut r = Rect::default();
            assert_ne!(GetWindowRect(h, &mut r), 0);
            r
        };
        let mut client = Rect::default();
        assert_ne!(GetClientRect(w.hwnd, &mut client), 0);
        let bounds = rect(w.hwnd);
        let frame = bounds.right - bounds.left - client.right;
        SetFocus(buttons[1]);
        let measure = |width: i32| {
            assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, width + frame, px(640),
                SWP_NOZORDER | SWP_NOACTIVATE), 0);
            let [a,b] = buttons.map(rect);
            assert_eq!(a.right - a.left, width);
            assert_eq!((b.left,b.right), (a.left,a.right));
            let setup = rect(w.item(i32::from(super::view::ADD_IMAP)));
            assert!(a.bottom <= b.top && b.bottom <= setup.top && setup.bottom <= rect(w.item(STATUS)).top);
            assert_eq!(GetFocus(), buttons[1]);
            let heights = [a.bottom - a.top, b.bottom - b.top];
            let wrapped = buttons.map(|h| {
                assert_ne!(GetWindowLongPtrW(h,-16) as u32 & 0x2000, 0); // BS_MULTILINE
                let image = binding(h).expect("visible welcome button retains its icon");
                let above = image.align == 2;
                let inset = if above { 0 } else { px(16) + image.margin.left + image.margin.right };
                let wrapped = super::fonts::wrapped_label_height(h, width - inset, true);
                if above { wrapped + px(16) + image.margin.top + image.margin.bottom } else { wrapped }
            });
            for ((actual, needed), h) in heights.into_iter().zip(wrapped).zip(buttons) {
                let [_, ideal] = super::fonts::button_ideal_size(h, width);
                assert!(needed > 0 && actual >= needed && actual >= ideal && actual >= px(32));
            }
            (heights,wrapped)
        };
        let large = with_font(22);
        let (narrow, at300) = measure(px(300));
        let leading = u32::from(super::prefs::rtl());
        let folder = check_stock(buttons[0], 4, px(16), leading);
        let file = check_stock(buttons[1], 0, px(16), leading);
        assert_ne!(folder, file); // Actual button bitmap data, not distinct list handles.
        let lists = buttons.map(|h| binding(h).unwrap().list);
        let (smaller, at190) = measure(px(190));
        let min_client = (GetSystemMetricsForDpi(34, dpi as u32) - frame).max(1); // SM_CXMINTRACK
        measure(min_client);
        for h in buttons {
            let word = super::fonts::wrapped_label(h, 1, true)[0];
            if word + 2 * px(8) + px(16) + 2 * (px(16) / 4) > min_client {
                assert_eq!(binding(h).unwrap().align, 2);
            }
        }
        let (wide, line) = measure(px(880));
        for (h, list) in buttons.into_iter().zip(lists) {
            let restored = binding(h).unwrap();
            assert_eq!((restored.list, restored.align), (list, leading));
        }
        assert!(at300[1] > line[1] && at190[0] > line[0]); // both captions genuinely wrap
        assert!(wide[1] <= narrow[1] && wide[0] <= smaller[0]);
        w.slot.view.borrow_mut().as_mut().unwrap().check_welcome_icon_failure(px(16));
        assert_eq!(GetFocus(), buttons[1]);
        let normal = with_font(9);
        measure(min_client);
        let (_, normal300) = measure(px(300));
        assert!(normal300[1] < at300[1]);
        // Collapse only the client height (the window frame/menu remain real).
        let bounds = rect(w.hwnd);
        assert_ne!(GetClientRect(w.hwnd, &mut client), 0);
        let chrome = bounds.bottom - bounds.top - client.bottom;
        assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, px(300) + frame, chrome + 12,
            SWP_NOZORDER | SWP_NOACTIVATE), 0);
        assert_ne!(GetClientRect(w.hwnd, &mut client), 0);
        let [a,b,status] = [buttons[0],buttons[1],w.item(STATUS)].map(rect);
        assert!(a.bottom <= b.top && b.bottom <= status.top);
        assert!(status.bottom - a.top <= client.bottom);
        assert_eq!(GetFocus(), buttons[1]);
        for (h, old) in buttons.into_iter().zip(prior) { SendMessageW(h, WM_SETFONT, old as usize, 1); }
        DeleteObject(large);
        DeleteObject(normal);
        assert!(!f.path().exists());
    }
}

#[test]
fn missing_profile_offers_the_maildir_picker_in_both_layouts() {
    let fixture = Fixture::new();
    let app = App::open(&fixture.path());
    let status = app.status.text(&[]).to_owned();
    unsafe {
        let window = Window::new(app);
        let open = window.item(CHOOSE);
        for width in [320, 2200] {
            let pixels = (width * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, pixels, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            ShowWindow(window.hwnd, SW_SHOW);
            assert!(window.visible(CHOOSE) && window.visible(OPEN_ACCOUNT) && window.visible(STATUS));
            let (mut primary, mut secondary, mut status_rect) = (Rect::default(), Rect::default(), Rect::default());
            assert_ne!(GetWindowRect(open, &mut primary), 0);
            assert_ne!(GetWindowRect(window.item(OPEN_ACCOUNT), &mut secondary), 0);
            assert_ne!(GetWindowRect(window.item(STATUS), &mut status_rect), 0);
            assert!(primary.bottom <= secondary.top && secondary.bottom <= status_rect.top);
            assert_eq!(window.text(CHOOSE), "&Open mailbox folder…");
            assert_eq!(window.text(STATUS), status);
            assert!(GetWindowLongPtrW(open, -16) as u32 & WS_TABSTOP != 0);
            assert!([FOLDERS, RAIL, FEED, READER].iter().all(|&id| !window.visible(id)));
            let mut view = window.slot.view.borrow_mut();
            let view = view.as_mut().unwrap();
            view.focus();
            assert_eq!(GetFocus(), open);
            // Intercept the requested modal before its system picker opens.
            assert_eq!(view.message(WM_COMMAND, CHOOSE as usize, open, window.slot.palette.get()), Some(0));
            assert!(matches!(view.take_modal(), Some(super::Modal::Pick(super::source::Pick::Maildir))));
            view.picked(Ok(None));
            assert_eq!(window.text(STATUS), status);
            assert!(!fixture.path().exists());
        }

        let finish = || window.finish_source();
        let pick = |path| window.slot.view.borrow_mut().as_mut().unwrap().picked(Ok(Some(path)));
        let source = fixture.path().with_file_name("Maildir");
        std::fs::create_dir(&source).unwrap();
        // A different profile appeared while the folder picker was open.
        fixture.populate();
        pick(source.clone());
        assert_eq!(finish().as_deref(), Some("Choose a Maildir containing cur, new and tmp directories."));
        assert!(window.visible(CHOOSE) && !window.visible(FEED));
        assert_eq!(GetFocus(), open);
        assert_eq!(App::open(&fixture.path()).messages[0].1, "Fixture subject");
        std::fs::rename(fixture.path(), fixture.path().with_extension("unrelated")).unwrap();

        for dir in ["new", "cur", "tmp"] { std::fs::create_dir(source.join(dir)).unwrap(); }
        for entry in ["new/duplicate", "cur/duplicate!2,S"] {
            std::fs::write(source.join(entry), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        }
        pick(source.clone());
        assert_eq!(window.text(STATUS), "Refreshing mail…");
        assert!(!window.mail_enabled(CHOOSE as u32) && !window.mail_enabled(REFRESH as u32));
        assert_ne!(GetWindowLongPtrW(open, -16) as u32 & 0x0800_0000, 0); // WS_DISABLED
        let failed_scan = "Could not read the complete Maildir snapshot.";
        assert_eq!(finish().as_deref(), Some(failed_scan));
        let retry = super::locale::Catalogs::current().pane(smallthingz_native_ui::mail::pane_labels::PaneLabel::Retry);
        assert!(window.visible(CHOOSE) && !window.visible(OPEN_ACCOUNT) && !window.visible(COMPOSE)
            && window.visible(RAIL) && window.visible(STATUS) && !window.visible(FEED));
        assert_eq!(window.text(STATUS), failed_scan);
        assert!(window.text(READER).is_empty());
        assert_eq!(window.text(CHOOSE), retry);
        assert!(window.mail_enabled(CHOOSE as u32) && window.mail_enabled(REFRESH as u32));
        let current = window.item(CHOOSE);
        assert_ne!(current,open); // new registration owns Retry, not the welcome control
        let open = current;
        assert_eq!(GetFocus(), open);
        // The Mail menu still offers a separate picker. Cancellation preserves Retry.
        {
            let mut view = window.slot.view.borrow_mut();
            let view = view.as_mut().unwrap();
            let (h,pos) = menu_leaf(window.hwnd,CHOOSE as u16);
            view.message(0x126,pos,h,window.slot.palette.get());
            assert!(matches!(view.take_modal(), Some(super::Modal::Pick(super::source::Pick::Maildir))));
            view.picked(Ok(None));
        }
        let other = source.with_file_name("other-maildir");
        for dir in ["new", "cur", "tmp"] { std::fs::create_dir_all(other.join(dir)).unwrap(); }
        let registered_db = std::fs::read(fixture.path()).unwrap();
        pick(other);
        assert_eq!(finish().as_deref(), Some("The profile does not match the selected Maildir."));
        assert!(std::fs::read(fixture.path()).unwrap() == registered_db, "refused choice changed the registered profile");
        assert_eq!(crate::sync::source_path(&fixture.path()).unwrap(), Some(source.canonicalize().unwrap()));
        assert_eq!(window.text(CHOOSE), retry);
        SendMessageW(open, 0x00f5, 0, 0); // BM_CLICK retries the already registered source.
        assert_eq!(finish().as_deref(), Some(failed_scan));
        assert_eq!(window.text(STATUS), failed_scan);
        assert_eq!(window.text(CHOOSE), retry);
        assert_eq!(GetFocus(), open);
        std::fs::remove_file(source.join("cur/duplicate!2,S")).unwrap();
        SendMessageW(open, 0x00f5, 0, 0);
        assert!(finish().is_none());
        assert!(!window.visible(CHOOSE));
        assert!(window.mail_enabled(REFRESH as u32));
        assert_eq!(GetFocus(), window.item(FEED));
        assert_eq!(SendMessageW(window.item(FEED), 0x018b, 0, 0), 1);
        let prompt = super::locale::Catalogs::current().pane(smallthingz_native_ui::mail::pane_labels::PaneLabel::SelectMessage);
        assert_eq!(window.text(READER), prompt);
        let feed = window.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        window.consume_open();
        window.await_body("Verify the blue marker. Tide schedule.");
        assert!(window.visible(SUBJECT) && window.visible(SENDER));
        assert_eq!(window.text(SUBJECT), "Tide table for Thursday");
        let reader_id = window.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id;
        let add = |name: &str, date: &str, file: &str, mime: &str| {
            let wire = format!("From: Desk <desk@fixture.invalid>\r\nSubject: {name}\r\nDate: {date}\r\nMessage-ID: <{name}@fixture.invalid>\r\n{mime}");
            std::fs::write(source.join(file), wire).unwrap();
            { let (h,pos) = menu_leaf(window.hwnd,REFRESH as u16); SendMessageW(window.hwnd,0x126,pos,h); }
            assert!(finish().is_none());
        };
        let index_of = |subject: &str| {
            App::open(&fixture.path()).messages.iter().position(|m| m.1 == subject).unwrap()
        };
        let painted = |index| window.slot.rows.borrow().paint_row(index).plan;
        use smallthingz_native_ui::mail::inbox_row::ATTACHMENT;
        use crate::store::RowStatus;
        add("cursor", "Wed, 9 Dec 2026 07:00:00 +0000", "cur/cursor!2,PR", concat!(
            "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nA separate message.\r\n",
            "--b\r\nContent-Type: application/pdf\r\nContent-Disposition: attachment; filename=note.pdf\r\n\r\n%PDF-test\r\n--b--\r\n"
        ));
        let before = index_of("cursor");
        assert_ne!(painted(before) & ATTACHMENT, 0);
        assert_eq!(RowStatus::from_plan(painted(before)), RowStatus::Both);
        SendMessageW(feed, LB_SETCURSEL, before, 0);
        add("arrival", "Thu, 10 Dec 2026 07:00:00 +0000", "new/arrival", "\r\nA separate message.\r\n");
        let after = index_of("cursor");
        assert_eq!(painted(before) & ATTACHMENT, 0);
        assert_eq!(RowStatus::from_plan(painted(before)), RowStatus::None);
        assert_ne!(painted(after) & ATTACHMENT, 0);
        assert_eq!(RowStatus::from_plan(painted(after)), RowStatus::Both);
        assert_ne!(before, after);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), after as isize);
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, reader_id);
        window.await_body("Verify the blue marker. Tide schedule.");
        std::fs::remove_file(source.join("cur/cursor!2,PR")).unwrap();
        std::fs::remove_file(source.join("new/arrival")).unwrap();
        std::fs::remove_file(source.join("new/duplicate")).unwrap();
        { let (h,pos) = menu_leaf(window.hwnd,REFRESH as u16); SendMessageW(window.hwnd,0x126,pos,h); }
        assert!(finish().is_none());
        assert_eq!(window.text(STATUS), super::locale::Catalogs::current().empty.messages);
        assert!(window.visible(STATUS) && !window.visible(FEED));
        assert!(window.text(READER).is_empty());
        for id in [SUBJECT, SENDER, SENDER_ADDRESS] {
            assert!(!window.visible(id) && window.text(id).is_empty());
        }
        assert!(!window.visible(super::view::REPLY.into()));
    }
}

#[test]
fn compact_folder_chooser_requires_acceptance_to_reopen_the_current_folder() {
    let fixture = Fixture::new();
    unsafe {
        let window = Window::new(fixture.older_inbox());
        let chooser = window.item(FOLDERS);
        let feed = window.item(FEED);
        let index = SendMessageW(chooser, 0x147, 0, 0);
        assert!(index >= 0);
        SendMessageW(chooser, 0x14e, index as usize, 0); // CB_SETCURSEL
        SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (10 << 16), chooser); // CBN_SELENDCANCEL
        assert_eq!(SendMessageW(feed, 0x018b, 0, 0), 2);
        SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (9 << 16), chooser); // CBN_SELENDOK
        assert_eq!(SendMessageW(feed, 0x018b, 0, 0), 500);
    }
}

#[test]
fn late_commit_from_hidden_multi_folder_chooser_preserves_the_compact_reader() {
    let f = Fixture::new();
    f.populate();
    let mut app = App::open(&f.path());
    app.select_folder(1);
    let archive = app.folders.iter().position(|r| r.id == 2).unwrap();
    unsafe {
        let window = Window::new(app);
        window.show_offscreen();
        let chooser = window.item(FOLDERS);
        let feed = window.item(FEED);
        let current = SendMessageW(chooser, 0x147, 0, 0);
        assert!(current >= 0 && current as usize != archive && window.visible(FOLDERS));
        assert_eq!(SendMessageW(chooser, 0x14e, archive, 0), archive as isize); // staged, not committed
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        window.await_body("Fixture body.");
        let key = || window.slot.view.borrow().as_ref().unwrap().header_key();
        let original = key().unwrap();
        assert!(!window.visible(FOLDERS) && window.visible(BACK));
        assert_eq!(GetWindowLongPtrW(chooser, -16) as u32 & 0x0800_0000, 0); // hidden, not disabled
        SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (9 << 16), chooser);
        assert_eq!(key(), Some(original));
        assert!(window.visible(READER) && window.text(READER).contains("Fixture body."));
        SendMessageW(window.item(BACK), 0x00f5, 0, 0);
        assert!(window.visible(FOLDERS));
        assert_eq!(SendMessageW(chooser, 0x147, 0, 0), current);
    }
}

#[test]
fn sole_current_folder_name_is_visible_but_cannot_reopen_the_reader() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2;");
    unsafe {
        let window = Window::new(App::open(&f.path()));
        window.show_offscreen();
        let chooser = window.item(FOLDERS);
        let width = (2200 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        for size in [320, width] {
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, size, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            assert!(window.visible(FOLDERS));
            assert_eq!(window.text(FOLDERS), "Inbox");
            assert_ne!(GetWindowLongPtrW(chooser, -16) as u32 & 0x0800_0000, 0);
        }
        let feed = window.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        let key = || window.slot.view.borrow().as_ref().unwrap().header_key();
        let original = key().unwrap();
        SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (9 << 16), chooser);
        assert_eq!(key(), Some(original)); // stale delivery does not reopen the same folder
    }
}

#[test]
fn explicit_current_folder_activation_resets_the_page_once() {
    for pointer in [false, true] {
        let fixture = Fixture::new();
        let app = fixture.older_inbox();
        unsafe {
            let window = Window::new(app);
            let wide = (2200 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, wide, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            ShowWindow(window.hwnd, SW_SHOW);
            let feed = window.item(FEED);
            let rail = window.item(RAIL);
            let count = || SendMessageW(feed, 0x018b, 0, 0);
            SendMessageW(feed, LB_SETCURSEL, 0, 0);
            SendMessageW(feed, WM_KEYDOWN, 13, 1);
            window.consume_open();
            SendMessageW(feed, LB_SETCURSEL, 1, 0);
            SetFocus(rail);
            SendMessageW(window.hwnd, WM_COMMAND, RAIL as usize | ((LBN_SELCHANGE as usize) << 16), rail);
            assert_eq!(count(), 2);
            assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, 10);
            let click = |index, down| {
                let mut rect = Rect::default();
                assert_ne!(SendMessageW(rail, 0x0198, index, ptr::from_mut(&mut rect) as isize), -1);
                let point = (((rect.top + 2) as isize) << 16) | (rect.left + 2) as isize;
                SendMessageW(rail, down, 1, point);
                SendMessageW(rail, 0x0202, 0, point);
            };
            let inbox = SendMessageW(rail, LB_GETCURSEL, 0, 0) as usize;
            if pointer { click(inbox, 0x0201); } else { SendMessageW(rail, WM_KEYDOWN, 13, 1); }
            window.consume_open();
            assert_eq!(count(), 500);
            assert!(window.slot.view.borrow().as_ref().unwrap().header_key().is_none());
            assert_eq!(GetFocus(), rail);
            let mut extra = Msg::default();
            if pointer {
                click(inbox, 0x0203); // Second half of the same double click.
                click(1 - inbox, 0x0201); // Opening Archive via selection change owns this press.
                assert_eq!(count(), 0);
            } else {
                SendMessageW(rail, WM_KEYDOWN, 13, 1 | (1 << 30));
            }
            assert_eq!(PeekMessageW(&mut extra, window.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1), 0);
        }
    }
}

// One-shot native notification in the actual placement call, not an input
// message posted for some later pump. No extra window or application state.
unsafe fn focus_during_placement(h: Hwnd, place: impl FnOnce()) {
    type Subclass = unsafe extern "system" fn(Hwnd, u32, usize, isize, usize, usize) -> isize;
    #[link(name = "comctl32")]
    unsafe extern "system" {
        fn SetWindowSubclass(h: Hwnd, proc: Subclass, id: usize, data: usize) -> i32;
        fn RemoveWindowSubclass(h: Hwnd, proc: Subclass, id: usize) -> i32;
        fn DefSubclassProc(h: Hwnd, msg: u32, wp: usize, lp: isize) -> isize;
    }
    unsafe extern "system" fn placed(h: Hwnd, msg: u32, w: usize, l: isize, id: usize, _: usize) -> isize {
        if msg == 0x0047 { // WM_WINDOWPOSCHANGED
            RemoveWindowSubclass(h, placed, id);
            let result = DefSubclassProc(h, msg, w, l);
            SetFocus(h);
            return result;
        }
        DefSubclassProc(h, msg, w, l)
    }
    assert_ne!(SetWindowSubclass(h, placed, 1, 0), 0);
    place();
    assert_eq!(RemoveWindowSubclass(h, placed, 1), 0, "the native placement notification never fired");
}

#[test]
fn folder_rail_and_folder_name_chooser_share_labels_but_activate_by_position() {
    use super::locale::Catalogs;
    use smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph;
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        INSERT INTO folders VALUES(3,'بحث & 📨','first',1,'trash',0),
            (4,'بحث & 📨','second',1,'regular',0), (5,'Private queue',NULL,1,'outbox',1),
            (6,'Boîte d’envoi','remote',1,'regular',0);
        INSERT INTO messages VALUES(30,3,'First duplicate',0,0,1700000000,NULL,NULL),
        (40,4,'Second duplicate',0,0,1700000000,NULL,NULL),
            (50,5,'Queued locally',0,0,1700000000,NULL,NULL), (60,6,'Remote folder',0,0,1700000000,NULL,NULL);");
    let app = App::open(&fixture.path());
    let first = app.folders.iter().position(|r| r.id == 3).unwrap();
    let second = app.folders.iter().position(|r| r.id == 4).unwrap();
    let local = app.folders.iter().position(|r| r.id == 5).unwrap();
    let remote = app.folders.iter().position(|r| r.id == 6).unwrap();
    unsafe {
        let window = Window::new(app);
        let rail = window.item(RAIL);
        let chooser = window.item(FOLDERS);
        let assert_labels = |index, glyph, label: &str| {
            let expected = wide(label);
            assert_eq!(SendMessageW(rail, 0x199, index, 0), glyph as isize); // LB_GETITEMDATA
            for (hwnd, length, text) in [(rail, 0x18a, 0x189), (chooser, 0x149, 0x148)] {
                let n = SendMessageW(hwnd, length, index, 0);
                assert_eq!(n, expected.len() as isize - 1);
                let mut copied = vec![0u16; n as usize + 1];
                assert_eq!(SendMessageW(hwnd, text, index, copied.as_mut_ptr() as isize), n);
                assert_eq!(copied, expected);
            }
        };
        assert_labels(first, MailFolderGlyph::Trash, "بحث & 📨");
        assert_labels(second, MailFolderGlyph::Folder, "بحث & 📨");
        for (index, from, id, set, notify, subject) in [
            (second, chooser, FOLDERS, 0x14e, 9, "Second duplicate"),
            (first, rail, RAIL, LB_SETCURSEL, LBN_SELCHANGE, "First duplicate"),
        ] {
            SendMessageW(from, set, index, 0);
            SendMessageW(window.hwnd, WM_COMMAND, id as usize | (usize::from(notify) << 16), from);
            assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), index as isize);
            assert_eq!(SendMessageW(chooser, 0x147, 0, 0), index as isize);
            let feed = window.item(FEED);
            assert_eq!(SendMessageW(feed, 0x18b, 0, 0), 1);
            let n = SendMessageW(feed, 0x18a, 0, 0);
            assert!((1..512).contains(&n));
            let mut name = vec![0u16; n as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, 0, name.as_mut_ptr() as isize), n);
            assert!(String::from_utf16(&name[..n as usize]).unwrap().contains(subject));
        }
        let language = |id| window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&[id]));
        let choose = |index| {
            SendMessageW(chooser, 0x14e, index, 0);
            SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (9 << 16), chooser);
        };
        language("en");
        choose(local);
        assert_labels(local, MailFolderGlyph::Outbox, "Outbox");
        assert_eq!(window.text(FOLDERS), "Outbox");
        language("fr");
        assert_labels(local, MailFolderGlyph::Outbox, "Boîte d’envoi");
        assert_labels(remote, MailFolderGlyph::Folder, "Boîte d’envoi");
        assert_eq!(window.text(FOLDERS), "Boîte d’envoi");
        window.show_offscreen();
        SetFocus(chooser);
        for width in [2200, 320, 2200] {
            let pixels = (width * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, pixels, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
            assert_eq!(window.visible(RAIL), width == 2200);
            assert!(window.visible(FOLDERS));
            assert_eq!(GetFocus(), chooser);
            assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
            assert_eq!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
        }
        // Keyboard focus follows the withdrawn folder field, not the
        // nonempty message list. Measure this real window's nonclient height.
        let dpi = GetDpiForWindow(window.hwnd).max(96);
        let px = |n: u32| (n * dpi / 96) as i32;
        let size = |width, height| {
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, px(width), height,
                SWP_NOZORDER | SWP_NOACTIVATE), 0);
        };
        let (mut outer, mut client) = (Rect::default(), Rect::default());
        assert_ne!(GetWindowRect(window.hwnd, &mut outer), 0);
        assert_ne!(GetClientRect(window.hwnd, &mut client), 0);
        let short = outer.bottom - outer.top - client.bottom + px(16);
        SetFocus(rail);
        size(320, 640);
        assert!(!window.visible(RAIL) && window.visible(FOLDERS));
        assert_eq!(GetFocus(), chooser);
        SendMessageW(chooser, WM_KEYDOWN, 0x73, 1); // F4, then Home (browse Inbox)
        SendMessageW(chooser, WM_KEYDOWN, 0x24, 1);
        assert_ne!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_ne!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
        size(2200, short); // wide rail, but insufficient feed height for toolbar
        assert!(window.visible(RAIL) && !window.visible(FOLDERS));
        assert_eq!(GetFocus(), rail);
        assert_eq!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
        assert_eq!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
        size(2200, 640);
        assert_eq!(GetFocus(), rail); // returning chooser does not take focus
        // With no split breakpoint at all, losing the same open field to
        // height still cancels the tentative selection and hands focus to rail.
        let feed = window.item(FEED);
        for reenter in [false, true] {
            SetFocus(chooser);
            SendMessageW(chooser, WM_KEYDOWN, 0x73, 1);
            SendMessageW(chooser, WM_KEYDOWN, 0x24, 1);
            assert_ne!(SendMessageW(chooser, 0x157, 0, 0), 0);
            assert_ne!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
            if reenter {
                // Simulate another native control claiming focus from inside
                // SetWindowPos, after the layout has already captured focus.
                focus_during_placement(feed, || size(2200, short));
            } else { size(2200, short); }
            assert!(window.visible(RAIL) && window.visible(FEED) && !window.visible(FOLDERS));
            assert_eq!(GetFocus(), if reenter { feed } else { rail });
            assert_eq!(SendMessageW(chooser, 0x157, 0, 0), 0);
            assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
            assert_eq!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
            size(2200, 640);
        }
        SetFocus(feed);
        for width in [320, 2200] {
            size(width, 640);
            assert_eq!(GetFocus(), feed); // still-offered non-folder control
            assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
        }
        // Click the middle of the selected name, not the arrow. Keep the native
        // control responsible for popup keyboard navigation and cancellation.
        assert_ne!(GetWindowLongPtrW(chooser, -16) as u32 & WS_TABSTOP, 0);
        let mut rc = Rect::default();
        assert_ne!(GetClientRect(chooser, &mut rc), 0);
        let center = ((rc.bottom / 2) << 16 | (rc.right / 2)) as isize;
        SendMessageW(chooser, 0x0201, 1, center);
        SendMessageW(chooser, 0x0202, 0, center);
        assert_ne!(SendMessageW(chooser, 0x157, 0, 0), 0); // CB_GETDROPPEDSTATE
        SendMessageW(chooser, WM_KEYDOWN, 0x1b, 1);
        assert_eq!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
        // Retiring a live browse to replace translated titles is not a user
        // acceptance. The closed field and rail must still name the same folder.
        SetFocus(chooser);
        SendMessageW(chooser, WM_KEYDOWN, 0x73, 1); // F4
        SendMessageW(chooser, WM_KEYDOWN, 0x24, 1); // Home
        assert_ne!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_ne!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
        language("en");
        assert_eq!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_eq!(SendMessageW(chooser, 0x147, 0, 0), local as isize);
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
        assert_eq!(window.text(FOLDERS), "Outbox");

        // A closed field's retained native cursor does not activate a folder.
        SendMessageW(chooser, 0x14e, remote, 0);
        language("de");
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), local as isize);
        assert_eq!(SendMessageW(chooser, 0x147, 0, 0), remote as isize);
        assert_labels(local, MailFolderGlyph::Outbox, "Postausgang");
        assert_eq!(window.text(FOLDERS), "Boîte d’envoi");
        choose(remote);
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), remote as isize);
        let feed = window.item(FEED);
        let mut name = [0u16; 128];
        let units = SendMessageW(feed, 0x18a, 0, 0);
        assert!((1..128).contains(&units));
        assert_eq!(SendMessageW(feed, 0x189, 0, name.as_mut_ptr() as isize), units);
        assert!(String::from_utf16(&name[..units as usize]).unwrap().contains("Remote folder"));

        // Accept through the native wide popup (not a synthetic parent command).
        SetFocus(chooser);
        SendMessageW(chooser, WM_KEYDOWN, 0x73, 1); // F4
        assert_ne!(SendMessageW(chooser, 0x157, 0, 0), 0);
        let key = if remote != 0 { 0x24 } else { 0x23 }; // Home / End
        let target = if remote != 0 { 0 } else { SendMessageW(chooser, 0x146, 0, 0) - 1 };
        SendMessageW(chooser, WM_KEYDOWN, key, 1);
        SendMessageW(chooser, WM_KEYDOWN, 0x0d, 1);
        assert_eq!(SendMessageW(chooser, 0x157, 0, 0), 0);
        assert_eq!(SendMessageW(rail, LB_GETCURSEL, 0, 0), target);
    }
}

#[test]
fn outgoing_feed_paints_and_announces_recipients_but_opens_the_original_sender() {
    use super::locale::Catalogs;
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN to_list TEXT;
        INSERT INTO folders VALUES(3,'Sortants','Sent',1,'sent');
        INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list,to_list) VALUES
            (31,3,'Addressed',0,0,'from@example.invalid;'||char(1)||'Author',
                'a@example.invalid;'||char(1)||'Ada,'||char(1)||'b@example.invalid'),
            (30,3,'No destination',0,0,'from@example.invalid;'||char(1)||'Author',NULL);");
    let app = App::open(&fixture.path());
    let index = app.folders.iter().position(|folder| folder.id == 3).unwrap();
    unsafe {
        let window = Window::new(app);
        let rail = window.item(RAIL);
        SendMessageW(rail, LB_SETCURSEL, index, 0);
        SendMessageW(window.hwnd, WM_COMMAND, RAIL as usize | ((LBN_SELCHANGE as usize) << 16), rail);
        let feed = window.item(FEED);
        assert_eq!(SendMessageW(feed, 0x18b, 0, 0), 2); // LB_GETCOUNT
        for (language, names, addressed, unknown) in [
            ("en", true, "To: Ada,b@example.invalid", "<Unknown Recipient>"),
            ("fr", true, "À : Ada,b@example.invalid", "<Le destinataire est inconnu>"),
            ("fr", false, "À : a@example.invalid,b@example.invalid", "<Le destinataire est inconnu>"),
        ] {
            window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&[language]));
            if super::prefs::show_correspondent_names() != names {
                SendMessageW(window.hwnd, WM_COMMAND, usize::from(super::view::SHOW_NAMES), 0);
            }
            let rows = window.slot.rows.borrow();
            for (i, (subject, correspondent)) in [("Addressed", addressed), ("No destination", unknown)].into_iter().enumerate() {
                let paint = rows.paint_row(i);
                assert_eq!(String::from_utf16(paint.headline).unwrap(), subject);
                assert_eq!(String::from_utf16(paint.summary).unwrap(), correspondent);
                let len = SendMessageW(feed, 0x18a, i, 0); // LB_GETTEXTLEN
                assert!((1..512).contains(&len));
                let mut name = vec![0u16; len as usize + 1];
                assert_eq!(SendMessageW(feed, 0x189, i, name.as_mut_ptr() as isize), len); // LB_GETTEXT
                assert_eq!(String::from_utf16(&name[..len as usize]).unwrap(), format!("{subject}, {correspondent}"));
            }
        }
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        assert_eq!(window.text(SUBJECT), "Addressed");
        assert_eq!(window.text(SENDER), "Author");
        assert_eq!(window.text(SENDER_ADDRESS), "from@example.invalid");
    }
}

#[test]
fn settings_sender_order_reprojects_native_rows_without_reopening_the_reader() {
    use super::{locale::{menu_caption, Catalogs}, view::{SENDER_FIRST, SHOW_NAMES}};
    use crate::catalog::StockLabel;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        ALTER TABLE messages ADD COLUMN preview_type TEXT;
        UPDATE messages SET sender_list='team@example.invalid;' || char(1) || 'R&D',
            preview='Milestone',preview_type='text' WHERE id=10;
        WITH RECURSIVE ids(i) AS (VALUES(100) UNION ALL SELECT i+1 FROM ids WHERE i<170)
            INSERT INTO messages(id,folder_id,deleted,empty,date) SELECT i,1,0,0,1000 FROM ids;");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let root = w.hwnd;
        let dpi = GetDpiForWindow(root).max(96) as i32;
        assert_ne!(SetWindowPos(root, 0, -30000, -30000, 2200*dpi/96, 480*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        let feed = w.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        let key = w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!(key.id, 10);
        // A presentation toggle must not reload the mailbox (or replace its open reader).
        f.exec(c"UPDATE messages SET subject='New on disk' WHERE id=10;");
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 27, 0); // browse, don't open another reader
        SendMessageW(feed, LB_SETTOPINDEX, 23, 0);
        let settings = GetSubMenu(GetMenu(root), 1);
        let checked = |menu| {
            let state = GetMenuState(menu, u32::from(SENDER_FIRST), 0);
            assert_ne!(state, u32::MAX);
            state & 8 != 0
        };
        let names_checked = |menu| {
            let state = GetMenuState(menu, u32::from(SHOW_NAMES), 0);
            assert_ne!(state, u32::MAX);
            state & 8 != 0
        };
        assert!(names_checked(settings)); // stock default
        let name = |index| {
            let len = SendMessageW(feed, 0x18a, index, 0);
            assert!((1..512).contains(&len));
            let mut text = vec![0; len as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, index, text.as_mut_ptr() as isize), len);
            String::from_utf16(&text[..len as usize]).unwrap()
        };
        let toggle = || SendMessageW(root, WM_COMMAND, usize::from(SENDER_FIRST), 0);
        assert!(!checked(settings));
        for (language, first) in [("en", false), ("fr", true), ("en", false)] {
            let labels = Catalogs::resolve(&[language]);
            let fallback_subject = labels.no_subject;
            let prior = checked(settings);
            w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
            assert_eq!(checked(settings), prior); // relabel only; preserve the native check
            if first != prior { toggle(); }
            assert_eq!(checked(settings), first);
            assert_eq!(super::prefs::sender_first(), first);
            let mut caption = [0u16; 256];
            let n = GetMenuStringW(settings, u32::from(SENDER_FIRST), caption.as_mut_ptr(), 256, 0);
            assert!(n > 0);
            assert_eq!(String::from_utf16(&caption[..n as usize]).unwrap(),
                menu_caption(StockLabel::SenderAboveSubject.label(&[language]), 'a'));
            let n = GetMenuStringW(settings, u32::from(SHOW_NAMES), caption.as_mut_ptr(), 256, 0);
            assert!(n > 0);
            assert_eq!(String::from_utf16(&caption[..n as usize]).unwrap(),
                menu_caption(StockLabel::ShowCorrespondentNames.label(&[language]), 'n'));
            let (headline, lead) = if first { ("R&D", "Fixture subject") } else { ("Fixture subject", "R&D") };
            let rows = w.slot.rows.borrow();
            let paint = rows.paint_row(0);
            assert_eq!(String::from_utf16(paint.headline).unwrap(), headline);
            assert_eq!(String::from_utf16(paint.summary).unwrap(), format!("{lead} – Milestone"));
            assert!(name(0).starts_with(&format!("{headline}, {lead}, Milestone, ")));
            if first {
                assert_eq!(String::from_utf16(rows.paint_row(1).headline).unwrap(), StockLabel::UnknownSender.label(&[language]));
                assert_eq!(String::from_utf16(rows.paint_row(1).summary).unwrap(), fallback_subject);
            }
            drop(rows);
            assert_eq!(GetFocus(), feed);
            assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 27);
            assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 23);
            assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(), Some(key));
            assert_eq!(w.text(SUBJECT), "Fixture subject");
            assert_eq!(w.text(SENDER), "R&D");
            assert_eq!(w.text(SENDER_ADDRESS), "team@example.invalid");
            assert!(w.text(READER).contains("Fixture body."));
        }
        SendMessageW(root, WM_COMMAND, usize::from(SHOW_NAMES), 0);
        assert!(!names_checked(settings) && !checked(settings));
        assert!(name(0).starts_with("Fixture subject, team@example.invalid, Milestone"));
        toggle(); // the independent order now puts the address in the headline
        assert_eq!(String::from_utf16(w.slot.rows.borrow().paint_row(0).headline).unwrap(), "team@example.invalid");
        let prior = w.slot.rows.borrow().appearance;
        {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.change_appearance(crate::store::InboxAppearance { show_correspondent_names: true, ..prior },
                || Err("Correspondent preference refused".into()));
            assert_eq!(view.take_error().as_deref(), Some("Correspondent preference refused"));
        }
        assert!(!names_checked(settings) && checked(settings) && !super::prefs::show_correspondent_names());
        assert_eq!(w.slot.rows.borrow().appearance, prior);
        assert!(name(0).starts_with("team@example.invalid, Fixture subject, Milestone"));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 27);
        assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 23);
        assert_eq!(GetFocus(), feed);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(), Some(key));
        assert_eq!(w.text(SENDER), "R&D");
        assert_eq!(w.text(SUBJECT), "Fixture subject"); // no reread of changed source
        assert!(w.text(READER).contains("Fixture body."));
        drop(w);
        let reopened = Window::new(App::open(&f.path()));
        assert!(checked(GetSubMenu(GetMenu(reopened.hwnd), 1)));
        assert!(!names_checked(GetSubMenu(GetMenu(reopened.hwnd), 1)));
        let rows = reopened.slot.rows.borrow();
        assert_eq!(String::from_utf16(rows.paint_row(0).headline).unwrap(), "team@example.invalid");
        assert_eq!(String::from_utf16(rows.paint_row(0).summary).unwrap(), "New on disk – Milestone");
    }
}

#[test]
fn settings_preview_radio_reprojects_the_same_narrow_feed_and_restores_a_refused_choice() {
    use super::{locale::{menu_caption, Catalogs}, view::{PREVIEW_0, PREVIEW_MENU, SENDER_FIRST}};
    use crate::{catalog::StockLabel, store::{InboxAppearance, PreviewLines}};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        ALTER TABLE messages ADD COLUMN preview_type TEXT;
        UPDATE messages SET sender_list='crew@example.invalid;'||char(1)||'Crew',
            preview=replace(hex(zeroblob(32)), '00', 'Extended preview '), preview_type='text' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list,preview_type,preview)
            VALUES(12,1,'Sealed notice',0,0,2000,'post@example.invalid;'||char(1)||'Courier','encrypted','Not for display');
        WITH RECURSIVE ids(i) AS (VALUES(100) UNION ALL SELECT i+1 FROM ids WHERE i<170)
            INSERT INTO messages(id,folder_id,deleted,empty,date) SELECT i,1,0,0,1000 FROM ids;");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let root = w.hwnd;
        let feed = w.item(FEED);
        let menu_text = |menu, id| {
            let mut text = [0; 256];
            let n = GetMenuStringW(menu, id, text.as_mut_ptr(), 256, 0);
            assert!(n > 0);
            String::from_utf16(&text[..n as usize]).unwrap()
        };
        let radio = |hwnd, lines: u8| {
            let settings = GetSubMenu(GetMenu(hwnd), 1);
            let preview = (0..GetMenuItemCount(settings)).map(|i| GetSubMenu(settings, i))
                .find(|&m| m != 0 && GetMenuState(m, u32::from(PREVIEW_0), 0) != u32::MAX).unwrap();
            assert_eq!(GetMenuItemCount(preview), 7);
            for digit in 0u8..=6 {
                let id = u32::from(PREVIEW_0) + u32::from(digit);
                let state = GetMenuState(preview, id, 0);
                assert_ne!(state, u32::MAX);
                assert_eq!(state & 8 != 0, digit == lines);
                assert_eq!(menu_text(preview, id), digit.to_string());
            }
        };
        radio(root, 2); // fresh per-thread registry
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        SendMessageW(w.item(BACK), 0x00f5, 0, 0);
        assert!(w.visible(FEED));
        let key = w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!(key.id, 10);
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 27, 0);
        SendMessageW(feed, LB_SETTOPINDEX, 23, 0);
        SendMessageW(root, WM_COMMAND, usize::from(SENDER_FIRST), 0);
        let settings = GetSubMenu(GetMenu(root), 1);
        let name_at = |index| {
            let n = SendMessageW(feed, 0x18a, index, 0); // LB_GETTEXTLEN
            assert!((1..2048).contains(&n));
            let mut text = vec![0; n as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, index, text.as_mut_ptr() as isize), n);
            String::from_utf16(&text[..n as usize]).unwrap()
        };
        // Exercise both the owner-draw cache and the native LISTBOX string used for AX.
        let encrypted = |language, shown| {
            let marker = StockLabel::EncryptedPreview.label(&[language]);
            let rows = w.slot.rows.borrow();
            let row = rows.paint_row(1);
            assert_eq!(String::from_utf16(row.headline).unwrap(), "Courier");
            let summary = String::from_utf16(row.summary).unwrap();
            let name = name_at(1);
            if shown { assert_eq!(summary, format!("Sealed notice – {marker}")); }
            else { assert_eq!(summary, "Sealed notice"); }
            assert_eq!(name.contains(marker), shown);
            assert!(name.starts_with("Courier, Sealed notice"));
            assert!(!name.contains("Not for display"));
        };
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["en"]));
        encrypted("en", true);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        assert_eq!(menu_text(settings, u32::from(PREVIEW_MENU)), menu_caption(StockLabel::PreviewLines.label(&["fr"]), 'p'));
        encrypted("fr", true);
        let native_height = || SendMessageW(feed, 0x01a1, 0, 0); // LB_GETITEMHEIGHT
        let mut short = 0;
        for lines in [0u8, 6] {
            SendMessageW(root, WM_COMMAND, usize::from(PREVIEW_0) + usize::from(lines), 0);
            radio(root, lines);
            let appearance = w.slot.rows.borrow().appearance;
            assert!(appearance.sender_first);
            assert_eq!(super::prefs::preview_lines().get(), lines);
            if lines == 6 {
                // Inject only the failed write; use the actual transactional rebind,
                // restoring the previous taller rows and cursor before returning.
                let mut view = w.slot.view.borrow_mut();
                let v = view.as_mut().unwrap();
                v.change_appearance(InboxAppearance { preview_lines: PreviewLines::new(0).unwrap(), ..appearance },
                    || Err("Fixture registry write refused".into()));
                assert_eq!(v.take_error().as_deref(), Some("Fixture registry write refused"));
                radio(root, 6);
            }
            let rows = w.slot.rows.borrow();
            let paint = rows.paint_row(0);
            assert_eq!(paint.lines, i32::from(lines.max(1)));
            assert_eq!(String::from_utf16(paint.headline).unwrap(), "Crew");
            let summary = String::from_utf16(paint.summary).unwrap();
            let name = name_at(0);
            encrypted("fr", lines > 0);
            assert!(name.starts_with("Crew, Fixture subject, "));
            if lines == 0 {
                assert_eq!(summary, "Fixture subject"); // only the excerpt is hidden
                assert!(!name.contains("Extended preview"));
                short = native_height();
            } else {
                assert!(summary.starts_with("Fixture subject – Extended preview Extended preview"));
                assert!(name.contains("Extended preview Extended preview"));
                let tall = native_height();
                assert!(short > 0 && tall <= 255 && (tall > short || short == 255));
            }
            assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 27);
            assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 23);
            assert_eq!(GetFocus(), feed);
            assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(), Some(key));
            assert!(w.text(READER).contains("Fixture body."));
        }
        drop(w);
        let reopened = Window::new(App::open(&f.path()));
        radio(reopened.hwnd, 6);
        assert!(reopened.slot.rows.borrow().appearance.sender_first);
        assert_eq!(reopened.slot.rows.borrow().paint_row(0).lines, 6);
    }
}

unsafe fn feed_subjects(w: &Window) -> Vec<String> {
    let feed = w.item(FEED);
    (0..SendMessageW(feed, 0x18b, 0, 0)).map(|i| {
        let n = SendMessageW(feed, 0x18a, i as usize, 0);
        assert!((1..512).contains(&n));
        let mut text = vec![0; n as usize + 1];
        assert_eq!(SendMessageW(feed, 0x189, i as usize, text.as_mut_ptr() as isize), n);
        String::from_utf16(&text[..n as usize]).unwrap().split(", ").next().unwrap().to_owned()
    }).collect::<Vec<_>>()
}

#[test]
fn settings_date_order_changes_the_page_not_the_open_message_or_another_account() {
    use super::{locale::{menu_caption, mnemonic, Catalogs}, prefs, view::{ORDER_MENU, ORDER_LATEST, ORDER_EARLIEST, SORT_DATE, SORT_ARRIVAL}};
    use crate::{catalog::StockLabel, profile_path::inbox_order_pref_key, store::DateOrder::{LatestFirst, EarliestFirst}};
    let a = Fixture::new();
    let b = Fixture::new();
    let missing = Fixture::new();
    a.populate();
    b.populate();
    a.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES
        (18,1,'Tie 18',0,0,1700000100),(19,1,'Tie 19',0,0,1700000100),
        (22,1,'Oldest',0,0,1000),(28,1,'Newest',0,0,1800000000);");
    let ka = inbox_order_pref_key(&a.path()).unwrap();
    let kb = inbox_order_pref_key(&b.path()).unwrap();
    assert_ne!(ka, kb);
    unsafe {
        let subjects = feed_subjects;
        let settings = |w: &Window| GetSubMenu(GetMenu(w.hwnd), 1);
        let menu = |w: &Window| (0..GetMenuItemCount(settings(w))).map(|i| GetSubMenu(settings(w), i))
            .find(|&m| m != 0 && GetMenuState(m, u32::from(ORDER_LATEST), 0) != u32::MAX).unwrap();
        let checked = |w: &Window| [ORDER_LATEST, ORDER_EARLIEST].map(|id| {
            let flags = GetMenuState(menu(w), u32::from(id), 0);
            assert_ne!(flags, u32::MAX); flags & 8 != 0
        });
        let cmd = |w: &Window, id: u16| { SendMessageW(w.hwnd, WM_COMMAND, usize::from(id), 0); };
        let latest = ["Newest", "Tie 19", "Tie 18", "Fixture subject", "Oldest"];
        let early = ["Oldest", "Fixture subject", "Tie 19", "Tie 18", "Newest"];
        let app = App::open(&a.path());
        let has_subject = app.sort_field_available(crate::store::SortField::Subject);
        let w = Window::new(app);
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        SetWindowPos(w.hwnd, 0, -30000, -30000, 2200*dpi/96, 480*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE);
        assert_eq!(checked(&w), [true, false]);
        assert_eq!(subjects(&w), latest);
        assert_eq!(GetMenuState(menu(&w), SORT_ARRIVAL.into(), 0), u32::MAX);
        cmd(&w, SORT_ARRIVAL); // no separate native arrival column
        assert_eq!(subjects(&w), latest);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        for (m, id, caption) in [
            (settings(&w), ORDER_MENU, menu_caption((if has_subject {StockLabel::SortBy} else {StockLabel::SortDate}).label(&["fr"]), 'e')),
            (GetSubMenu(GetMenu(w.hwnd),0), 117, mnemonic(StockLabel::PreviousPage.label(&["fr"]), 'p')),
            (GetSubMenu(GetMenu(w.hwnd),0), 116, mnemonic(StockLabel::NextPage.label(&["fr"]), 'x')),
            (menu(&w), ORDER_LATEST, mnemonic(StockLabel::SortLatest.label(&["fr"]), 'l')),
            (menu(&w), ORDER_EARLIEST, mnemonic(StockLabel::SortEarliest.label(&["fr"]), 'e')),
        ] {
            let mut text = [0u16; 128];
            let n = GetMenuStringW(m, u32::from(id), text.as_mut_ptr(), 128, 0);
            assert!(n > 0); assert_eq!(String::from_utf16(&text[..n as usize]).unwrap(), caption);
        }
        let feed = w.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 3, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        let key = || w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        let initial = key();
        assert_eq!(initial.id, 10);
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 0, 0); // separately browsed "Newest"
        cmd(&w, ORDER_EARLIEST);
        assert!(w.visible(NOTICE));
        assert_eq!(w.text(NOTICE), StockLabel::SortEarliest.label(&["fr"]));
        assert_eq!(subjects(&w), early);
        assert_eq!(checked(&w), [false, true]);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 4);
        assert_eq!(GetFocus(), feed);
        let visit = key();
        assert_eq!(visit.id, initial.id);
        assert_ne!(visit.generation, initial.generation);
        w.await_body("Fixture body.");
        {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.change_sort(crate::store::InboxSort::default(), |k, sort| {
                assert_eq!((k, sort.order()), (ka.as_str(), LatestFirst));
                Err("Refused order write".into())
            });
            assert_eq!(view.take_error().as_deref(), Some("Refused order write"));
        }
        assert_eq!(key(), visit);
        assert!(!w.visible(NOTICE) && w.text(NOTICE).is_empty()); // no success notice on refused write
        cmd(&w, ORDER_EARLIEST); // already selected
        assert!(!w.visible(NOTICE) && key() == visit);
        assert_eq!(subjects(&w), early);
        assert_eq!(checked(&w), [false, true]);
        assert_eq!(prefs::inbox_sort(&ka).unwrap().order(), EarliestFirst);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 4);
        assert_eq!(GetFocus(), feed);
        cmd(&w, ORDER_LATEST);
        assert_eq!(subjects(&w), latest); // DESC id within ties in both directions
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        assert_eq!(key().id, 10);
        cmd(&w, ORDER_EARLIEST);
        drop(w);

        let reopened = Window::new(App::open(&a.path()));
        assert_eq!(checked(&reopened), [false, true]);
        assert_eq!(subjects(&reopened), early);
        assert!(!reopened.visible(NOTICE)); // passive saved-order restore
        drop(reopened);
        let mut other = App::open(&b.path());
        other.set_notice("Current account warning".into());
        let second = Window::new(other);
        assert_eq!(checked(&second), [true, false]); // same basename, different account
        assert_eq!(second.text(NOTICE), "Current account warning");
        cmd(&second, ORDER_EARLIEST);
        assert_eq!(checked(&second), [false, true]);
        assert_eq!(second.text(NOTICE), "Current account warning");
        drop(second);

        // No reader: A's sort is visible, then B commits its model order but
        // the actual listbox refuses a row. Its native error supersedes A.
        let second = Window::new(App::open(&b.path()));
        let sort = crate::store::InboxSort::default();
        {
            let mut slot = second.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.change_sort(sort, |_,_| Ok(()));
            assert!(view.take_error().is_none());
        }
        assert!(second.visible(NOTICE) && !second.text(NOTICE).is_empty());
        refuse_next_feed_row(second.item(FEED));
        {
            let mut slot = second.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.change_sort(sort.with_order(EarliestFirst), |_,_| Ok(()));
            assert_eq!(view.take_error().as_deref(), Some("Unable to display all messages."));
        }
        assert!(!second.visible(NOTICE) && second.text(NOTICE).is_empty());
        drop(second);

        let welcome = Window::new(App::open(&missing.path()));
        assert_ne!(GetMenuState(settings(&welcome), u32::from(ORDER_MENU), 0) & 3, 0);
        cmd(&welcome, ORDER_EARLIEST); // delivered while missing: not a preference write
        assert_eq!(checked(&welcome), [true, false]);
        welcome.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(a.path()))).unwrap();
        assert_eq!(GetMenuState(settings(&welcome), u32::from(ORDER_MENU), 0) & 3, 0);
        assert_eq!(checked(&welcome), [false, true]);
        assert_eq!(subjects(&welcome), early);
        drop(welcome);

        // The menu offers Arrival only when the account actually has a separate arrival column.
        a.exec(c"ALTER TABLE messages ADD COLUMN internal_date INTEGER;
            UPDATE messages SET internal_date=CASE id WHEN 10 THEN 900 WHEN 18 THEN 600 WHEN 19 THEN 600
              WHEN 22 THEN 300 WHEN 28 THEN 100 ELSE 0 END;");
        let w = Window::new(App::open(&a.path()));
        w.show_offscreen();
        SetWindowPos(w.hwnd, 0, -30000, -30000, 2200*dpi/96, 480*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        let fields = |w: &Window| [SORT_DATE, SORT_ARRIVAL].map(|id| {
            let state = GetMenuState(menu(w), id.into(), 0);
            assert_ne!(state, u32::MAX); state & 8 != 0
        });
        for (m,id,label,mn) in [
            (settings(&w), ORDER_MENU, StockLabel::SortBy, 'e'),
            (menu(&w), SORT_DATE, StockLabel::SortDate, 'd'),
            (menu(&w), SORT_ARRIVAL, StockLabel::SortArrival, 'a'),
        ] {
            let mut text = [0u16; 128];
            let n = GetMenuStringW(m,id.into(),text.as_mut_ptr(),128,0);
            assert!(n > 0);
            assert_eq!(String::from_utf16(&text[..n as usize]).unwrap(), menu_caption(label.label(&["fr"]),mn));
        }
        assert_eq!(fields(&w), [true,false]);
        assert_eq!(checked(&w), [false,true]); // retained prior account date direction
        let feed = w.item(FEED);
        let body = w.item(READER);
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open(); w.await_body("Fixture body.");
        SetFocus(feed);
        let sort_key = |hwnd, message, w_param, l_param| super::dispatch_feed_key(&w.slot,
            &Msg { hwnd, message, w_param, l_param, ..Default::default() });
        let arrival_latest = ["Fixture subject", "Tie 19", "Tie 18", "Oldest", "Newest"];
        let arrival_early = ["Newest", "Oldest", "Tie 19", "Tie 18", "Fixture subject"];

        // Dispatch translated characters through the actual list even if the executing
        // user has an IME enabled; keep the active reader independent of the highlight.
        let context = ImmAssociateContext(feed, 0);
        SendMessageW(feed, LB_SETCURSEL, 0, 0); // 'Oldest' (id 22), NOT the open reader id 10
        assert!(!sort_key(feed,WM_KEYDOWN,b'O' as usize,1));
        assert!(!sort_key(feed,0x102,b'O' as usize,1));
        assert!(!sort_key(feed,0x286,b'o' as usize,1));
        w.slot.picking_source.set(true);
        assert!(!sort_key(feed,0x102,b'o' as usize,1));
        w.slot.picking_source.set(false);
        EnableMenuItem(menu(&w), SORT_ARRIVAL.into(), 3);
        assert!(!sort_key(feed,0x102,b'o' as usize,1)); // current native option disabled
        cmd(&w, SORT_ARRIVAL); // queued command to disabled item isn't deliberate activation
        assert_eq!(fields(&w), [true,false]);
        EnableMenuItem(menu(&w), SORT_ARRIVAL.into(), 0);
        assert!(sort_key(feed,0x102,b'o' as usize,1));
        assert_eq!(w.text(NOTICE), StockLabel::SortLatest.label(&["fr"]));
        w.slot.view.borrow_mut().as_mut().unwrap().expire_sort_notice(Instant::now()+Duration::from_secs(60));
        assert!(!w.visible(NOTICE));
        assert!(sort_key(feed,0x102,b'o' as usize,1 | (1<<30)));
        assert!(!w.visible(NOTICE)); // consumed repeat didn't publish again
        assert_eq!(subjects(&w), arrival_latest); // only one advance
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),3);
        assert_eq!(prefs::inbox_sort(&ka).unwrap().field(),crate::store::SortField::Arrival);
        assert_eq!(fields(&w), [false,true]);
        assert_eq!(checked(&w), [true,false]); // Arrival has its own initial direction
        assert_eq!(GetFocus(), feed);
        w.await_body("Fixture body.");
        SetFocus(body);
        for letter in [b'i',b'o'] {
            assert!(!sort_key(body,0x102,usize::from(letter),1));
            assert!(!super::dispatch_reader_key(&w.slot,&Msg {hwnd:body,message:0x102,
                w_param:usize::from(letter),l_param:1,..Default::default()})); // not rerouted as a reader shortcut
        }
        SetFocus(feed);
        assert!(!sort_key(feed,WM_KEYDOWN,b'I' as usize,1)); // only a translated lowercase i
        assert!(!sort_key(feed,0x102,b'I' as usize,1));
        assert!(!sort_key(feed,0x102,b'i' as usize,1 | (1<<29))); // Alt context
        assert!(!sort_key(feed,0x286,b'i' as usize,1)); // WM_IME_CHAR, not ordinary input
        w.slot.picking_source.set(true);
        assert!(!sort_key(feed,0x102,b'i' as usize,1));
        w.slot.picking_source.set(false);
        assert_eq!(subjects(&w), arrival_latest);

        assert!(sort_key(feed,0x102,b'i' as usize,1));
        assert_eq!(w.text(NOTICE), StockLabel::SortEarliest.label(&["fr"]));
        assert!(sort_key(feed,0x102,b'i' as usize,1 | (1<<30)));
        ImmAssociateContext(feed, context);
        assert_eq!(subjects(&w), arrival_early); // one reversal; tie IDs still DESC
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),1);
        assert_eq!(prefs::inbox_sort(&ka).unwrap().order(),EarliestFirst);
        assert_eq!(checked(&w), [false,true]);
        assert_eq!(GetFocus(),feed);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, 10);
        cmd(&w, SORT_DATE);
        assert_eq!(subjects(&w), early); // Date kept its own direction
        cmd(&w, SORT_DATE); // deliberate stock reselect reverses the active field
        assert_eq!(subjects(&w), latest);
        cmd(&w, SORT_ARRIVAL);
        assert_eq!(subjects(&w), arrival_early); // switching back doesn't reverse
        drop(w);
        let w = Window::new(App::open(&a.path()));
        assert_eq!(fields(&w), [false,true]);
        assert_eq!(checked(&w), [false,true]);
        assert_eq!(subjects(&w), arrival_early);
        drop(w);

        // A broken preference cannot strand a usable selected (or startup) mailbox.
        prefs::fixture_invalid_dword(&kb);
        for from_picker in [true, false] {
            let w = if from_picker {
                let w = Window::new(App::open(&missing.path()));
                w.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(b.path()))).unwrap();
                w
            } else { Window::new(App::open(&b.path())) };
            let error = w.slot.view.borrow_mut().as_mut().unwrap().take_error();
            assert_eq!(error.as_deref(), Some("Unrecognized message order preference."));
            assert!(prefs::inbox_sort(&kb).is_err());
            assert_eq!(checked(&w), [true, false]);
            assert_eq!(subjects(&w), ["Fixture subject"]);
        }
    }
}

#[test]
fn sender_sort_uses_the_displayed_names_and_locale_and_keeps_the_actual_reader() {
    use super::{locale::Catalogs, prefs, view::{SORT_DATE,SORT_SUBJECT,SORT_SENDER,SENDER_ALPHA,SENDER_REVERSE,SHOW_NAMES}};
    use crate::store::{InboxAppearance,InboxSort,SortField};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET date=50,sender_list='a@example.invalid;'||char(1)||'Zulu';
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list) VALUES
        (12,1,'Bridge',0,0,100,'z@example.invalid;'||char(1)||'Alpha'),(13,1,'Missing',0,0,20,NULL);");
    prefs::save_correspondent_names(true).unwrap();
    let key = crate::profile_path::inbox_order_pref_key(&f.path()).unwrap();
    let app = App::open(&f.path());
    let comparator = app.sort_field_available(SortField::Subject);
    unsafe {
        let w = Window::new(app);
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        SetWindowPos(w.hwnd,0,-30000,-30000,1800*dpi/96,520*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
        let sort_menu = |root| {
            let settings = GetSubMenu(GetMenu(root),1);
            (0..GetMenuItemCount(settings)).map(|p|GetSubMenu(settings,p)).find(|&h| h!=0 &&
                [SORT_DATE, super::view::ORDER_LATEST].iter().any(|&id| GetMenuState(h,id.into(),0)!=u32::MAX)).unwrap()
        };
        let position = |h,id:u16| (0..GetMenuItemCount(h)).find(|&p|GetMenuItemID(h,p)==u32::from(id)).unwrap() as usize;
        let activate = |h,id| { SendMessageW(w.hwnd,0x126,position(h,id),h); };
        let checked = |h,id:u16| { let state = GetMenuState(h,id.into(),0); state != u32::MAX && state & 8 != 0 };
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["en"]));
        let old = sort_menu(w.hwnd);
        assert_eq!(GetMenuState(old,SORT_SENDER.into(),0)!=u32::MAX,comparator);
        if !comparator { return; } // stock case comparator not available on every Windows version
        assert_eq!(position(old,SORT_SENDER),position(old,SORT_SUBJECT)+1);
        let feed = w.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,1,0); SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
        w.await_body("Fixture body.");
        SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,0,0); // highlight Bridge independently of the open reader
        activate(old,SORT_SENDER);
        let sender = InboxSort::default().choose(SortField::Sender);
        assert_eq!(prefs::inbox_sort(&key).unwrap(),sender);
        assert_eq!(feed_subjects(&w),["Missing","Bridge","Fixture subject"]);
        assert!(checked(sort_menu(w.hwnd),SENDER_ALPHA));
        let visit = || w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!(visit().id,10);
        w.await_body("Fixture body.");
        let prior = w.slot.rows.borrow().appearance;
        let drawn = visit();
        {
            let mut slot = w.slot.view.borrow_mut();
            let v = slot.as_mut().unwrap();
            v.change_appearance(InboxAppearance {show_correspondent_names:false,..prior},|| Err("Refused test write.".into()));
            assert_eq!(v.take_error().as_deref(),Some("Refused test write."));
        }
        assert_eq!(visit(),drawn); assert!(prefs::show_correspondent_names());
        assert!(checked(GetSubMenu(GetMenu(w.hwnd),1),SHOW_NAMES));
        assert_eq!(w.slot.rows.borrow().appearance,prior);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),1); assert_eq!(GetFocus(),feed);
        assert_eq!(feed_subjects(&w),["Missing","Bridge","Fixture subject"]);
        let (settings,pos) = menu_leaf(w.hwnd,SHOW_NAMES);
        SendMessageW(w.hwnd,0x126,pos,settings);
        assert!(!prefs::show_correspondent_names()); assert!(!checked(settings,SHOW_NAMES));
        assert_eq!(feed_subjects(&w),["Missing","Fixture subject","Bridge"]);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),2); assert_eq!(visit().id,10);
        let mut labels = Catalogs::resolve(&["fr"]);
        labels.unknown_sender = "zzzz locale discriminator"; // beyond both mailbox keys; not a label used in production
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
        assert_eq!(feed_subjects(&w),["Fixture subject","Bridge","Missing"]);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),1); assert_eq!(visit().id,10);
        w.await_body("Fixture body."); assert_eq!(GetFocus(),feed);
        let shown = sort_menu(w.hwnd);
        activate(shown,SENDER_REVERSE);
        assert_eq!(feed_subjects(&w),["Missing","Bridge","Fixture subject"]);
        let reverse = sender.with_order(crate::store::DateOrder::EarliestFirst);
        assert_eq!(prefs::inbox_sort(&key).unwrap(),reverse);
        // Genuine system locale on reopen, same saved names-off projection.
        let restored = Window::new(App::open(&f.path()));
        assert!(checked(sort_menu(restored.hwnd),SENDER_REVERSE));
        assert!(!restored.slot.rows.borrow().appearance.show_correspondent_names);
        assert_eq!(feed_subjects(&restored).into_iter().filter(|s| s != "Missing").collect::<Vec<_>>(),
            ["Bridge","Fixture subject"]);
        let rail = w.item(RAIL);
        SendMessageW(rail,LB_SETCURSEL,1,0);
        let retired = sort_menu(w.hwnd);
        let reverse_pos = position(retired,SENDER_REVERSE);
        SendMessageW(w.hwnd,feed::ACTIVATE,1,GetWindowLongPtrW(rail,GWLP_USERDATA));
        assert_eq!(GetMenuState(sort_menu(w.hwnd),SORT_SENDER.into(),0),u32::MAX);
        SendMessageW(w.hwnd,0x126,reverse_pos,retired);
        assert_eq!(prefs::inbox_sort(&key).unwrap(),reverse);
    }
}

#[test]
fn attachment_sort_binds_the_physical_count_and_restores_the_wide_preference() {
    use super::{locale::{Catalogs,menu_caption,mnemonic}, prefs, view::{
        SORT_DATE,SORT_UNREAD,SORT_ATTACHMENT,ATTACHED_FIRST,UNATTACHED_FIRST,ORDER_EARLIEST,UNREAD_LAST}};
    use crate::{catalog::StockLabel,store::{DateOrder::EarliestFirst,InboxSort,SortField}};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        ALTER TABLE messages ADD COLUMN attachment_count INTEGER;
        UPDATE messages SET date=2000,read=1,attachment_count=0;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read,attachment_count) VALUES
        (20,1,'Count one',0,0,400,0,1),(21,1,'Count two',0,0,400,1,2),
        (22,1,'Missing count',0,0,50,1,NULL),(23,1,'Plain',0,0,5000,0,0);");
    let key = crate::profile_path::inbox_order_pref_key(&f.path()).unwrap();
    let prior = InboxSort::default().with_order(EarliestFirst).choose(SortField::Unread)
        .with_order(EarliestFirst).choose(SortField::Date);
    assert!(prior.encode() < 64);
    prefs::save_inbox_sort(&key,prior).unwrap();
    let matching = prior.choose(SortField::Attachment);
    let reverse = matching.with_order(EarliestFirst);
    let missing = Fixture::new();
    unsafe {
        let menu = |w:&Window| {
            let settings = GetSubMenu(GetMenu(w.hwnd),1);
            (0..GetMenuItemCount(settings)).map(|i|GetSubMenu(settings,i))
                .find(|&h| h != 0 && GetMenuState(h,SORT_DATE.into(),0) != u32::MAX).unwrap()
        };
        let pos = |h,id:u16| (0..GetMenuItemCount(h)).find(|&p|GetMenuItemID(h,p)==u32::from(id)).unwrap() as usize;
        let checked = |h,id:u16| { let state=GetMenuState(h,id.into(),0); state != u32::MAX && state & 8 != 0 };
        let caption = |h,id:u16| {
            let mut text = [0u16;128];
            let n = GetMenuStringW(h,id.into(),text.as_mut_ptr(),128,0);
            assert!(n>0); String::from_utf16(&text[..n as usize]).unwrap()
        };
        let w = Window::new(App::open(&missing.path()));
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        SetWindowPos(w.hwnd,0,-30000,-30000,2200*dpi/96,480*dpi/96,SWP_NOZORDER|SWP_NOACTIVATE);
        w.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(f.path()))).unwrap();
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        let initial = menu(&w);
        assert!(checked(initial,ORDER_EARLIEST));
        assert_eq!(pos(initial,SORT_ATTACHMENT),pos(initial,SORT_UNREAD)+1);
        assert_eq!(caption(initial,SORT_ATTACHMENT),menu_caption(StockLabel::SortAttachment.label(&["fr"]),'t'));
        let feed = w.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,3,0);
        SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body.");
        SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,0,0); // browse id 22, reader stays id 10
        SendMessageW(w.hwnd,0x126,pos(initial,SORT_ATTACHMENT),initial);
        let h = menu(&w);
        assert_ne!(h,initial);
        assert!(checked(h,SORT_ATTACHMENT) && checked(h,ATTACHED_FIRST));
        assert_eq!(caption(h,ATTACHED_FIRST),mnemonic(StockLabel::SortAttachmentsFirst.label(&["fr"]),'w'));
        assert_eq!(caption(h,UNATTACHED_FIRST),mnemonic(StockLabel::SortAttachmentsLast.label(&["fr"]),'o'));
        assert_eq!(feed_subjects(&w),["Count two","Count one","Missing count","Fixture subject","Plain"]);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),2);
        assert!(matching.encode() > 255);
        assert_eq!(prefs::inbox_sort(&key).unwrap(),matching);
        SendMessageW(w.hwnd,0x126,pos(h,UNATTACHED_FIRST),initial); // retired date directions
        assert!(checked(h,ATTACHED_FIRST));
        let ime = ImmAssociateContext(feed,0);
        assert!(super::dispatch_feed_key(&w.slot,&Msg { hwnd:feed,message:0x102,w_param:b'i' as usize,l_param:1,..Default::default() }));
        ImmAssociateContext(feed,ime);
        let without_first = ["Missing count","Fixture subject","Plain","Count two","Count one"];
        assert_eq!(prefs::inbox_sort(&key).unwrap(),reverse);
        assert_eq!(feed_subjects(&w),without_first);
        assert!(checked(h,UNATTACHED_FIRST));
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),0);
        assert_eq!(GetFocus(),feed);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,10);
        w.await_body("Fixture body.");
        drop(w);

        let w = Window::new(App::open(&f.path()));
        let was = menu(&w);
        assert!(checked(was,SORT_ATTACHMENT) && checked(was,UNATTACHED_FIRST));
        assert_eq!(feed_subjects(&w),without_first);
        let stale = pos(was,ATTACHED_FIRST);
        f.exec(c"ALTER TABLE messages RENAME COLUMN attachment_count TO unknown_count;");
        let (mail,p) = menu_leaf(w.hwnd,REFRESH as u16);
        SendMessageW(w.hwnd,0x126,p,mail);
        let now = menu(&w);
        assert_ne!(was,now);
        assert_eq!(GetMenuState(now,SORT_ATTACHMENT.into(),0),u32::MAX);
        assert!(checked(now,SORT_DATE) && checked(now,ORDER_EARLIEST));
        SendMessageW(w.hwnd,0x126,stale,was);
        assert_eq!(prefs::inbox_sort(&key).unwrap(),reverse); // fallback never rewrites the account
        SendMessageW(w.hwnd,0x126,pos(now,SORT_UNREAD),now);
        assert!(checked(menu(&w),UNREAD_LAST)); // original direction survived the wider codec
    }
}

#[test]
fn inbox_flag_sorts_follow_actual_columns_and_cannot_accept_a_withdrawn_direction() {
    use crate::catalog::SortFieldLabels as _;
    use super::{locale::{menu_caption, mnemonic, Catalogs}, view::{
        ORDER_LATEST, ORDER_EARLIEST, SORT_DATE, SORT_ARRIVAL, SORT_SUBJECT, SORT_STARRED, SORT_UNREAD,
        STAR_FIRST, STAR_LAST, UNREAD_FIRST, UNREAD_LAST}};
    use crate::catalog::StockLabel;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        UPDATE messages SET read=1, date=1000;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read) VALUES
          (18,1,'U',0,0,3000,0),(19,1,'R',0,0,3000,1),
          (20,1,'Both',0,0,2000,0),(21,1,'Star',0,0,1000,1);
        ALTER TABLE messages ADD COLUMN uid TEXT;
        UPDATE messages SET uid='fixture-'||id;");
    unsafe {
        let menu = |w: &Window| {
            let settings = GetSubMenu(GetMenu(w.hwnd), 1);
            (0..GetMenuItemCount(settings)).map(|i| GetSubMenu(settings,i))
                .find(|&h| h != 0 && GetMenuState(h,SORT_DATE.into(),0) != u32::MAX).unwrap()
        };
        let ids = |h| (0..GetMenuItemCount(h)).map(|pos| GetMenuItemID(h,pos) as u16).collect::<Vec<_>>();
        let command = |w: &Window,id: u16| { SendMessageW(w.hwnd, WM_COMMAND, id.into(), 0); };
        let caption = |h,id: u16| {
            let mut buf = [0u16;128];
            let n = GetMenuStringW(h,id.into(),buf.as_mut_ptr(),128,0);
            assert!(n > 0); String::from_utf16(&buf[..n as usize]).unwrap()
        };
        let checked = |h,id: u16| {
            let state = GetMenuState(h,id.into(),0); assert_ne!(state,u32::MAX); state & 8 != 0
        };
        let app = App::open(&f.path());
        let has_subject = app.sort_field_available(crate::store::SortField::Subject);
        let expected = |ids:&[u16]| ids.iter().copied().filter(|&id| id != SORT_SUBJECT || has_subject).collect::<Vec<_>>();
        let w = Window::new(app);
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        SetWindowPos(w.hwnd, 0, -30000, -30000, 2200*dpi/96, 480*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        let h = menu(&w);
        assert_eq!(ids(h),expected(&[SORT_DATE, SORT_SUBJECT, SORT_UNREAD, ORDER_LATEST, ORDER_EARLIEST]));
        if has_subject {
            assert_eq!(caption(h,SORT_SUBJECT),menu_caption(crate::store::SortField::Subject.label().label(&["fr"]),'b'));
        }
        assert_eq!(caption(h,SORT_UNREAD), menu_caption(StockLabel::SortUnread.label(&["fr"]),'r'));
        command(&w,SORT_STARRED); command(&w,SORT_ARRIVAL); // neither backed by an original column
        assert!(checked(h,SORT_DATE));
        let feed = w.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,4,0); // open retained original id=10
        SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body.");
        SetFocus(feed);
        SendMessageW(feed,LB_SETCURSEL,0,0); // independent browse id=19
        command(&w,SORT_UNREAD);
        let h = menu(&w);
        let unread_first = ["U","Both","R","Star","Fixture subject"];
        assert_eq!(feed_subjects(&w),unread_first);
        assert_eq!(ids(h),expected(&[SORT_DATE,SORT_SUBJECT,SORT_UNREAD,UNREAD_FIRST,UNREAD_LAST]));
        assert!(checked(h,UNREAD_FIRST) && checked(h,SORT_UNREAD));
        assert_eq!(caption(h,UNREAD_FIRST),mnemonic(StockLabel::SortUnreadFirst.label(&["fr"]),'u'));
        assert_eq!(caption(h,UNREAD_LAST),mnemonic(StockLabel::SortUnreadLast.label(&["fr"]),'f'));
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),2);
        assert_eq!(GetFocus(),feed);
        let context = ImmAssociateContext(feed,0); // this fixture's list only
        assert!(super::dispatch_feed_key(&w.slot,&Msg {hwnd:feed,message:0x102,w_param:b'i' as usize,l_param:1,..Default::default()}));
        ImmAssociateContext(feed,context);
        let unread_last = ["R","Star","Fixture subject","U","Both"];
        assert_eq!(feed_subjects(&w),unread_last);
        assert!(checked(h,UNREAD_LAST));
        w.await_body("Fixture body.");
        f.exec(c"ALTER TABLE messages ADD COLUMN flagged INTEGER;
            UPDATE messages SET flagged=CASE WHEN id IN (20,21) THEN 1 ELSE 0 END;");
        command(&w,REFRESH as u16);
        assert_ne!(menu(&w),h); // Star inserted before Read/unread: retire old native positions
        let h = menu(&w);
        assert_eq!(ids(h),expected(&[SORT_DATE,SORT_SUBJECT,SORT_STARRED,SORT_UNREAD,UNREAD_FIRST,UNREAD_LAST]));
        // Star appears BEFORE Read/unread in the popup but AFTER it in the stock 'o' cycle.
        let context = ImmAssociateContext(feed,0);
        assert!(super::dispatch_feed_key(&w.slot,&Msg {hwnd:feed,message:0x102,w_param:b'o'.into(),l_param:1,..Default::default()}));
        ImmAssociateContext(feed,context);
        let h = menu(&w);
        let starred_first = ["Both","Star","R","U","Fixture subject"];
        assert_eq!(feed_subjects(&w),starred_first);
        assert_eq!(caption(h,SORT_STARRED),menu_caption(StockLabel::SortStarred.label(&["fr"]),'s'));
        assert_eq!(caption(h,STAR_FIRST),mnemonic(StockLabel::SortStarredFirst.label(&["fr"]),'f'));
        assert_eq!(caption(h,STAR_LAST),mnemonic(StockLabel::SortStarredLast.label(&["fr"]),'u'));
        command(&w,UNREAD_LAST); // old native direction may not change the newly displayed field
        assert!(checked(h,STAR_FIRST));
        command(&w,STAR_LAST);
        let starred_last = ["R","U","Fixture subject","Both","Star"];
        assert_eq!(feed_subjects(&w),starred_last);
        assert_eq!(GetFocus(),feed);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,10);
        w.await_body("Fixture body.");
        drop(w);

        let w = Window::new(App::open(&f.path()));
        let h = menu(&w);
        assert!(checked(h,SORT_STARRED) && checked(h,STAR_LAST)); // native restore; not a global direction
        assert_eq!(feed_subjects(&w),starred_last);
        f.exec(c"ALTER TABLE messages RENAME COLUMN flagged TO retired_flag;");
        command(&w,REFRESH as u16);
        let h = menu(&w);
        assert_eq!(ids(h),expected(&[SORT_DATE,SORT_SUBJECT,SORT_UNREAD,ORDER_LATEST,ORDER_EARLIEST]));
        command(&w,SORT_STARRED); command(&w,STAR_LAST);
        assert!(checked(h,SORT_DATE) && checked(h,ORDER_LATEST));
        command(&w,ORDER_EARLIEST);
        command(&w,SORT_UNREAD);
        let h = menu(&w);
        assert!(checked(h,SORT_UNREAD) && checked(h,UNREAD_LAST));
        let unread_last_early_date = ["Star","Fixture subject","R","Both","U"];
        assert_eq!(feed_subjects(&w),unread_last_early_date); // remembered Date secondary and id DESC

        w.show_offscreen();
        SetWindowPos(w.hwnd,0,-30000,-30000,2200*dpi/96,480*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
        let feed = w.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,1,0); // id 10, pinned as read
        SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open(); w.await_body("Fixture body.");
        f.exec(c"UPDATE messages SET read=0 WHERE id=10;");
        command(&w,REFRESH as u16);
        assert_eq!(feed_subjects(&w),unread_last_early_date); // refresh preserves the open reader's group
        w.await_body("Fixture body.");
        let body = w.item(READER);
        SetFocus(body);
        assert!(super::dispatch_back(&w.slot,w.hwnd,&Msg { hwnd:body, message:WM_KEYDOWN, w_param:0x1b, ..Default::default() }));
        assert_eq!(feed_subjects(&w),["Star","R","Fixture subject","Both","U"]);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),2); // id 10 moved; old index now belongs to id 19
        assert_eq!(GetFocus(),feed);
        assert!(w.slot.view.borrow().as_ref().unwrap().header_key().is_none());
        drop(w);
        for next_key in [false,true] {
            f.exec(c"UPDATE messages SET read=0 WHERE id=10;");
            let w = Window::new(App::open(&f.path()));
            let feed = w.item(FEED);
            let body = w.item(READER);
            w.show_offscreen();
            SetWindowPos(w.hwnd,0,-30000,-30000,2200*dpi/96,480*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
            let activate = |index| {
                SetFocus(feed);
                SendMessageW(feed,LB_SETCURSEL,index,0);
                SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
            };
            activate(2); w.await_body("Fixture body."); // first visited id 10, now unread
            f.exec(c"UPDATE messages SET read=1 WHERE id=10;");
            command(&w,REFRESH as u16);
            assert_eq!(feed_subjects(&w),["Star","R","Fixture subject","Both","U"]);
            let bound = GetWindowLongPtrW(feed,GWLP_USERDATA);
            activate(3); activate(0); // two additional distinct visits; no rebind
            assert_eq!(GetWindowLongPtrW(feed,GWLP_USERDATA),bound);
            if next_key {
                SetFocus(body);
                assert!(super::dispatch_reader_key(&w.slot,&Msg {hwnd:body,message:0x102,w_param:b'n'.into(),..Default::default()}));
                assert_eq!(GetFocus(),body);
            } else { activate(1); assert_eq!(GetFocus(),feed); }
            // Visiting id 19 evicted the now-read oldest remembered id 10.
            assert_eq!(feed_subjects(&w),unread_last_early_date);
            assert_ne!(GetWindowLongPtrW(feed,GWLP_USERDATA),bound);
            assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,19);
            assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),2);
        }
    }
}

#[test]
fn date_order_recovers_a_browse_only_highlight_beyond_the_new_first_page() {
    use super::view::{ORDER_EARLIEST,ORDER_LATEST,SORT_SUBJECT};
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE seq(i) AS (VALUES(100) UNION ALL SELECT i+1 FROM seq WHERE i<603)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) SELECT i,1,'Older row',0,0,i FROM seq;");
    unsafe {
        let app = App::open(&f.path());
        let has_subject = app.sort_field_available(crate::store::SortField::Subject);
        let w = Window::new(app);
        w.show_offscreen();
        let feed = w.item(FEED);
        assert_eq!(SendMessageW(feed, 0x18b, 0, 0), 500);
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 0, 0); // select latest id=10, don't open
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        let mut stale = Msg::default();
        assert_ne!(PeekMessageW(&mut stale, w.hwnd, super::feed::ACTIVATE, super::feed::ACTIVATE, 1), 0);
        SendMessageW(w.hwnd, WM_COMMAND, usize::from(ORDER_EARLIEST), 0);
        DispatchMessageW(&stale); // the old LISTBOX index publication cannot open a reader
        assert!(w.slot.view.borrow().as_ref().unwrap().header_key().is_none());
        assert_eq!(GetFocus(), feed);
        let i = SendMessageW(feed, LB_GETCURSEL, 0, 0);
        assert!(i >= 0);
        let n = SendMessageW(feed, 0x18a, i as usize, 0);
        assert!((1..512).contains(&n));
        let mut text = vec![0; n as usize + 1];
        assert_eq!(SendMessageW(feed, 0x189, i as usize, text.as_mut_ptr() as isize), n);
        assert!(String::from_utf16(&text[..n as usize]).unwrap().starts_with("Fixture subject"));
        let mail = GetSubMenu(GetMenu(w.hwnd), 0);
        assert_ne!(GetMenuState(mail, 116, 0) & 3, 0); // newest anchor is on the LAST ascending page
        assert_eq!(GetMenuState(mail, 117, 0) & 3, 0);
        SendMessageW(w.hwnd, WM_COMMAND, 117, 0); // Previous page, independent of field direction
        assert_eq!(SendMessageW(feed, 0x18b, 0, 0), 500);
        assert_eq!(GetMenuState(mail,116,0) & 3,0);
        SendMessageW(w.hwnd,WM_COMMAND,116,0); // Next returns to the remaining ascending rows
        assert!(feed_subjects(&w).contains(&String::from("Fixture subject")));
        assert!(w.slot.view.borrow().as_ref().unwrap().header_key().is_none());

        let previous = feed_subjects(&w);
        SendMessageW(w.hwnd,WM_COMMAND,SORT_SUBJECT.into(),0);
        if !has_subject {
            assert_eq!(feed_subjects(&w),previous); // no fallback guess on Windows without system ICU
            SendMessageW(w.hwnd,WM_COMMAND,ORDER_LATEST.into(),0);
        }
        // Hold this window's already-read body event while another writer
        // moves the published boundary (Subject when supported, otherwise Date).
        assert_eq!(feed_subjects(&w)[0],"Fixture subject");
        SendMessageW(feed,LB_SETCURSEL,0,0);
        SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
        let mut ready = w.take_post(body::READY);
        let visit = w.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!(visit.id,10);
        let body = w.item(READER);
        SetFocus(body);
        SendMessageW(feed,LB_SETCURSEL,8,0); // independently browsed row; don't replace by id 10
        let epoch = GetWindowLongPtrW(feed,GWLP_USERDATA);
        let rows = feed_subjects(&w);
        assert_eq!(rows.len(),500);
        let states = || [116,117].map(|id| GetMenuState(mail,id,0));
        let before = states();
        assert_eq!(before[0] & 3,0);
        f.exec(if has_subject { c"UPDATE messages SET subject='Moved boundary' WHERE id=598;" }
            else { c"UPDATE messages SET date=-2 WHERE id=105;" });
        SendMessageW(w.hwnd,WM_COMMAND,116,0);
        assert!(w.visible(READER) && w.visible(BACK) && !w.visible(FEED));
        assert!(w.visible(NOTICE));
        assert_eq!(w.text(NOTICE),"The mailbox changed. Refresh the message list.");
        assert_eq!(GetFocus(),body);
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(),Some(visit));
        assert_eq!(GetWindowLongPtrW(feed,GWLP_USERDATA),epoch);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),8);
        assert_eq!(feed_subjects(&w),rows);
        assert_eq!(states(),before);
        DispatchMessageW(&mut ready);
        assert!(w.text(READER).contains("Fixture body.")); // the refused navigation didn't cancel the request
        assert_eq!(w.text(NOTICE),"The mailbox changed. Refresh the message list.");
        assert_eq!(GetFocus(),body);
    }
}

#[test]
fn auto_select_folder_menu_binds_real_ids_only_and_changes_future_visits() {
    use super::{locale::{menu_caption, Catalogs}, prefs};
    const BY_POS: u32 = 0x400;
    const INIT_POPUP: u32 = 0x117;
    const MENUCOMMAND: u32 = 0x126;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        UPDATE folders SET name='D&esk' WHERE id=2;
        INSERT INTO folders VALUES(3,'D&esk','other-desk',1,'regular',0),
          (4,'Hidden','hidden',0,'regular',0),(5,'Local','local',1,'regular',1),
          (6,'Outgoing',NULL,1,'outbox',1);
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES
          (20,2,'Wrong same-caption folder',0,0,1000),
          (30,3,'Expected first',0,0,1000),(31,3,'Expected last',0,0,2000);");
    let app = App::open(&f.path());
    let key = app.startup_folder_pref_key().unwrap();
    let date_key = app.inbox_order_pref_key().unwrap();
    let positions: Vec<_> = app.folders.iter().filter(|r| r.can_set_startup_folder()).map(|r| r.id).collect();
    assert_eq!(positions.len(), 3);
    let pos = |id| positions.iter().position(|&wanted| wanted == id).unwrap()+1;
    let copy = Fixture::new();
    let missing = Fixture::new();
    std::fs::copy(f.path(), copy.path()).unwrap(); // identical IDs/titles, independent file
    unsafe {
        let labels = Catalogs::current();
        let caption = |menu, i: i32| {
            let mut text = [0; 256];
            let n = GetMenuStringW(menu, i as u32, text.as_mut_ptr(), 256, BY_POS);
            assert!(n > 0); String::from_utf16(&text[..n as usize]).unwrap()
        };
        let entry = |w: &Window| {
            let settings = GetSubMenu(GetMenu(w.hwnd), 1);
            let title = menu_caption(labels.auto_folder, 'u');
            let i = (0..GetMenuItemCount(settings)).find(|&i| {
                GetSubMenu(settings, i) != 0 && caption(settings, i) == title
            }).unwrap();
            (GetSubMenu(settings, i), GetMenuState(settings, i as u32, BY_POS))
        };
        let popup = |w: &Window| {
            // Same parent preparation as WM_INITMENUPOPUP(Settings), without reading
            // unrelated OS service state. The submenu itself uses the real window proc.
            w.slot.view.borrow_mut().as_mut().unwrap().prepare_startup_menu();
            let (h, state) = entry(w);
            assert_eq!(state & 3, 0);
            SendMessageW(w.hwnd, INIT_POPUP, h as usize, 0);
            h
        };
        let choose = |w: &Window, h, i| { SendMessageW(w.hwnd, MENUCOMMAND, i, h); };
        let first = |w: &Window| {
            let feed = w.item(FEED);
            let n = SendMessageW(feed, 0x18a, 0, 0);
            assert!((1..512).contains(&n)); let mut buf = vec![0; n as usize+1];
            assert_eq!(SendMessageW(feed, 0x189, 0, buf.as_mut_ptr() as isize), n);
            String::from_utf16(&buf[..n as usize]).unwrap()
        };
        let w = Window::new(app);
        w.show_offscreen();
        let feed = w.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        let reader = w.slot.view.borrow().as_ref().unwrap().header_key();
        let focus = GetFocus();
        let h = popup(&w);
        assert_eq!(GetMenuItemCount(h), 4); // no hidden, local-only, or outgoing option
        assert_eq!(caption(h, 0), menu_caption(labels.no_folder, 'n'));
        assert_eq!(caption(h, pos(2) as i32), "D&&esk");
        assert_eq!(caption(h, pos(3) as i32), "D&&esk");
        assert_ne!(GetMenuState(h, 0, BY_POS) & 8, 0);
        choose(&w,h,pos(3));
        let token = prefs::startup_folder(&key).unwrap().unwrap();
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key(), reader);
        assert_eq!(GetFocus(), focus);
        assert!(w.text(READER).contains("Fixture body."));
        assert!(first(&w).starts_with("Fixture subject"));

        let peer = Window::new(App::open(&f.path()));
        let pending = popup(&w);
        assert_ne!(pending, h);
        let peer_menu = popup(&peer);
        EnableMenuItem(peer_menu, pos(2) as u32, BY_POS | 3);
        choose(&peer, peer_menu, pos(2));
        assert_eq!(prefs::startup_folder(&key).unwrap().as_deref(), Some(token.as_str()));
        EnableMenuItem(peer_menu, pos(2) as u32, BY_POS);
        choose(&peer, peer_menu, pos(2));
        {
            let mut slot = w.slot.view.borrow_mut();
            let view = slot.as_mut().unwrap();
            view.message(MENUCOMMAND, 0, pending, w.slot.palette.get()); // late reset
            assert_eq!(view.take_error().as_deref(), Some("The startup folder changed. Reopen the setting and try again."));
            assert_eq!(view.header_key(), reader);
        }
        let current = popup(&w);
        assert_ne!(GetMenuState(current, pos(2) as u32, BY_POS) & 8, 0);
        choose(&w, current, pos(3));
        drop(peer);

        let old = popup(&w);
        assert_ne!(GetMenuState(old,pos(3) as u32,BY_POS) & 8,0);
        f.exec(c"UPDATE folders SET name='zz moved' WHERE id=2;");
        SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0);
        choose(&w,old,pos(2)); // former position and publication after reordered reload
        let new = popup(&w);
        assert_ne!(new, old);
        choose(&w,old,0); // retired menu handle cannot reset the new choice
        assert_eq!(prefs::startup_folder(&key).unwrap().as_deref(),Some(token.as_str()));
        assert!(first(&w).starts_with("Fixture subject"));
        drop(w);

        let other = Window::new(App::open(&copy.path()));
        assert!(first(&other).starts_with("Fixture subject"));
        drop(other);
        prefs::save_inbox_sort(&date_key, crate::store::InboxSort::default().with_order(crate::store::DateOrder::EarliestFirst)).unwrap();
        let startup = Window::new(App::open(&f.path()));
        assert!(first(&startup).starts_with("Expected first")); // folder applied before date sort
        assert_eq!(SendMessageW(startup.item(FEED), 0x18b, 0, 0), 2);
        drop(startup);
        let opened = Window::new(App::open(&missing.path()));
        assert_ne!(entry(&opened).1 & 3, 0);
        opened.slot.view.borrow_mut().as_mut().unwrap().picked_account(Ok(Some(f.path()))).unwrap();
        assert!(first(&opened).starts_with("Expected first"));
        let h = popup(&opened);
        choose(&opened,h,0); // None clears future launches, doesn't navigate in this window
        assert!(prefs::startup_folder(&key).unwrap().is_none());
        assert!(first(&opened).starts_with("Expected first"));
        let after_reset = Window::new(App::open(&f.path()));
        assert!(first(&after_reset).starts_with("Fixture subject"));
        drop(after_reset);
        let h = popup(&opened);
        let target = (1..GetMenuItemCount(h)).find(|&i| caption(h,i) == "D&&esk").unwrap();
        choose(&opened,h,target as usize);
        drop(opened);
        f.exec(c"UPDATE folders SET visible=0 WHERE id=3;");
        let fallback = Window::new(App::open(&f.path()));
        assert!(first(&fallback).starts_with("Fixture subject"));
        assert_eq!(fallback.slot.view.borrow_mut().as_mut().unwrap().take_error().as_deref(), Some(labels.missing_folder));
        assert_eq!(prefs::startup_folder(&key).unwrap().as_deref(),Some(token.as_str())); // no auto-write
        let h = popup(&fallback);
        let notice = GetMenuItemCount(h) - 1;
        assert_eq!(notice, 3); // None + the two remaining eligible folders
        assert_eq!(caption(h,notice), labels.missing_folder.replace('&', "&&"));
        assert_ne!(GetMenuState(h,notice as u32,BY_POS) & 3, 0); // disabled, announced as text
        for pos in 0..notice {
            assert_eq!(GetMenuState(h,pos as u32,BY_POS) & (8|3), 0); // enabled; none checked
        }
        choose(&fallback,h,notice as usize); // forged disabled-row command isn't a choice
        assert_eq!(prefs::startup_folder(&key).unwrap().as_deref(),Some(token.as_str()));
        choose(&fallback,h,0); // explicit reset also repairs the now-stale token
        assert!(prefs::startup_folder(&key).unwrap().is_none());
        let h = popup(&fallback);
        assert_eq!(GetMenuItemCount(h), notice); // stale notice retired
        assert_ne!(GetMenuState(h,0,BY_POS) & 8, 0); // truly Automatic now
    }
}

#[test]
fn settings_status_never_becomes_a_second_retry_or_overwrites_preview() {
    use super::{locale::{menu_caption, Catalogs}, service::State,
        view::{PREVIEW_0, PREVIEW_MENU, RECHECK, RETRY, SENDER_FIRST, SERVICE, SERVICE_STATUS}};
    use smallthingz_native_ui::mail::pane_labels::PaneLabel::*;
    let f = Fixture::new();
    unsafe {
        let w = Window::new(App::open(&f.path()));
        let settings = GetSubMenu(GetMenu(w.hwnd), 1);
        let count = GetMenuItemCount(settings);
        let flags = |id| GetMenuState(settings, u32::from(id), 0);
        let caption = |id| {
            let mut text = [0; 256];
            let n = GetMenuStringW(settings, u32::from(id), text.as_mut_ptr(), 256, 0);
            assert!(n > 0);
            String::from_utf16(&text[..n as usize]).unwrap()
        };
        let labels = Catalogs::current();
        let unchanged = || (flags(SENDER_FIRST), caption(PREVIEW_MENU),
            std::array::from_fn::<_, 7, _>(|i| flags(PREVIEW_0 + i as u16)));
        let presentation = unchanged();
        assert!(presentation.2.iter().all(|&v| v != u32::MAX));
        assert_eq!(presentation.2.iter().filter(|&&v| v & 8 != 0).count(), 1);
        let on = State { enabled: true, running: true, failed: false, more: false };
        let off = State { enabled: false, running: false, failed: false, more: false };
        let more = State { more: true, ..on };
        let failed = State { failed: true, ..on };
        for (state, status, action, mnemonic) in [
            (Some(&on), OnRunning, SyncNow, 'c'),
            (Some(&failed), SyncFailure, Retry, 'r'), // wake vs identically captioned read-only retry
            (None, ReadFailure, Retry, 'r'),
            (None, ReadFailure, Retry, 'r'),
            (Some(&off), Off, SyncNow, 'c'),
            (Some(&more), MoreAvailable, ContinueSync, 'l'),
        ] {
            // Exercise production HMENU publication, never read service state
            // or send either of its commands from this fixture.
            w.slot.view.borrow_mut().as_mut().unwrap().present_worker_state(state);
            let live = if state.is_some() { RETRY } else { RECHECK };
            let absent = if live == RETRY { RECHECK } else { RETRY };
            let ids = (0..GetMenuItemCount(settings)).map(|i| GetMenuItemID(settings, i)).collect::<Vec<_>>();
            assert_eq!(ids.len(), count as usize);
            for (id, expected) in [(SERVICE_STATUS, 1), (live, 1), (absent, 0)] {
                assert_eq!(ids.iter().filter(|&&v| v == u32::from(id)).count(), expected);
            }
            assert_ne!(flags(SERVICE_STATUS) & 3, 0);
            assert_eq!(caption(SERVICE_STATUS), labels.pane(status));
            let enabled = state.is_some_and(|s| s.enabled);
            assert_eq!(flags(SERVICE) & 8 != 0, enabled);
            assert_eq!(flags(SERVICE) & 3 == 0, state.is_some());
            assert_eq!(flags(live) & 3 == 0, enabled || state.is_none());
            let mut view = w.slot.view.borrow_mut();
            let v = view.as_mut().unwrap();
            assert!(!v.take_worker_action(absent));
            if !enabled && state.is_some() { assert!(!v.take_worker_action(live)); }
            assert_eq!(caption(live), menu_caption(labels.pane(action), mnemonic));
            assert_eq!(unchanged(), presentation);
        }
        // A previously queued RETRY exists, but the command item disappears.
        // Both the recheck replacement and its best-effort disable now fail.
        assert_ne!(DeleteMenu(settings, u32::from(RETRY), 0), 0);
        let mut view = w.slot.view.borrow_mut();
        let v = view.as_mut().unwrap();
        v.present_worker_state(None);
        assert_eq!(caption(SERVICE_STATUS), labels.pane(ReadFailure));
        assert_eq!(flags(RECHECK), u32::MAX);
        // Even an old enabled entry appearing again cannot authorize the wake.
        assert_ne!(AppendMenuW(settings, 0, usize::from(RETRY), wide("Old wake").as_ptr()), 0);
        assert_eq!(flags(RETRY) & 3, 0);
        assert!(!v.take_worker_action(RETRY) && !v.take_worker_action(RECHECK));
        // Only a fresh successful publication may admit its exact choice, once.
        v.present_worker_state(None);
        assert!(!v.take_worker_action(RETRY));
        assert!(v.take_worker_action(RECHECK));
        assert!(!v.take_worker_action(RECHECK));
        assert_eq!(unchanged(), presentation);
    }
}

#[test]
fn missing_subject_is_localized_in_the_list_and_open_reader() {
    use super::locale::Catalogs;
    use smallthingz_native_ui::mail::draft_labels::DraftLabel;
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET subject=NULL, date=NULL,
            sender_list='sender@example.invalid;' || char(1) || 'Sender' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list) VALUES
            (9,1,'(No subject)',0,0,NULL), (8,1,NULL,0,0,'(No subject)'),
            (7,1,'  '||char(160),0,0,NULL), (6,1,'  Fold'||char(0,13,10,9)||'body ',0,0,NULL),
            (5,1,'Bare sender',0,0,'a&b@example.invalid');");
    let app = App::open(&fixture.path());
    unsafe {
        let window = Window::new(app);
        let feed = window.item(FEED);
        let apply_language = |id| {
            window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&[id]));
        };
        let name = |index| {
            let len = SendMessageW(feed, 0x18a, index, 0); // LB_GETTEXTLEN
            assert!((1..512).contains(&len));
            let mut text = vec![0; len as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, index, text.as_mut_ptr() as isize), len); // LB_GETTEXT
            String::from_utf16(&text[..len as usize]).unwrap()
        };
        let french = DraftLabel::NoSubject.label(&["fr"]);
        assert_ne!(french, "(No subject)");
        apply_language("fr");
        assert_eq!(name(0), format!("{french}, Sender"));
        assert_eq!(name(1), "(No subject)");
        assert_eq!(name(2), format!("{french}, (No subject)"));
        for (index, expected) in [(3, "  \u{a0}"), (4, "  Fold body ")] {
            assert_eq!(name(index), expected);
            let cache = window.slot.rows.borrow();
            assert_eq!(String::from_utf16(cache.paint_row(index).headline).unwrap(), expected);
        }
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        assert!(window.visible(SUBJECT));
        assert_eq!(window.text(SUBJECT), french);
        assert_eq!(window.text(SENDER_ADDRESS), "sender@example.invalid");
        window.await_body("Fixture body.");
        apply_language("en");
        assert_eq!(window.text(SUBJECT), DraftLabel::NoSubject.label(&["en"]));
        assert_eq!(name(2), "(No subject)");
        assert!(window.text(READER).contains("Fixture body."));

        apply_language("fr");
        for (index, expected) in [(1, "(No subject)"), (3, "  \u{a0}"), (4, "  Fold body ")] {
            SendMessageW(window.item(BACK), 0x00f5, 0, 0);
            SendMessageW(feed, LB_SETCURSEL, index, 0);
            SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
            window.consume_open();
            assert!(window.visible(SENDER) && !window.visible(SUBJECT));
            assert_eq!(window.text(SENDER), expected);
            assert!(!window.visible(SENDER_ADDRESS) && window.text(SENDER_ADDRESS).is_empty());
        }
        SendMessageW(window.item(BACK), 0x00f5, 0, 0);
        SendMessageW(feed, LB_SETCURSEL, 5, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        let from = smallthingz_native_ui::mail::pane_labels::PaneLabel::DetailsFrom;
        assert_eq!(window.text(SENDER), Catalogs::resolve(&["fr"]).pane(from));
        assert!(window.visible(SENDER_ADDRESS));
        assert_eq!(window.text(SENDER_ADDRESS), "a&b@example.invalid");
    }
}

#[test]
fn reader_recipient_line_uses_the_accepted_envelope_and_native_name_and_count_slots() {
    use super::{locale::Catalogs, view::{RECIPIENT_COUNT, RECIPIENT_NAMES}};
    let (names, extra) = (i32::from(RECIPIENT_NAMES), i32::from(RECIPIENT_COUNT));
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET sender_list='from@example.invalid;'||char(1)||'Author' WHERE id=10;
        UPDATE message_parts SET header=CAST('From: Author <from@example.invalid>'||char(13,10)||
            'To: A & B <first@example.invalid>, This second friendly name is intentionally far wider than the compact pane <next@example.invalid>'||char(13,10)||
            'Cc: Cia <c@example.invalid>, Di <d@example.invalid>'||char(13,10)||
            'Bcc: Eve <e@example.invalid>, Fia <f@example.invalid>'||char(13,10) AS BLOB) WHERE id=20;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
            VALUES(12,1,'No recipients',0,0,1000,22);
        INSERT INTO message_parts(id,root,parent,mime_type,encoding,charset,data_location,data)
            VALUES(22,22,-1,'text/plain','8bit','utf-8',1,CAST('Headerless.' AS BLOB));");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let feed = w.item(FEED);
        let set_names = |enabled| {
            let mut appearance = w.slot.rows.borrow().appearance;
            appearance.show_correspondent_names = enabled;
            w.slot.view.borrow_mut().as_mut().unwrap().change_appearance(appearance, || Ok(()));
        };
        let language = |id| {
            let mut v = w.slot.view.borrow_mut();
            let view = v.as_mut().unwrap();
            view.refresh_labels(Catalogs::resolve(&[id]));
            view.layout();
        };
        let open = |index| {
            SendMessageW(feed, LB_SETCURSEL, index, 0);
            SendMessageW(feed, WM_KEYDOWN, 13, 1);
            w.consume_open();
        };
        let rect = |id| {
            let mut r = Rect::default();
            assert_ne!(GetWindowRect(w.item(id), &mut r), 0);
            r
        };
        set_names(true);
        language("en");
        open(0);
        assert!(!w.visible(names) && !w.visible(extra)); // body post not delivered
        w.await_body("Fixture body.");
        assert!(w.visible(names) && w.visible(extra));
        assert_eq!(w.text(SUBJECT), "Fixture subject");
        assert_eq!(w.text(SENDER), "Author");
        assert_eq!(w.text(SENDER_ADDRESS), "from@example.invalid");
        assert_eq!(w.text(names), crate::catalog::reader_to(&["en"], "A & B"));
        assert_eq!(w.text(extra), "+5");
        for id in [names, extra] {
            assert_eq!(GetWindowLongPtrW(w.item(id), -16) as u32 & (WS_TABSTOP | 0x100 /* SS_NOTIFY */), 0);
        }
        let (n, c, title, body) = (rect(names), rect(extra), rect(SUBJECT), rect(READER));
        assert!(n.top >= rect(SENDER_ADDRESS).bottom && n.bottom <= body.top);
        assert_eq!(n.top, c.top);
        assert!(if super::prefs::rtl() { c.right <= n.left } else { n.right <= c.left });
        assert_eq!(title.left - body.left, body.right - title.right);
        assert!(title.left > body.left);
        let focus = GetFocus();
        language("gd"); // Count prefix is not universally '+'.
        assert_eq!(w.text(extra), "⁊5");
        // Wider reader can name all five admitted candidates; the sixth is only counted.
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, 5000*dpi/96, 800*dpi/96, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        language("ko"); // To is a suffix in this stock locale.
        assert_eq!(w.text(names), crate::catalog::reader_to(&["ko"],
            "A & B, This second friendly name is intentionally far wider than the compact pane, Cia, Di, Eve"));
        assert_eq!(w.text(extra), "+1");
        set_names(false);
        assert_eq!(w.text(names), crate::catalog::reader_to(&["ko"],
            "first@example.invalid, next@example.invalid, c@example.invalid, d@example.invalid, e@example.invalid"));
        assert_eq!(GetFocus(), focus);
        // Both native labels lose their names along with their last visible row.
        // Recover on the same message without reopening the reader.
        let mut frame = Rect::default();
        let mut client = Rect::default();
        assert_ne!(GetWindowRect(w.hwnd, &mut frame), 0);
        assert_ne!(GetClientRect(w.hwnd, &mut client), 0);
        let height = frame.bottom - frame.top;
        let resize = |new_height| SetWindowPos(w.hwnd, 0, -30_000, -30_000,
            frame.right - frame.left, new_height, SWP_NOZORDER | SWP_NOACTIVATE);
        let lead = w.text(names);
        let suffix = w.text(extra);
        assert_ne!(resize(height - client.bottom + 1), 0);
        assert!(!w.visible(names) && !w.visible(extra));
        assert!(w.text(names).is_empty() && w.text(extra).is_empty());
        assert_ne!(resize(height), 0);
        assert_eq!(w.text(names), lead);
        assert_eq!(w.text(extra), suffix);
        // Start another authentic reader visit. The prior recipient line must
        // withdraw before the new worker returns, not just on successful load.
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        SendMessageW(w.hwnd, WM_COMMAND, FEED as usize | (usize::from(LBN_SELCHANGE) << 16), feed);
        assert!(!w.visible(names) && w.text(names).is_empty() && w.text(extra).is_empty());
        w.await_body("Headerless.");
        assert!(!w.visible(names) && !w.visible(extra));
    }
}

#[test]
fn native_feed_uses_stock_raised_unread_page_for_read_and_the_system_selection() {
    use super::theme::Theme;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        UPDATE messages SET read=0 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read) VALUES
            (12,1,'Read',0,0,1200,1),(13,1,'Unknown',0,0,1100,NULL),(14,1,'Selected unread',0,0,1000,0);");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let feed = w.item(FEED);
        let mut r = Rect::default();
        GetClientRect(feed, &mut r);
        let mut outer = Rect::default();
        GetWindowRect(w.hwnd, &mut outer);
        let row_height = SendMessageW(feed, 0x01a1, 0, 0) as i32;
        assert!(row_height > 0);
        // Show all four rows plus a swatch of the native LISTBOX background.
        assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, outer.right - outer.left,
            outer.bottom - outer.top - r.bottom + 5*row_height, SWP_NOACTIVATE | SWP_NOZORDER), 0);
        SendMessageW(feed, LB_SETCURSEL, 3, 0);
        let edges = [0,1,2,3].map(|i| {
            let mut r = Rect::default();
            assert_ne!(SendMessageW(feed, 0x0198, i, (&mut r as *mut Rect) as isize), -1);
            r
        });
        let light = Theme { dark: false, high_contrast: false, background: 0xffffff, text: 0,
            accent: 0xa04018, accent_text: 0xffffff };
        let dark = Theme { dark: true, background: 0x202020, text: 0xffffff, ..light };
        let hc = Theme { high_contrast: true, background: 0x160d26, text: 0xe4ffe4, ..dark };
        for (theme, page, raised) in [(light, 0xf6f6f6, 0xfcfcfc), (dark, 0, 0x0e0e0e),
            (hc, hc.background, hc.background)] {
            // Supply a palette snapshot to the existing window, never change OS settings.
            w.slot.palette.set(theme);
            w.slot.surfaces.borrow_mut().retheme(&theme);
            let columns = 7;
            let pixels = super::drafts::control_pixels(feed, columns);
            let check = |top: i32, color: u32| {
                for y in top + 2..top + 12 {
                    for x in 2..columns { // inside the native item, outside text and focus rect
                        let native = pixels[(y*columns+x) as usize];
                        assert_ne!(native, u32::MAX);
                        for shift in [0,8,16] {
                            let diff = ((native >> shift) & 255).abs_diff((color >> shift) & 255);
                            assert!(diff <= if theme.high_contrast { 0 } else { 4 },
                                "wrong native surface at {x},{y}: {native:06x} vs {color:06x}");
                        }
                    }
                }
            };
            for (r, expected) in edges.iter().zip([raised, page, page, theme.accent]) { check(r.top, expected); }
            check(edges[3].bottom, page); // same page as read/unknown, not the surrounding chrome
            assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 3);
            assert!(w.slot.view.borrow().as_ref().unwrap().header_key().is_none());
        }
    }
}

#[test]
fn inbox_summary_feeds_the_native_painter_name_and_row_hit_target() {
    use smallthingz_native_ui::mail::inbox_row::{BOLD, FILLED_STAR};
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list;
        ALTER TABLE messages ADD COLUMN preview;
        ALTER TABLE messages ADD COLUMN preview_type;
        ALTER TABLE messages ADD COLUMN read;
        ALTER TABLE messages ADD COLUMN flagged;
        UPDATE messages SET sender_list='team@example.invalid;' || char(1) || 'R&D 📨',
            preview='موعد الاجتماع at 10 & bring the quarterly report for review', preview_type='text',
            read=0, flagged=1 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,preview,preview_type)
            VALUES(9,1,'Report',0,0,'Report','text'),(8,1,'Private',0,0,'Stale excerpt','encrypted');");
    unsafe {
        let window = Window::new(App::open(&fixture.path()));
        window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(super::locale::Catalogs::resolve(&["en"]));
        let list = window.item(FEED);
        let name = |index| {
            let len = SendMessageW(list, 0x18a, index, 0); // LB_GETTEXTLEN
            assert!((1..512).contains(&len));
            let mut text = vec![0; len as usize + 1];
            assert_eq!(SendMessageW(list, 0x189, index, text.as_mut_ptr() as isize), len);
            String::from_utf16(&text[..len as usize]).unwrap()
        };
        {
            let cache = window.slot.rows.borrow();
            let first = cache.paint_row(0);
            let excerpt = "موعد الاجتماع at 10 & bring the quarterly report for review";
            assert_eq!(String::from_utf16(first.summary).unwrap(), format!("R&D 📨 – {excerpt}"));
            assert_eq!(String::from_utf16(&first.summary[..first.lead_units]).unwrap(), "R&D 📨");
            assert_eq!(first.plan & (BOLD | FILLED_STAR), BOLD | FILLED_STAR);
            assert_eq!(first.lines, 2);
            let date = String::from_utf16(first.date).unwrap();
            assert!(!date.is_empty());
            assert_eq!(name(0), format!("Fixture subject, R&D 📨, {excerpt}, {date}, Unread, Starred"));
            let second = cache.paint_row(1);
            assert_eq!(String::from_utf16(second.headline).unwrap(), "Report");
            assert_eq!(String::from_utf16(second.summary).unwrap(), "Report");
            assert_eq!(name(1), "Report");
            assert!(cache.paint_row(2).summary.is_empty());
            assert_eq!(name(2), "Private");
        }
        let mut first = Rect::default();
        let mut second = Rect::default();
        assert_ne!(SendMessageW(list, 0x0198, 0, (&mut first as *mut Rect) as isize), -1); // LB_GETITEMRECT
        assert_ne!(SendMessageW(list, 0x0198, 1, (&mut second as *mut Rect) as isize), -1);
        assert_eq!(first.bottom, second.top);
        let height = SendMessageW(list, 0x01a1, 0, 0); // LB_GETITEMHEIGHT
        assert_eq!(height, (first.bottom - first.top) as isize);
        // Compare native item geometry with the control's *actual* rendered line
        // height. The subject and both summary lines must fit at this font/DPI.
        #[link(name = "user32")]
        unsafe extern "system" {
            fn GetDC(window: Hwnd) -> isize;
            fn ReleaseDC(window: Hwnd, dc: isize) -> i32;
            fn DrawTextW(dc: isize, text: *const u16, len: i32, rect: *mut Rect, flags: u32) -> i32;
        }
        #[link(name = "gdi32")]
        unsafe extern "system" { fn SelectObject(dc: isize, object: isize) -> isize; }
        let dc = GetDC(list);
        assert_ne!(dc, 0);
        let font = SendMessageW(list, 0x31, 0, 0);
        let prior = SelectObject(dc, if font != 0 { font } else { GetStockObject(DEFAULT_GUI_FONT) });
        let mut metric = Rect::default();
        let line = DrawTextW(dc, [0x4d].as_ptr(), 1, &mut metric, 0x420); // CALCRECT | SINGLELINE
        SelectObject(dc, prior);
        ReleaseDC(list, dc);
        assert!(line > 0 && height >= (3 * line).min(255) as isize);
        let xy = ((first.bottom - 1) as isize) << 16 | ((first.left + 4) as isize & 0xffff);
        SendMessageW(list, 0x0201, 1, xy);
        SendMessageW(list, 0x0202, 0, xy);
        window.consume_open();
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, 10);
    }
}

#[test]
fn compact_list_activation_and_reopening_the_same_message() {
    let fixture = Fixture::new();
    fixture.populate();
    let mut app = App::open(&fixture.path());
    app.select_folder(1);
    unsafe {
        let window = Window::new(app);
        let feed = window.item(FEED);
        assert!(window.visible(FEED) && window.visible(FOLDERS) && !window.visible(READER));
        assert!(window.visible(COMPOSE));
        assert_eq!(SendMessageW(feed, 0x18b, 0, 0), 1); // LB_GETCOUNT
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(
            window.hwnd,
            WM_COMMAND,
            FEED as usize | ((LBN_SELCHANGE as usize) << 16),
            feed,
        );
        assert!(
            window.visible(FEED) && !window.visible(READER),
            "selection alone opened the message"
        );
        let mut enter = Msg {
            hwnd: feed,
            message: WM_KEYDOWN,
            w_param: 0x0d,
            l_param: 1,
            ..Msg::default()
        };
        assert_ne!(
            SendMessageW(feed, 0x87, 0x0d, (&enter as *const Msg) as isize) & 4,
            0
        ); // DLGC_WANTMESSAGE
        if IsDialogMessageW(window.hwnd, &mut enter) == 0 {
            TranslateMessage(&enter);
            DispatchMessageW(&enter);
        }
        window.consume_open();
        assert!(window.visible(READER) && window.visible(BACK) && !window.visible(FEED));
        assert!(!window.visible(COMPOSE));
        {
            let mut borrowed = window.slot.view.borrow_mut();
            let view = borrowed.as_mut().unwrap();
            view.message(WM_COMMAND, COMPOSE as usize, window.item(COMPOSE), window.slot.palette.get());
            assert!(view.take_modal().is_none()); // delayed click from the now-hidden toolbar
        }
        assert!(window.visible(SENDER) && window.is_header_button());
        assert_eq!(window.text(SENDER), "Fixture subject");
        assert!(!window.visible(SUBJECT) && window.text(SUBJECT).is_empty());
        window.await_body("Fixture body.");

        SendMessageW(window.item(BACK), 0x00f5, 0, 0); // BM_CLICK
        assert!(window.visible(FEED) && !window.visible(READER) && window.visible(COMPOSE));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        let mut row = Rect::default();
        assert!(SendMessageW(feed, 0x0198, 0, (&mut row as *mut Rect) as isize) >= 0);
        let xy = ((row.top + 1) as isize) << 16 | ((row.left + 1) as isize & 0xffff);
        SendMessageW(feed, 0x0201, 1, xy);
        SendMessageW(feed, 0x0202, 0, xy);
        window.consume_open();
        assert!(window.visible(READER) && !window.visible(FEED));
        window.await_body("Fixture body.");
    }
}

#[test]
fn delayed_enter_and_click_cannot_open_a_republished_feed_row() {
    const ARCHIVED: i64 = 4_294_967_306;
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(4294967306,2,'Archived fixture',0,0,1700000000,20,NULL)");
    let app = App::open(&fixture.path());
    let inbox = app.folders.iter().position(|row| row.id == 1).unwrap();
    let archive = app.folders.iter().position(|row| row.id == 2).unwrap();
    unsafe {
        let window = Window::new(app);
        let list = window.item(FEED);
        let chooser = window.item(FOLDERS);
        let choose_folder = |index| {
            SendMessageW(chooser, 0x14e, index, 0); // CB_SETCURSEL
            SendMessageW(window.hwnd, WM_COMMAND, FOLDERS as usize | (9 << 16), chooser);
            assert_eq!(SendMessageW(list, LB_SETCURSEL, 0, 0), 0);
        };
        choose_folder(inbox);
        SendMessageW(list, WM_KEYDOWN, 0x0d, 1);
        let enter = window.take_open();
        choose_folder(archive); // Same ordinal, different message with matching low 32 bits.
        DispatchMessageW(&enter);
        assert!(window.visible(FEED) && !window.visible(READER));

        let mut row = Rect::default();
        assert!(SendMessageW(list, 0x0198, 0, (&mut row as *mut Rect) as isize) >= 0);
        let xy = ((row.top + 1) as isize) << 16 | ((row.left + 1) as isize & 0xffff);
        SendMessageW(list, 0x0201, 1, xy);
        SendMessageW(list, 0x0202, 0, xy);
        let click = window.take_open();
        choose_folder(inbox);
        choose_folder(archive); // Same folder, message ID, selection and ordinal as the press.
        DispatchMessageW(&click);
        assert!(window.visible(FEED) && !window.visible(READER));
        assert!(window.slot.view.borrow().as_ref().unwrap().header_key().is_none());

        for down in [0x0201, 0x0203] { // Mouse press and the second press of a double-click.
            SendMessageW(list, down, 1, xy);
            choose_folder(inbox);
            choose_folder(archive);
            SendMessageW(list, 0x0202, 0, xy);
            let mut stale = Msg::default();
            assert_eq!(PeekMessageW(&mut stale, window.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1), 0);
        }

        // Two genuine Enter presses arrive while the compact feed is still visible.
        for _ in 0..2 {
            SendMessageW(list, WM_KEYDOWN, 0x0d, 1);
            SendMessageW(list, 0x0101, 0x0d, 0xc000_0001u32 as isize); // WM_KEYUP
        }
        DispatchMessageW(&window.take_open());
        assert!(window.visible(READER));
        SendMessageW(window.item(BACK), 0x00f5, 0, 0);
        window.consume_open();
        assert!(window.visible(FEED) && !window.visible(READER));

        SendMessageW(list, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        let key = window.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert_eq!((key.folder, key.id), (2, ARCHIVED));
        assert!(window.visible(READER) && !window.visible(FEED));
    }
}

#[test]
fn empty_status_relabels_the_published_state_without_adopting_new_rows_or_rewriting_notices() {
    use super::locale::Catalogs;
    use crate::catalog::StockLabel::{EmptyFolders, EmptyMessages};
    for (setup, notice, slot, english, marked) in [
        (c"UPDATE folders SET visible=0;", None, EmptyFolders, "No folders", "folder fixture"),
        (c"UPDATE messages SET deleted=1;", None, EmptyMessages, "No messages", "message fixture"),
        (c"UPDATE messages SET deleted=1;", Some("No messages"), EmptyMessages, "No messages", "No messages"),
    ] {
        let f = Fixture::new();
        f.populate();
        f.exec(setup);
        let mut app = App::open(&f.path());
        if let Some(notice) = notice { app.set_notice(notice.into()); }
        unsafe {
            let w = Window::new(app);
            w.show_offscreen();
            let no_folders = matches!(slot, EmptyFolders);
            assert_eq!(w.visible(FOLDERS), !no_folders);
            assert!(!w.visible(CHOOSE) && !w.visible(BACK)); // registered profile, not onboarding
            w.slot.view.borrow().as_ref().unwrap().focus();
            assert_eq!(GetFocus(), if no_folders { w.hwnd } else { w.item(FOLDERS) });
            if no_folders {
                let (mut client, mut status) = (Rect::default(), Rect::default());
                assert_ne!(GetClientRect(w.hwnd, &mut client), 0);
                assert_ne!(GetWindowRect(w.item(STATUS), &mut status), 0);
                assert!(w.visible(COMPOSE));
                let mut compose = Rect::default();
                assert_ne!(GetWindowRect(w.item(COMPOSE), &mut compose), 0);
                assert_eq!(compose.bottom, status.top);
                assert_eq!(status.bottom - compose.top, client.bottom - client.top);
            }
            // Restore a real message in storage. A language change must not
            // reload the account and replace the already-published empty state.
            f.exec(c"UPDATE folders SET visible=1; UPDATE messages SET deleted=0 WHERE id=10;");
            let relabel = |labels| w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
            for language in ["en", "fr", "de", "he"] {
                relabel(Catalogs::resolve(&[language]));
                let expected = if language == "en" { english } else {
                    notice.unwrap_or_else(|| slot.label(&[language]))
                };
                assert_eq!(w.text(STATUS), expected);
                assert!(w.visible(STATUS) && !w.visible(FEED));
                assert!(w.text(READER).is_empty() && !w.visible(NOTICE));
            }
            // Distinguishable injected captions verify both presentation slots;
            // a literal Notice equal to the English resource must stay literal.
            let mut labels = Catalogs::resolve(&["he"]);
            labels.empty = crate::catalog::EmptyLabels { folders: "folder fixture", messages: "message fixture", ..labels.empty };
            relabel(labels);
            assert_eq!(w.text(STATUS), marked);
            assert_eq!(SendMessageW(w.item(FEED), 0x018b, 0, 0), 0);
        }
    }
}

#[test]
fn wide_window_has_five_nonoverlapping_regions_and_a_single_empty_state() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET sender_list='sender@example.invalid;' || char(1) || 'Sender Name' WHERE id=10;");
    let mut app = App::open(&fixture.path());
    app.select_folder(1);
    unsafe {
        let window = Window::new(app);
        let width = (2200 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        assert_ne!(
            SetWindowPos(
                window.hwnd,
                0,
                0,
                0,
                width,
                640,
                SWP_NOZORDER | SWP_NOACTIVATE
            ),
            0
        );
        let ids = [RAIL, FOLDER_DIVIDER, FEED, FEED_DIVIDER, READER];
        let mut regions = ids.map(|id| {
            assert!(window.visible(id), "region {id} hidden in wide layout");
            let mut rc = Rect::default();
            assert_ne!(GetWindowRect(window.item(id), &mut rc), 0);
            assert!(
                rc.right > rc.left && rc.bottom > rc.top,
                "empty region {id}"
            );
            (rc.left, rc.right)
        });
        regions.sort_unstable(); // The same relationship must hold in RTL.
        for pair in regions.windows(2) {
            assert_eq!(pair[0].1, pair[1].0);
        }
        assert!(window.visible(FOLDERS) && !window.visible(BACK));

        let feed = window.item(FEED);
        let mut feed_rc = Rect::default();
        assert_ne!(GetWindowRect(feed, &mut feed_rc), 0);
        let mut chooser_rc = Rect::default();
        assert_ne!(GetWindowRect(window.item(FOLDERS), &mut chooser_rc), 0);
        assert!(window.visible(COMPOSE));
        let mut compose_rc = Rect::default();
        assert_ne!(GetWindowRect(window.item(COMPOSE), &mut compose_rc), 0);
        let (first, last) = if super::prefs::rtl() { (compose_rc, chooser_rc) } else { (chooser_rc, compose_rc) };
        assert_eq!((first.left, first.right, last.right), (feed_rc.left, last.left, feed_rc.right));
        assert_eq!((compose_rc.top, compose_rc.bottom), (chooser_rc.top, feed_rc.top));
        assert!(chooser_rc.top < chooser_rc.bottom && chooser_rc.bottom <= feed_rc.top);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(
            window.hwnd,
            WM_COMMAND,
            FEED as usize | ((LBN_SELCHANGE as usize) << 16),
            feed,
        );
        assert_eq!(window.text(SUBJECT), "Fixture subject");
        assert!(window.visible(SUBJECT) && window.visible(SENDER) && window.is_header_button());
        assert_eq!(window.text(SENDER), "Sender Name");
        assert!(window.visible(SENDER_ADDRESS));
        assert_eq!(window.text(SENDER_ADDRESS), "sender@example.invalid");
        let mut sender_rect = Rect::default();
        let mut address_rect = Rect::default();
        assert_ne!(GetWindowRect(window.item(SENDER), &mut sender_rect), 0);
        assert_ne!(GetWindowRect(window.item(SENDER_ADDRESS), &mut address_rect), 0);
        assert!(address_rect.top >= sender_rect.bottom && address_rect.bottom > address_rect.top);
        window.await_body("Fixture body.");
        let rail = window.item(RAIL);
        let index = SendMessageW(rail, 0x1a2, usize::MAX, wide("Archive").as_ptr() as isize); // LB_FINDSTRINGEXACT
        assert!(index >= 0);
        SendMessageW(rail, LB_SETCURSEL, index as usize, 0);
        SendMessageW(
            window.hwnd,
            WM_COMMAND,
            RAIL as usize | ((LBN_SELCHANGE as usize) << 16),
            rail,
        );
        assert!(window.visible(STATUS) && !window.visible(FEED));
        let empty = window.text(STATUS);
        assert_eq!(empty, super::locale::Catalogs::current().empty.messages);
        assert!(!window.visible(CHOOSE));
        let mut status_rc = Rect::default();
        assert_ne!(GetWindowRect(window.item(STATUS), &mut status_rc), 0);
        assert_eq!(
            [
                status_rc.left,
                status_rc.top,
                status_rc.right,
                status_rc.bottom
            ],
            [feed_rc.left, feed_rc.top, feed_rc.right, feed_rc.bottom]
        );
        assert!(!window.visible(SUBJECT) && window.text(SUBJECT).is_empty());
        assert!(!window.visible(SENDER) && window.text(SENDER).is_empty());
        assert!(!window.visible(SENDER_ADDRESS) && window.text(SENDER_ADDRESS).is_empty());
        assert!(!window.visible(NOTICE));
        let reader = window.text(READER);
        assert!(!reader.contains(&empty) && !reader.contains("Fixture body."));
    }
}

// A failed selection invalidation must fail, not leave the suite blocked in a
// native modal loop. The parent owns the isolated temporary directory as well.
#[test]
fn participant_details_reads_the_selected_envelope_and_closes_on_reselection() {
    use smallthingz_native_ui::mail::pane_labels::PaneLabel;
    use std::{
        os::windows::io::AsRawHandle,
        process::{Command, Stdio},
    };
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn WaitForSingleObject(object: *mut std::ffi::c_void, timeout: u32) -> u32;
    }
    const CHILD: &str = "SMALLTHINGZ_TEST_NATIVE_PARTICIPANT_DIALOG";
    const PROOF: &str = "verified-owned-participant-dialog";
    if std::env::var_os(CHILD).is_none() {
        let scratch = Fixture::new();
        let path = scratch.path();
        let dir = path.parent().unwrap();
        let module = module_path!().split_once("::").unwrap().1;
        let name = format!(
            "{module}::participant_details_reads_the_selected_envelope_and_closes_on_reselection"
        );
        let mut child = Command::new(std::env::current_exe().unwrap())
            .args(["--exact", &name, "--nocapture"])
            .env(CHILD, "1")
            .env("LOCALAPPDATA", dir)
            .env("TMP", dir)
            .env("TEMP", dir)
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        let wait = unsafe { WaitForSingleObject(child.as_raw_handle(), 15_000) };
        if wait != 0 {
            assert!(
                child.kill().is_ok() || child.try_wait().ok().flatten().is_some(),
                "could not retire isolated Windows test process"
            );
            assert_eq!(
                unsafe { WaitForSingleObject(child.as_raw_handle(), 3_000) },
                0,
                "isolated Windows test process failed to terminate"
            );
            panic!("isolated Windows details test did not exit (wait={wait:#x})");
        }
        let output = child.wait_with_output().unwrap();
        assert!(
            output.status.success() && String::from_utf8_lossy(&output.stdout).contains(PROOF),
            "the isolated details test did not pass: {}",
            String::from_utf8_lossy(&output.stdout)
        );
        return;
    }

    assert_eq!(std::env::var_os("LOCALAPPDATA"), std::env::var_os("TMP"));
    assert!(std::env::temp_dir().file_name().unwrap().to_string_lossy().starts_with("email-state-test-"));
    const REPLY_ROUTE: &str = r#""west,desk"@example.invalid, other@example.invalid, other@example.invalid"#;
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(
        c"UPDATE message_parts SET header=CAST('From: Harbor Desk <sender@example.invalid>'||char(13,10)||
        'Reply-To: West <\"west,desk\"@example.invalid>, Other <other@example.invalid>, other@example.invalid'||char(13,10)||'Bcc: blind@example.invalid'||char(13,10)||
        'References: <root@thread>'||char(13,10)||'Message-ID: <original@windows>'||char(13,10) AS BLOB);
        ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN to_list TEXT;
        ALTER TABLE messages ADD COLUMN cc_list TEXT;
        UPDATE messages SET sender_list='sender@example.invalid;'||char(1)||'Harbor Desk', to_list='to@example.invalid',
        cc_list='copy@example.invalid' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            VALUES(12,1,'Browsed only',0,0,1000);",
    );
    let mut app = App::open(&fixture.path());
    app.select_folder(1);
    unsafe {
        let window = Window::new(app);
        let feed = window.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1); // VK_RETURN
        window.consume_open();
        assert!(window.visible(SENDER) && window.is_header_button());
        window.await_body("Fixture body.");
        let reply = super::view::REPLY as i32;
        assert!(window.visible(reply));
        let ids = super::locale::preferred_ids();
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        let attribution = crate::reply_attribution::caption(&ids, "Harbor Desk <sender@example.invalid>", None).unwrap();
        let quote = format!("\n\n{attribution}\n>Fixture body.");
        let editor_quote = quote.replace('\n', "\r\n");
        use crate::catalog::StockLabel::{ComposeTitle, ReplyTitle};
        let check_title = |key: crate::catalog::StockLabel| {
            let (initial, relabeled, same_focus, field) = EDITOR_TITLE.take().unwrap();
            assert_eq!(initial.as_deref(), Some(key.label(&ids)));
            assert_eq!(initial, relabeled);
            assert!(same_focus);
            field
        };
        OBSERVE_REPLY.set(window.hwnd);
        SendMessageW(window.item(reply), WM_KEYDOWN, 13, 1);
        assert_eq!(REPLY_FIELDS.take().unwrap().map(|s| s.unwrap()),
            [REPLY_ROUTE,"","","Re: Fixture subject",editor_quote.as_str()]);
        assert_eq!(check_title(ReplyTitle), Some(204));
        let drafts = crate::draft::Drafts::open(&fixture.path()).unwrap();
        let rows = drafts.list().unwrap();
        assert_eq!(rows.len(), 1);
        let edit = drafts.resume(rows[0].key.id).unwrap();
        assert_eq!(edit.fields().to, REPLY_ROUTE);
        assert_eq!(edit.fields().body, quote);
        assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().message_id(), "<original@windows>");
        assert_eq!(edit.fields().in_reply_to.as_ref().unwrap().references().as_deref(), Some("<root@thread> <original@windows>"));
        assert!(edit.fields().bcc.is_empty() && edit.fields().cc.is_empty());
        // Edit Draft is Compose, even for this exact reply with a saved parent.
        RESUME_ONLY_DRAFT.set(window.hwnd);
        OBSERVE_REPLY.set(window.hwnd);
        let target = crate::App::open(&fixture.path()).draft_target();
        super::drafts::drafts(window.hwnd, &target).unwrap();
        assert_eq!(check_title(ComposeTitle), Some(200)); // Saved text, not a freshly confirmed reply.
        assert_eq!(REPLY_FIELDS.take().unwrap().map(|s| s.unwrap()),
            [REPLY_ROUTE,"","","Re: Fixture subject",editor_quote.as_str()]);
        let width = (1600 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        ShowWindow(window.hwnd, SW_SHOW);
        let body = window.item(READER);
        let key = |hwnd, message, w_param, l_param| super::dispatch_reader_key(&window.slot,
            &Msg { hwnd, message, w_param, l_param, ..Default::default() });
        let r = b'r' as usize;
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        assert!(!key(feed, 0x0102, r, 1));
        assert!(!key(feed, 0x0102, b'C' as usize, 1));
        assert!(!key(feed, 0x0102, b'c' as usize, 1 << 30));
        OBSERVE_REPLY.set(window.hwnd);
        assert!(key(feed, 0x0102, b'c' as usize, 1));
        assert!(REPLY_FIELDS.take().unwrap().iter().all(|value| value.as_deref() == Some("")));
        let _ = check_title(ComposeTitle);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        let compose = window.item(COMPOSE);
        assert!(window.visible(COMPOSE));
        assert_ne!(GetWindowLongPtrW(compose, -16) as u32 & WS_TABSTOP, 0);
        let mut bounds = Rect::default();
        assert_ne!(GetClientRect(compose, &mut bounds), 0);
        let dpi = GetDpiForWindow(compose).max(96) as i32;
        let side = ((24 * dpi + 48) / 96).min(bounds.right).min(bounds.bottom);
        let pixel = |x, y| (((bounds.bottom - side)/2 + y*side/24)*bounds.right
            + (bounds.right - side)/2 + x*side/24) as usize;
        let painted = super::drafts::control_pixels(compose, i32::MAX);
        let ink = window.slot.palette.get().text;
        assert_eq!(painted[pixel(4,19)], ink); // original pencil's bottom-left tip
        assert_ne!(painted[pixel(19,19)], ink);
        let original_label = window.text(COMPOSE);
        let rtl = window.slot.rtl.get();
        window.slot.rtl.set(!rtl);
        SetWindowTextW(compose, wide("long fixture caption, not a painted glyph").as_ptr());
        assert_eq!(super::drafts::control_pixels(compose, i32::MAX), painted); // ic_edit never mirrors
        SetWindowTextW(compose, wide(&original_label).as_ptr());
        window.slot.rtl.set(rtl);
        let active = window.slot.view.borrow().as_ref().unwrap().header_key();
        let active_sender = window.text(SENDER);
        assert!(active_sender.contains("Harbor Desk"));
        SetFocus(compose);
        OBSERVE_REPLY.set(window.hwnd);
        SendMessageW(compose, WM_KEYDOWN, 13, 1); // actual push button; native BM_CLICK dispatch
        assert!(REPLY_FIELDS.take().unwrap().iter().all(|s| s.as_deref() == Some("")));
        let _ = check_title(ComposeTitle);
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key(), active);
        assert_eq!(window.text(SENDER), active_sender);
        assert_eq!(GetFocus(), compose);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        SetFocus(body);
        assert!(!key(body, WM_KEYDOWN, b'R' as usize, 1)); // Physical key cannot activate Reply.
        assert!(!key(body, 0x0102, b'R' as usize, 1));
        assert!(!key(body, 0x0102, r, 1 << 30)); // Held key.
        SendMessageW(body, 0x00b1, 0, 3);
        assert!(!key(body, 0x0102, r, 1));
        SendMessageW(body, 0x00b1, 0, 0);
        EnableWindow(window.item(reply), 0);
        assert!(!key(body, 0x0102, r, 1));
        EnableWindow(window.item(reply), 1);
        OBSERVE_REPLY.set(window.hwnd);
        assert!(key(body, 0x0102, r, 1));
        assert_eq!(REPLY_FIELDS.take().unwrap().map(|s| s.unwrap()),
            [REPLY_ROUTE,"","","Re: Fixture subject",editor_quote.as_str()]);
        assert_eq!(check_title(ReplyTitle), Some(204));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        assert_eq!(drafts.list().unwrap().len(), 2);
        // The participant's action is not the Mail menu's Ctrl+N Compose.
        window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(super::locale::Catalogs::resolve(&["fr"]));
        let mut main_caption = [0u16; 128];
        let count = GetMenuStringW(GetSubMenu(GetMenu(window.hwnd), 0), u32::from(super::view::NEW_DRAFT),
            main_caption.as_mut_ptr(), main_caption.len() as i32, 0);
        assert!(count > 0);
        assert_eq!(String::from_utf16(&main_caption[..count as usize]).unwrap(), "&Rédiger…\tCtrl+N");
        assert_eq!(window.text(COMPOSE), "Rédiger"); // accessible caption, not a text icon
        // WM_CONTEXTMENU with (-1,-1) is the native Apps-key/Shift+F10 route.
        let sender = window.item(SENDER);
        SetFocus(sender);
        OBSERVE_SENDER_MENU.set(Some((window.hwnd, Some(0))));
        OBSERVE_REPLY.set(window.hwnd);
        SendMessageW(sender, 0x007b, sender as usize, -1);
        let labels = super::locale::Catalogs::resolve(&["fr"]);
        let [_, copy, copy_named] = labels.sender_actions;
        let captions = ["Rédiger un &courriel pour".to_string(), super::locale::mnemonic(copy, 'e'),
            super::locale::mnemonic(copy_named, 'n')];
        assert_eq!(SENDER_ITEMS.take().as_slice(), captions.as_slice());
        assert_eq!(REPLY_FIELDS.take().unwrap().map(|s| s.unwrap()),
            ["sender@example.invalid","","","",""]);
        let _ = check_title(ComposeTitle);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        assert_eq!(GetFocus(), sender);
        // Snapshot a secondary click on the separate address line. Reusing its
        // menu after the details disclosure changes folder must do nothing.
        let old_menu = {
            let mut borrowed = window.slot.view.borrow_mut();
            let view = borrowed.as_mut().unwrap();
            let address = window.item(SENDER_ADDRESS);
            let mut r = Rect::default();
            assert_ne!(GetWindowRect(address, &mut r), 0);
            let coords = ((r.top as u16 as u32) << 16) | u32::from(r.left as u16);
            assert_eq!(view.message(0x007b, address as usize, coords as isize, window.slot.palette.get()), Some(0));
            let Some(super::Modal::SenderMenu(menu)) = view.take_modal() else { panic!("no sender menu"); };
            menu
        };
        // Exercise return-only native copy choices and their final validation
        // without reading or replacing the clipboard of a Windows test host.
        use crate::reader_envelope::{SenderCopy, SenderOffer};
        use super::participants::{SenderAction, SenderMenu};
        for (index, expected, value) in [(1, SenderCopy::Address, "sender@example.invalid"),
            (2, SenderCopy::NameAndAddress, "Harbor Desk <sender@example.invalid>")] {
            OBSERVE_SENDER_MENU.set(Some((window.hwnd, Some(index))));
            let Some(SenderAction::Copy(copy)) = old_menu.chosen(window.hwnd) else { panic!("wrong native action"); };
            assert_eq!(copy, expected);
            let view = window.slot.view.borrow();
            assert_eq!(view.as_ref().unwrap().sender_copy(&old_menu, copy).as_deref(), Some(value));
        }
        // Identical local key and mailbox from a separately opened source
        // must not authorize a previously offered Compose or clipboard action.
        let mut reopened = App::open(&fixture.path());
        reopened.select_folder(1);
        assert_eq!(reopened.begin_reader(old_menu.visit.key.id), Some(old_menu.visit.key));
        let visit = reopened.drawn_reader_visit().unwrap();
        assert_ne!(visit, old_menu.visit);
        let other = SenderMenu::new(visit, old_menu.offer(), labels.sender_actions, sender, -1, false).unwrap();
        {
            let view = window.slot.view.borrow();
            let view = view.as_ref().unwrap();
            assert!(view.sender_compose(&old_menu).is_some());
            assert!(view.sender_compose(&other).is_none());
            assert!(view.sender_copy(&other, SenderCopy::Address).is_none());
        }
        // Polish starts with N, already reserved for name+address. The
        // participant's explicit C access key must not collide in either menu.
        let polish = super::locale::Catalogs::resolve(&["pl"]).sender_actions;
        let bare = SenderMenu::new(old_menu.visit.clone(), SenderOffer { address: "sender@example.invalid", name: None },
            polish, sender, -1, false).unwrap();
        OBSERVE_SENDER_MENU.set(Some((window.hwnd, None)));
        assert!(bare.chosen(window.hwnd).is_none());
        assert_eq!(SENDER_ITEMS.take(), ["Nowa wiadomość do (&C)".to_owned(), super::locale::mnemonic(polish[1], 'e')]);
        assert_eq!(GetFocus(), sender);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        EnableWindow(sender, 0);
        assert!(window.slot.view.borrow().as_ref().unwrap().sender_copy(&old_menu, SenderCopy::Address).is_none());
        EnableWindow(sender, 1);
        window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(super::locale::Catalogs::current());
        SetFocus(sender);
        DETAILS_KEY.set(DetailsKey::Tab);
        OBSERVE_DETAILS.set(window.hwnd);
        SendMessageW(window.item(SENDER), 0x00f5, 0, 0);
        assert_eq!(
            DETAILS_KEY.replace(DetailsKey::Off),
            DetailsKey::SentEscape,
            "details must focus the read-only headers, tab to the close button, and dismiss on Escape"
        );
        assert_eq!(
            GetPropW(window.hwnd, wide("SmallThingz.Mail.MessageDetails.Dialog").as_ptr()),
            0
        );
        assert!(window.visible(SENDER), "keyboard dismissal changed the message");
        OBSERVE_DETAILS.set(window.hwnd);
        SendMessageW(window.item(SENDER), 0x00f5, 0, 0); // native BM_CLICK
        let (title, body) = OBSERVED
            .take()
            .expect("the real participant dialog was not populated");
        let labels = super::locale::Catalogs::current();
        assert_eq!(title, labels.pane(PaneLabel::DetailsTitle));
        for (key, address) in [
            (PaneLabel::DetailsFrom, "Harbor Desk <sender@example.invalid>"),
            (PaneLabel::DetailsTo, "to@example.invalid"),
            (PaneLabel::DetailsCc, "copy@example.invalid"),
        ] {
            assert!(
                body.lines()
                    .zip(body.lines().skip(1))
                    .any(|(heading, value)| heading == labels.pane(key) && value == address),
                "participant group did not match its localized heading"
            );
            assert_eq!(body.matches(address).count(), 1);
        }
        assert!(!body.contains("Fixture subject"));
        assert_eq!(
            GetPropW(
                window.hwnd,
                wide("SmallThingz.Mail.MessageDetails.Dialog").as_ptr()
            ),
            0
        );
        assert!(window.visible(STATUS) && !window.visible(SENDER));
        assert_eq!(window.text(STATUS), labels.empty.messages);
        let borrowed = window.slot.view.borrow();
        let view = borrowed.as_ref().unwrap();
        assert!(view.sender_compose(&old_menu).is_none());
        assert!(view.sender_copy(&old_menu, SenderCopy::Address).is_none());
    }
    // Use the same isolated LOCALAPPDATA for the real native editor.
    unsafe {
        queued_reply_stays_with_the_button_that_advertised_it();
        forward_button_and_shortcut_open_only_the_current_plain_source();
        explicit_mailto_opens_only_the_current_reader_draft();
        stored_headers_share_the_details_dialog_but_not_its_envelope();
    }
    println!("{PROOF}");
}

unsafe fn stored_headers_share_the_details_dialog_but_not_its_envelope() {
    let f=Fixture::new(); f.populate();
    f.exec(c"UPDATE message_parts SET header=CAST('X-Trace: one'||char(13,10)||'X-Trace: two'||char(13,10)||'X-Port: Pier 8'||char(13,10)||
        'X-Note: =?ISO-8859-15?B?vHV2cmUg?='||char(13,10,9)||'=?iso-8859-15?b?4CAxMCCk?='||char(13,10) AS BLOB) WHERE id=20;
        INSERT INTO message_parts(id,root,parent,mime_type,encoding,charset,data_location,data,seq)
            VALUES(21,21,-1,'text/plain','8bit','utf-8',1,CAST('Second body.' AS BLOB),0);
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
            VALUES(12,1,'Fixture subject',0,0,1699999999,21)");
    let w=Window::new(App::open(&f.path())); w.show_offscreen();
    let root=w.hwnd;
    let width=(2200 * GetDpiForWindow(root).max(96) / 96) as i32;
    SetWindowPos(root,0,-30_000,-30_000,width,640,SWP_NOZORDER|SWP_NOACTIVATE);
    let feed=w.item(FEED);
    let host=w.item(SENDER); // missing From: the subject occupies this existing heading button
    let open=|i,text| {
        SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,i,0); SendMessageW(feed,WM_KEYDOWN,13,1);
        w.consume_open(); w.await_body(text); SetFocus(host);
    };
    let show=|close| {
        DETAILS_KEY.set(close); OBSERVE_DETAILS.set(root);
        OBSERVE_SENDER_MENU.set(Some((root,Some(1))));
        SendMessageW(root,0x7b,host as usize,-1); // real subject context menu
        assert_eq!(GetPropW(root,wide("SmallThingz.Mail.MessageDetails.Dialog").as_ptr()),0);
        OBSERVED.take().expect("View headers did not reach the native selectable EDIT")
    };
    open(0,"Fixture body.");
    let labels=super::locale::Catalogs::resolve(&["fr"]);
    let [title,error]=labels.headers;
    w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
    SetFocus(host);
    let old=w.slot.view.borrow().as_ref().unwrap().subject_offer(host).unwrap();
    let (caption,body)=show(DetailsKey::ReadAndClose);
    assert_eq!(caption,title);
    assert!(READ_ONLY_SELECTION.replace(false));
    assert_eq!(body.replace("\r\n","\n"),"X-Trace: one\n\nX-Trace: two\n\nX-Port: Pier 8\n\nX-Note: Œuvre à 10 €");
    assert_eq!(GetFocus(),host);
    open(1,"Second body."); // same HWND/title, different source root with no stored header
    assert!(w.slot.view.borrow().as_ref().unwrap().subject_headers(&old).is_none());
    let (caption,body)=show(DetailsKey::Off); // fixture switches to Archive while the modal is live
    assert_eq!((caption.as_str(),body.as_str()),(title,error));
    assert!(w.slot.view.borrow().as_ref().unwrap().header_key().is_none());
    assert!(w.slot.detail_visit.borrow().is_none());
}

// Use only the existing isolated editor fixture; opening an authored link isn't a save or send.
unsafe fn explicit_mailto_opens_only_the_current_reader_draft() {
    use super::reader::{dispatch_input_with, POINTER_MENU};
    let f = Fixture::new();
    f.populate();
    f.exec(cr#"UPDATE message_parts SET mime_type='text/html',data=CAST('near
        <a href="mailto:office+tag@example.invalid?cc=c@example.invalid&amp;subject=Port%20notice&amp;body=Dock%20two">Contact</a> /
        <a href="mailto:r%C3%A9ception%26dock@example.invalid?bcc=private@example.invalid">Contact</a> /
        <a href="mailto:?to=query@example.invalid&amp;cc=crew@example.invalid&amp;subject=Private&amp;body=Test">Contact</a> end' AS BLOB) WHERE id=20"#);
    let w = Window::new(App::open(&f.path()));
    w.show_offscreen();
    let feed = w.item(FEED);
    SendMessageW(feed,LB_SETCURSEL,0,0); SendMessageW(feed,WM_KEYDOWN,13,1);
    w.consume_open(); w.await_body("Contact");
    let h = w.item(READER);
    let text = w.text(READER);
    let starts: Vec<_> = text.match_indices("Contact").map(|(i,_)|text[..i].encode_utf16().count()).collect();
    assert_eq!(starts.len(), 3);
    let from = starts[0];
    let select = |i:usize| {
        SetFocus(h);
        SendMessageW(h,0xb1,starts[i],(starts[i]+"Contact".len()) as isize);
    };
    let writes = RefCell::new(Vec::new());
    let key = |vk| dispatch_input_with(&w.slot,w.hwnd,&Msg { hwnd:h,message:WM_KEYDOWN,w_param:vk,..Msg::default() },
        |s| { writes.borrow_mut().push(s.to_owned()); Ok(()) });
    let observe = || { OBSERVE_REPLY.set(w.hwnd); CLOSE_WITHOUT_SAVE.set(true); };
    let check_editor = || {
        assert_eq!(REPLY_FIELDS.take().unwrap().map(|x| x.unwrap()),
            ["office+tag@example.invalid","c@example.invalid","","Port notice","Dock two"]);
        let (_,_,focus_kept,_) = EDITOR_TITLE.take().unwrap();
        assert!(focus_kept);
        assert!(crate::draft::Drafts::open(&f.path()).unwrap().list().unwrap().is_empty());
    };
    // A queued key for the focused RichEdit must not select another link
    // behind a source chooser. Once the chooser retires, the same Tab works.
    let selected = || {
        let mut cp = [0i32; 2];
        SendMessageW(h, 0x434, 0, cp.as_mut_ptr() as isize); // EM_EXGETSEL
        cp
    };
    select(0);
    let first = selected();
    w.slot.picking_source.set(true);
    assert!(key(9));
    assert_eq!(selected(), first);
    w.slot.picking_source.set(false);
    assert!(key(9));
    assert_eq!(selected(), [starts[1] as i32, (starts[1] + "Contact".len()) as i32]);
    select(0); observe(); assert!(key(13)); check_editor(); // Enter on selected RichEdit anchor
    let labels = super::locale::Catalogs::current();
    let (compose, copy) = (labels.compose, labels.copy_email_link);
    select(0); OBSERVE_SENDER_MENU.set(Some((w.hwnd,Some(0)))); observe();
    assert!(key(0x5d)); assert_eq!(SENDER_ITEMS.take(), [format!("{compose} — office+tag@example.invalid"), copy.to_owned()]); check_editor();
    assert!(writes.borrow().is_empty());
    // All three anchors read "Contact". A popup distinguishes the decoded primary path,
    // but no query recipient, subject or body becomes native menu text. A doubled '&'
    // in GetMenuStringW is the literal ampersand, not a new user-controlled mnemonic.
    select(1); OBSERVE_SENDER_MENU.set(Some((w.hwnd,Some(1))));
    assert!(key(0x5d));
    assert_eq!(SENDER_ITEMS.take(), [format!("{compose} — réception&&dock@example.invalid"), copy.to_owned()]);
    assert_eq!(writes.borrow().as_slice(), ["réception&dock@example.invalid"]);
    select(2); OBSERVE_SENDER_MENU.set(Some((w.hwnd,None)));
    assert!(key(0x5d)); assert_eq!(SENDER_ITEMS.take(), [compose.to_owned()]);

    // EN_LINK clicks post to the owner: no modal under RichEdit's notification.
    // A fresh click works; the same target after a source revision cannot open another editor.
    let click = || {
        SetFocus(h); SendMessageW(h,0xb1,from,from as isize);
        let mut pt = Point::default();
        SendMessageW(h,0xd6,&mut pt as *mut Point as usize,(from+2) as isize);
        let pos = (u32::from((pt.y+2) as u16)<<16 | u32::from((pt.x+1) as u16)) as isize;
        SendMessageW(h,0x201,1,pos); SendMessageW(h,0x202,0,pos);
        w.take_post(POINTER_MENU)
    };
    let p = click(); observe();
    SendMessageW(w.hwnd,p.message,p.w_param,p.l_param); check_editor();
    let old = click();
    f.exec(c"UPDATE messages SET subject='Changed after release' WHERE id=10");
    observe(); SendMessageW(w.hwnd,old.message,old.w_param,old.l_param);
    assert_eq!(OBSERVE_REPLY.replace(0), w.hwnd); // no editor even with the same displayed text/index
    CLOSE_WITHOUT_SAVE.set(false);
    assert!(REPLY_FIELDS.take().is_none());
}

// Reuse the existing HWND fixture's isolated draft store and modal observer.
unsafe fn forward_button_and_shortcut_open_only_the_current_plain_source() {
    use crate::catalog::StockLabel;
    use super::view::FORWARD;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD flags TEXT DEFAULT 'X_DOWNLOADED_FULL';
        ALTER TABLE messages ADD attachment_count INTEGER DEFAULT 0;
        ALTER TABLE messages ADD mime_type TEXT DEFAULT 'text/plain';
        ALTER TABLE messages ADD message_id TEXT;
        ALTER TABLE message_parts ADD decoded_body_size INTEGER;
        UPDATE messages SET message_id='<own-a@fixture.invalid>' WHERE id=10;
        UPDATE message_parts SET header=CAST('From: author@example.invalid'||char(13,10)||
            'To: Old <old@example.invalid>'||char(13,10)||'Bcc: blind@example.invalid'||char(13,10)||
            'References: <ancestor@fixture.invalid>'||char(13,10) AS BLOB),decoded_body_size=length(data);
        INSERT INTO message_parts(id,root,parent,mime_type,encoding,charset,data_location,data,seq,header,decoded_body_size)
            SELECT 21,21,parent,mime_type,encoding,charset,data_location,CAST('Second body.'||char(10)||'-- '||char(10)||'Signed.' AS BLOB),
                seq,header,NULL FROM message_parts WHERE id=20;
        UPDATE message_parts SET decoded_body_size=length(data) WHERE id=21;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id,message_id)
            VALUES(12,1,'Fixture subject',0,0,1699999980,21,'<own-b@fixture.invalid>');");
    let w = Window::new(App::open(&f.path()));
    w.show_offscreen();
    let width = (2200 * GetDpiForWindow(w.hwnd).max(96) / 96) as i32;
    SetWindowPos(w.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE);
    let feed = w.item(FEED);
    let reader = w.item(READER);
    let id = i32::from(FORWARD);
    let select = |index| {
        SendMessageW(feed, LB_SETCURSEL, index, 0);
        SendMessageW(w.hwnd, WM_COMMAND, FEED as usize | (usize::from(LBN_SELCHANGE) << 16), feed);
    };
    let key = |target, repeat| super::dispatch_reader_key(&w.slot, &Msg { hwnd: target,
        message: 0x0102, w_param: usize::from(b'f'), l_param: if repeat {1<<30} else {1}, ..Default::default() });
    select(0);
    assert!(!w.visible(id));
    w.await_body("Fixture body.");
    let a = w.item(id);
    assert!(w.visible(id));
    assert_ne!(GetWindowLongPtrW(a, -16) as u32 & WS_TABSTOP, 0);
    assert_eq!(w.text(id), super::locale::Catalogs::current().forward);
    OBSERVE_REPLY.set(w.hwnd);
    SendMessageW(a, 0x00f5, 0, 0); // real native push button: opens the normal draft dialog
    let first_fields = REPLY_FIELDS.take().unwrap();
    assert!(first_fields[4].as_deref().unwrap().ends_with("Fixture body."));
    let drafts = crate::draft::Drafts::open(&f.path()).unwrap();
    let first = drafts.list().unwrap();
    assert_eq!(first.len(), 1);
    assert_ne!(PostMessageW(w.hwnd, WM_COMMAND, usize::from(FORWARD), a), 0);
    select(1);
    assert!(!w.visible(id));
    w.await_body("Second body.");
    let b = w.item(id);
    assert!(w.visible(id) && b != a);
    let mut retired = Msg::default();
    assert_ne!(PeekMessageW(&mut retired, w.hwnd, WM_COMMAND, WM_COMMAND, 1), 0);
    assert_eq!((retired.w_param, retired.l_param), (usize::from(FORWARD), a));
    OBSERVE_REPLY.set(w.hwnd);
    DispatchMessageW(&retired);
    assert_eq!(OBSERVE_REPLY.replace(0), w.hwnd);
    assert!(REPLY_FIELDS.take().is_none());
    SetFocus(feed);
    assert!(!key(feed,false)); // Browsing a row is not a reader shortcut.
    SetFocus(reader);
    assert!(!key(reader,true));
    OBSERVE_REPLY.set(w.hwnd);
    if super::ime_open(reader) {
        for letter in b"jpnkrcf" {
            assert!(!super::dispatch_reader_key(&w.slot, &Msg { hwnd: reader,
                message: 0x0102, w_param: usize::from(*letter), ..Default::default() }));
        }
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, 12);
        assert!(REPLY_FIELDS.take().is_none()); // only the explicit button opens the dialog
        SendMessageW(b, 0x00f5, 0, 0);
    } else {
        assert!(key(reader,false));
    }
    let [to,cc,bcc,subject,body] = REPLY_FIELDS.take().unwrap().map(Option::unwrap);
    assert!(to.is_empty() && cc.is_empty() && bcc.is_empty());
    assert_eq!(subject, "Fwd: Fixture subject");
    assert!(body.starts_with("\r\n") && body.contains("old@example.invalid") && !body.contains("blind@example.invalid"));
    assert!(body.ends_with("Second body.\r\n-- \r\nSigned."));
    let ids = super::locale::preferred_ids();
    let ids: Vec<_> = ids.iter().map(String::as_str).collect();
    let (title, retitled, focus, _) = EDITOR_TITLE.take().unwrap();
    assert_eq!(title.as_deref(), Some(StockLabel::ForwardTitle.label(&ids)));
    assert_eq!(retitled, title); assert!(focus);
    let saved = drafts.list().unwrap();
    assert_eq!(saved.len(), 2);
    let second = saved.iter().find(|r| r.key.id != first[0].key.id).unwrap();
    let reopened = drafts.resume(second.key.id).unwrap();
    let thread = reopened.fields().in_reply_to.as_ref().unwrap();
    assert_eq!(thread.message_id(), "<own-b@fixture.invalid>");
    assert_eq!(thread.references().as_deref(), Some("<own-b@fixture.invalid>"));

    // The first page and HWND still look unchanged, but the backing source no
    // longer qualifies. A native click must not create or seed another editor.
    f.exec(c"UPDATE messages SET attachment_count=1 WHERE id=12;");
    OBSERVE_REPLY.set(w.hwnd);
    SendMessageW(b, 0x00f5, 0, 0); // BM_CLICK
    assert_eq!(OBSERVE_REPLY.replace(0), w.hwnd);
    assert!(!w.visible(id) && w.visible(NOTICE));
    assert_eq!(w.text(NOTICE), StockLabel::SourceUnavailable.label(&ids));
    assert_eq!(drafts.list().unwrap().len(), 2);
    SendMessageW(w.hwnd, WM_COMMAND, REFRESH, 0); // foreground re-read of this physical fixture
    w.await_reader(|| w.text(READER).contains("Second body.") && !w.visible(id));
    select(0);
    w.await_body("Fixture body.");
    assert!(w.visible(id) && w.item(id) != b);
}

unsafe fn queued_reply_stays_with_the_button_that_advertised_it() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET header=CAST('From: a@example.invalid'||char(13,10) AS BLOB);
        INSERT INTO message_parts SELECT 21,21,parent,mime_type,display_name,encoding,charset,data_location,
            data,seq,CAST('From: b@example.invalid'||char(13,10) AS BLOB),content_id FROM message_parts WHERE id=20;
        INSERT INTO messages VALUES(12,1,'Fixture subject',0,0,1699999980,21,NULL);");
    let w = Window::new(App::open(&f.path()));
    w.show_offscreen();
    let width = (2200 * GetDpiForWindow(w.hwnd).max(96) / 96) as i32;
    SetWindowPos(w.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE);
    let id = super::view::REPLY;
    let feed = w.item(FEED);
    let select = |index, message| {
        SendMessageW(feed, LB_SETCURSEL, index, 0);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        w.consume_open();
        w.await_reader(|| w.visible(i32::from(id)) && w.slot.view.borrow().as_ref().unwrap()
            .header_key().is_some_and(|key| key.id == message));
        w.item(i32::from(id))
    };
    let a = select(0, 10);
    assert_ne!(PostMessageW(w.hwnd, WM_COMMAND, usize::from(id), a), 0);
    let b = select(1, 12); // same folder, subject and body; different genuine Reply
    assert_ne!(a, b);
    w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(super::locale::Catalogs::resolve(&["fr"]));
    SendMessageW(w.hwnd, WM_SIZE, 0, 0);
    assert_eq!(w.item(i32::from(id)), b); // same offer, same native keyboard/AT target

    let mut stale = Msg::default();
    assert_ne!(PeekMessageW(&mut stale, w.hwnd, WM_COMMAND, WM_COMMAND, 1), 0);
    assert_eq!((stale.w_param, stale.l_param), (usize::from(id), a));
    OBSERVE_REPLY.set(w.hwnd);
    DispatchMessageW(&stale);
    assert_eq!(OBSERVE_REPLY.replace(0), w.hwnd, "retired HWND opened a reply");
    assert!(REPLY_FIELDS.take().is_none());
    OBSERVE_REPLY.set(w.hwnd);
    SendMessageW(w.hwnd, WM_COMMAND, usize::from(id), b); // live AT: no preceding key/mouse press
    assert_eq!(REPLY_FIELDS.take().unwrap()[0].as_deref(), Some("b@example.invalid"));

    // A WS_CHILD cannot be created without a parent. A later ordinary bind
    // of the identical visit must recover, not cache that failed creation.
    let mut control = super::participants::activation::PublishedButton::new(w.hwnd, 0x7330, "Fixture action").unwrap();
    let placeholder = control.hwnd();
    assert!(control.bind(0, 0x7330, "Fixture action", Some(1)).is_err());
    assert!(!control.accepts(placeholder, Some(&1)));
    assert!(control.bind(w.hwnd, 0x7330, "Fixture action", Some(1)).unwrap());
    assert_ne!(control.hwnd(), placeholder);
    assert!(control.accepts(control.hwnd(), Some(&1)));
}

#[test]
fn compact_back_restores_the_open_message_after_split_browsing() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(12,1,'Second row',0,0,1000,NULL,NULL);");
    unsafe {
        let window = Window::new(App::open(&fixture.path()));
        let resize = |width: u32| {
            let width = (width * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, width, 640,
                SWP_NOZORDER | SWP_NOACTIVATE), 0);
        };
        resize(2200);
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        let escape = Msg { hwnd: window.item(READER), message: WM_KEYDOWN, w_param: 0x1b,
            ..Default::default() };
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape));
        resize(320);
        assert!(window.visible(BACK));
        SetFocus(window.item(BACK));
        assert_eq!(GetFocus(), window.item(BACK));
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape)); // queued for the old focus
        assert!(window.visible(BACK) && !window.visible(FEED));
        SetFocus(escape.hwnd);
        assert_eq!(GetFocus(), escape.hwnd);
        window.slot.picking_source.set(true);
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape));
        window.slot.picking_source.set(false);
        {
            let _publication = window.slot.view.borrow_mut();
            assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape));
        }
        assert!(!super::dispatch_back(&window.slot, window.hwnd,
            &Msg { hwnd: 0, ..escape }));
        assert!(super::dispatch_back(&window.slot, window.hwnd, &escape));
        assert!(window.visible(FEED) && !window.visible(BACK));
        assert_eq!(GetFocus(), feed);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape));
        resize(2200); // Compact Back retained the reader for the split layout.
        let key = window.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        assert!(window.visible(SENDER));
        SetFocus(window.item(SENDER)); // the enabled Details button, not the RichEdit
        assert_eq!(GetFocus(), window.item(SENDER));
        resize(320); // single == Feed: the focused header button is withdrawn
        assert!(!window.visible(SENDER) && window.visible(FEED));
        assert_eq!(GetFocus(), feed);
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key(), Some(key));
        resize(2200);
        assert_eq!(GetFocus(), feed);
        assert!(window.visible(SENDER));
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &Msg { hwnd: feed, ..escape }));
        SetFocus(escape.hwnd);
        assert!(super::dispatch_back(&window.slot, window.hwnd, &escape));
        assert!(window.slot.view.borrow().as_ref().unwrap().header_key().is_none());
        assert!(window.visible(READER) && window.visible(FEED) && !window.visible(SENDER));
        assert_eq!(GetFocus(), feed);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        assert!(!super::dispatch_back(&window.slot, window.hwnd, &escape));
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        window.await_body("Fixture body.");
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id, 10);
    }
}

#[test]
fn compact_reader_moves_inside_the_page_without_stealing_text_selection() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(12,1,'Second row',0,0,1000,NULL,NULL);");
    unsafe {
        let window = Window::new(App::open(&fixture.path()));
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        let body = window.item(READER);
        let back = window.item(BACK);
        let send = |hwnd, message, w_param| super::dispatch_reader_key(&window.slot,
            &Msg { hwnd, message, w_param, ..Default::default() });
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        window.await_body("Fixture body.");
        SetFocus(body);
        assert!(!send(body, 0x0102, b'p' as usize)); // first row
        assert!(!send(body, WM_KEYDOWN, 0x27)); // the native text caret owns Right
        SendMessageW(body, 0x00b1, 0, 3); // EM_SETSEL
        assert!(!send(body, 0x0102, b'n' as usize));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        SendMessageW(body, 0x00b1, 0, 0);
        assert!(send(body, 0x0102, b'k' as usize));
        assert_eq!(GetFocus(), body);
        assert_eq!(window.text(SENDER), "Second row");
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        assert!(!send(body, 0x0102, b'n' as usize)); // final row
        SetFocus(back);
        assert!(send(back, WM_KEYDOWN, 0x25));
        assert_eq!(GetFocus(), back);
        assert_eq!(window.text(SENDER), "Fixture subject");
        assert!(send(back, WM_KEYDOWN, 0x27));
        assert!(!send(back, 0x0102, b'J' as usize));
        assert!(send(back, 0x0102, b'j' as usize));
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
    }
}

#[test]
fn wide_reader_shortcuts_keep_focus_and_follow_the_open_message() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list) VALUES
            (12,1,'Middle',0,0,1000,'middle@example.invalid;'||char(1)||'Middle sender'),
            (13,1,'Last',0,0,900,NULL);");
    unsafe {
        let window = Window::new(App::open(&f.path()));
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        let body = window.item(READER);
        let send = |hwnd, message, w_param| super::dispatch_reader_key(&window.slot,
            &Msg { hwnd, message, w_param, ..Default::default() });
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        window.await_body("Fixture body.");
        SendMessageW(window.item(BACK), 0x00f5, 0, 0);
        let wide = (2200 * GetDpiForWindow(window.hwnd).max(96) / 96) as i32;
        assert_ne!(SetWindowPos(window.hwnd, 0, -30_000, -30_000, wide, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        assert!(!window.visible(BACK));
        SetFocus(feed);
        SendMessageW(feed, LB_SETCURSEL, 2, 0);
        let active = || window.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        let first = active();
        assert!(!send(feed, 0x0102, b'p' as usize));
        SetFocus(body);
        assert!(!send(body, WM_KEYDOWN, 0x27)); // native Right
        SendMessageW(body, 0x00b1, 0, 3); // EM_SETSEL
        assert!(!send(body, 0x0102, b'n' as usize));
        assert_eq!(active(), first);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 2);
        SendMessageW(body, 0x00b1, 0, 0);
        window.slot.picking_source.set(true);
        assert!(!send(body, 0x0102, b'n' as usize));
        window.slot.picking_source.set(false);
        EnableWindow(window.hwnd, 0);
        assert!(!send(body, 0x0102, b'n' as usize));
        assert_eq!(active(), first);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 2);
        EnableWindow(window.hwnd, 1);
        SetFocus(body);
        assert!(send(body, 0x0102, b'n' as usize));
        assert_eq!(active().id, 12);
        assert_eq!(GetFocus(), body);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        assert!(window.visible(SENDER_ADDRESS));
        assert_eq!(window.text(SENDER_ADDRESS), "middle@example.invalid");
        assert!(send(body, 0x0102, b'j' as usize));
        let again = active();
        assert_eq!(again.id, 10);
        assert!(!window.visible(SENDER_ADDRESS));
        SendMessageW(feed, 0x0182, 2, 0); // LB_DELETESTRING: the mounted list no longer matches.
        assert!(!send(body, 0x0102, b'k' as usize));
        assert_eq!(active(), again);
        assert_eq!(GetFocus(), body);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
    }
}

#[test]
fn crossing_a_flag_sorted_boundary_can_regroup_the_page_just_prepared_for_the_reader() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN uid TEXT;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<599)
          INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
          SELECT x,1,'Edge '||x,0,0,x,20 FROM n;
        UPDATE messages SET uid='fixture-'||id;");
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let dpi = GetDpiForWindow(w.hwnd).max(96) as i32;
        SetWindowPos(w.hwnd,0,-30000,-30000,2200*dpi/96,480*dpi/96,SWP_NOZORDER | SWP_NOACTIVATE);
        let feed = w.item(FEED);
        let body = w.item(READER);
        let activate = |pos| {
            SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,pos,0);
            SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
        };
        SendMessageW(w.hwnd,WM_COMMAND,super::view::SORT_UNREAD.into(),0);
        activate(0); w.await_body("Fixture body.");
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,10);
        f.exec(c"UPDATE messages SET read=1 WHERE id=10;");
        SendMessageW(w.hwnd,WM_COMMAND,REFRESH,0);
        activate(1); activate(499); // at the old boundary, id 101; id 10 still ranks first
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,101);
        SetFocus(body);
        assert!(super::dispatch_reader_key(&w.slot,&Msg {hwnd:body,message:0x102,w_param:b'n'.into(),..Default::default()}));
        // The staged next page had one row, id 100. Releasing id 10 moves id 100
        // onto the full first page: never leave the obsolete one-row HWND mounted.
        assert_eq!(w.slot.view.borrow().as_ref().unwrap().header_key().unwrap().id,100);
        assert_eq!(SendMessageW(feed,0x18b,0,0),500);
        assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),499);
        assert_eq!(feed_subjects(&w).last().map(String::as_str),Some("Edge 100"));
        assert_eq!(GetFocus(),body);
    }
}

#[test]
fn adjacent_reader_page_rebinds_the_list_and_retires_queued_activations() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<599)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,message_part_id)
        SELECT x,1,'edge',0,0,20 FROM n;");
    unsafe {
        let window = Window::new(App::open(&f.path()));
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        let body = window.item(READER);
        SendMessageW(feed, LB_SETCURSEL, 499, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        let active = || window.slot.view.borrow().as_ref().unwrap().header_key().unwrap();
        let old_generation = GetWindowLongPtrW(feed, GWLP_USERDATA);
        assert_eq!(active().id, 101);
        SetFocus(body);
        let send = |letter: u8| super::dispatch_reader_key(&window.slot,
            &Msg { hwnd: body, message: 0x0102, w_param: letter.into(), ..Default::default() });
        assert!(send(b'n'));
        let last = active();
        assert_eq!(last.id, 100);
        assert_eq!(GetFocus(), body);
        assert_eq!(SendMessageW(feed, 0x018b, 0, 0), 1); // LB_GETCOUNT
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 0);
        SendMessageW(window.hwnd, feed::ACTIVATE, 0, old_generation);
        assert_eq!(active(), last);
        assert!(!send(b'n'));
        assert!(send(b'p'));
        assert_eq!(active().id, 101);
        assert_eq!(GetFocus(), body);
        SendMessageW(window.item(BACK), 0x00f5, 0, 0);
        assert_eq!(GetFocus(), feed);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 499);
    }
}

#[test]
fn calendar_refresh_updates_native_row_names_without_changing_the_reader() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(12,1,'Second',0,0,1000,NULL,NULL);
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<170)
        INSERT INTO messages(id,folder_id,subject,deleted,empty) SELECT x,1,'Older',0,0 FROM n;");
    let app = App::open(&fixture.path());
    let stamp = app.messages[0].2.timestamp_ms.unwrap();
    unsafe {
        let window = Window::new(app);
        ShowWindow(window.hwnd, SW_SHOW);
        let feed = window.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 0x0d, 1);
        window.consume_open();
        let key = window.slot.view.borrow().as_ref().unwrap().header_key();
        let reader_date = window.text(0x7310);
        assert!(!reader_date.is_empty());
        let focus = GetFocus();
        SendMessageW(feed, LB_SETCURSEL, 1, 0);
        let date_and_name = |day| {
            let mut dates = super::rows::Dates::at_millis(day);
            window.slot.view.borrow_mut().as_mut().unwrap().refresh_clock(&mut dates);
            let rows = window.slot.rows.borrow();
            let date = rows.paint_row(0).date.to_vec();
            assert_eq!(window.text(0x7310), String::from_utf16(&date).unwrap());
            assert!(!date.is_empty());
            let length = SendMessageW(feed, 0x18a, 0, 0); // LB_GETTEXTLEN
            assert!((1..2048).contains(&length));
            let mut name = vec![0; length as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, 0, name.as_mut_ptr() as isize), length);
            assert!(name.windows(date.len()).any(|part| part == date.as_slice()));
            (date, name)
        };
        let today = date_and_name(stamp);
        let yesterday = date_and_name(stamp + 86_400_000);
        assert_ne!(today, yesterday);
        assert_eq!(yesterday, date_and_name(stamp + 86_400_000));
        SendMessageW(window.hwnd, 0x001e, 0, 0); // Ordinary clock-change handler restores local time.
        assert_eq!(GetFocus(), focus);
        assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 1);
        assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key(), key);
        assert_eq!(window.text(0x7310), reader_date);

        use crate::{calendar::InboxDateFormat::{self, Contextual, Full, Iso}, catalog::StockLabel};
        use super::{locale::{menu_caption, mnemonic, Catalogs}, view::{DATE_MENU, DATE_CONTEXT}};
        let settings = GetSubMenu(GetMenu(window.hwnd), 1);
        let menu_name = |id: u16| {
            let mut text = [0u16; 256];
            let n = GetMenuStringW(settings, u32::from(id), text.as_mut_ptr(), 256, 0);
            assert!(n > 0);
            String::from_utf16(&text[..n as usize]).unwrap()
        };
        let radio = |menu, selected| {
            for mode in InboxDateFormat::ALL {
                let state = GetMenuState(menu, u32::from(DATE_CONTEXT) + u32::from(mode.index()), 0);
                assert_ne!(state, u32::MAX);
                assert_eq!(state & 8 != 0, mode == selected);
            }
        };
        let published = || {
            let rows = window.slot.rows.borrow();
            let date = String::from_utf16(rows.paint_row(0).date).unwrap();
            let n = SendMessageW(feed, 0x18a, 0, 0);
            assert!((1..1024).contains(&n));
            let mut name = vec![0; n as usize + 1];
            assert_eq!(SendMessageW(feed, 0x189, 0, name.as_mut_ptr() as isize), n);
            assert!(String::from_utf16(&name[..n as usize]).unwrap().contains(&date));
            assert!(!date.is_empty());
            assert!(rows.paint_row(3).date.is_empty());
            date
        };
        window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["fr"]));
        assert_eq!(menu_name(DATE_MENU), menu_caption(StockLabel::DateTimeFormat.label(&["fr"]), 'd'));
        for (mode, key) in InboxDateFormat::ALL.into_iter().zip(['c','f','i']) {
            assert_eq!(menu_name(DATE_CONTEXT + u16::from(mode.index())), mnemonic(mode.label(&["fr"]), key));
        }
        SendMessageW(feed, LB_SETCURSEL, 27, 0);
        SendMessageW(feed, LB_SETTOPINDEX, 23, 0);
        let interaction = GetWindowLongPtrW(feed, GWLP_USERDATA);
        radio(settings, Contextual);
        let contextual = published();
        for mode in [Full, Iso] {
            SendMessageW(window.hwnd, WM_COMMAND, usize::from(DATE_CONTEXT) + usize::from(mode.index()), 0);
            radio(settings, mode);
            let date = published();
            if mode == Full {
                assert_ne!(date, contextual);
            } else {
                assert_eq!(date.len(), 16); // 2023 local Gregorian minute, even under a French UI
                assert!(date.is_ascii() && date.as_bytes()[10] == b' ' && date.as_bytes()[13] == b':');
                // A failed date-only write must restore exactly the mounted ISO date and name.
                let appearance = window.slot.rows.borrow().appearance;
                let mut view = window.slot.view.borrow_mut();
                let v = view.as_mut().unwrap();
                v.change_appearance(crate::store::InboxAppearance { date_format: Contextual, ..appearance },
                    || Err("Date choice rejected".into()));
                assert_eq!(v.take_error().as_deref(), Some("Date choice rejected"));
                drop(view);
                assert_eq!(published(), date);
                radio(settings, Iso);
            }
            assert_eq!(super::prefs::date_format(), mode);
            assert_eq!(SendMessageW(feed, LB_GETCURSEL, 0, 0), 27);
            assert_eq!(SendMessageW(feed, LB_GETTOPINDEX, 0, 0), 23);
            assert_eq!(GetWindowLongPtrW(feed, GWLP_USERDATA), interaction);
            assert_eq!(GetFocus(), focus);
            assert_eq!(window.slot.view.borrow().as_ref().unwrap().header_key(), key);
            assert_eq!(window.text(0x7310), reader_date);
        }
        let iso = published();
        drop(window);
        let next = Window::new(App::open(&fixture.path()));
        radio(GetSubMenu(GetMenu(next.hwnd),1), Iso);
        assert_eq!(String::from_utf16(next.slot.rows.borrow().paint_row(0).date).unwrap(), iso);
    }
}

#[test]
fn expanded_folder_descriptions_belong_only_to_the_native_popup_items() {
    use super::{folder_descriptions::{list,probe},locale::Catalogs};
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN flagged INTEGER DEFAULT 0;
        INSERT INTO folders VALUES(3,'Twin','one',1,'regular'),(4,'Twin','two',1,'regular');
        INSERT INTO messages(id,folder_id,subject,empty,deleted,read,flagged)
          VALUES(31,3,'Unread',0,0,0,0),(32,3,'Both',0,0,0,1),(41,4,'Star only',0,0,1,1)");
    let app=App::open(&f.path());
    let index=|id| app.folders.iter().position(|r|r.id==id).unwrap() as i32;
    let (a,b)=(index(3),index(4));
    unsafe {
        let w=Window::new(app);
        w.show_offscreen();
        let wide_px=(2200*GetDpiForWindow(w.hwnd).max(96)/96) as i32;
        assert_ne!(SetWindowPos(w.hwnd,0,-30_000,-30_000,wide_px,640,SWP_NOZORDER|SWP_NOACTIVATE),0);
        assert!(w.visible(FOLDERS) && w.visible(RAIL));
        let combo=w.item(FOLDERS);
        let rail=w.item(RAIL);
        w.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(Catalogs::resolve(&["en"]));
        let labels=crate::catalog::FolderCountLabels::from_ids(&["en"]);
        let desc=|u,s| labels.description(Some(u),Some(s),|n|n.to_string());
        let list=list(combo).unwrap();
        let before=probe::get(combo,0);
        let old_rail=probe::get(rail,a+1);
        let default_a=probe::get(list,a+1);
        assert_eq!(default_a.0.as_deref(),Some("Twin"));
        SetFocus(combo);
        SendMessageW(combo,0x14f,1,0); // CB_SHOWDROPDOWN, normal CBN_DROPDOWN
        assert_ne!(SendMessageW(combo,0x157,0,0),0);
        assert_eq!(probe::get(list,a+1),(Some("Twin".into()),desc(2,1)));
        assert_eq!(probe::get(list,b+1),(Some("Twin".into()),desc(0,1)));
        assert_eq!(probe::get(rail,a+1),old_rail);
        assert_eq!(probe::get(combo,0),before);
        SendMessageW(combo,0x14e,b as usize,0); // browse without committing
        f.exec(c"UPDATE messages SET read=1,flagged=0 WHERE folder_id=3;
                 UPDATE messages SET read=0 WHERE folder_id=4");
        let (menu,pos)=menu_leaf(w.hwnd,REFRESH as u16);
        SendMessageW(w.hwnd,0x126,pos,menu); // genuine offline foreground Check mail
        assert_ne!(SendMessageW(combo,0x157,0,0),0);
        assert_eq!(SendMessageW(combo,0x147,0,0),b as isize);
        assert_eq!(GetFocus(),combo);
        assert_eq!(probe::get(list,a+1),default_a);
        assert_eq!(probe::get(list,b+1),(Some("Twin".into()),desc(1,1)));
        SendMessageW(combo,0x14f,0,0);
        assert_ne!(probe::get(list,b+1).1,desc(1,1));
        assert_eq!(probe::get(rail,a+1),old_rail);
        assert_eq!(probe::get(combo,0),before);
        // Structural reorder retires the shown popup before its old child index
        // can be reused. Reopen to see the same folder at its new native index.
        SendMessageW(combo,0x14f,1,0);
        f.exec(c"UPDATE folders SET name='A moved option' WHERE id=4");
        SendMessageW(w.hwnd,0x126,pos,menu);
        assert_eq!(SendMessageW(combo,0x157,0,0),0);
        assert_ne!(probe::get(list,b+1).1,desc(1,1));
        SendMessageW(combo,0x14f,1,0);
        let name=wide("A moved option");
        let new=SendMessageW(combo,0x158,usize::MAX,name.as_ptr() as isize); // CB_FINDSTRINGEXACT
        assert!(new>=0 && new!=isize::try_from(b).unwrap());
        assert_eq!(probe::get(list,new as i32+1),(Some("A moved option".into()),desc(1,1)));
        SendMessageW(combo,0x14f,0,0);
    }
}

#[test]
fn independent_windows_commit_only_the_divider_they_moved() {
    use super::splitters::{BEGIN_DRAG, DRAG_TO, END_DRAG, NUDGE};
    let f = Fixture::new();
    f.populate();
    let legacy_feed = 2600.125;
    super::prefs::fixture_legacy_widths(104., legacy_feed);
    unsafe {
        let resize = |w: &Window, logical: u32| {
            let width = (logical * GetDpiForWindow(w.hwnd).max(96) / 96) as i32;
            assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, width, 640, SWP_NOZORDER | SWP_NOACTIVATE), 0);
        };
        let open = || {
            let w = Window::new(App::open(&f.path()));
            w.show_offscreen();
            resize(&w, 3600);
            w
        };
        let widths = |w: &Window| [RAIL, FEED].map(|id| {
            let mut r = Rect::default();
            assert_ne!(GetWindowRect(w.item(id), &mut r), 0);
            r.right - r.left
        });
        let deliver = |w: &Window, kind| {
            let m = w.take_post(kind);
            SendMessageW(w.hwnd, kind, m.w_param, m.l_param);
        };
        let a = open();
        let b = open();
        let original = widths(&a);
        let scale = GetDpiForWindow(a.hwnd).max(96) as f32 / 96.;
        assert_eq!(original, [104., legacy_feed].map(|v| (v * scale).round() as i32));
        assert_eq!(widths(&b), original);

        SendMessageW(a.item(FOLDER_DIVIDER), WM_KEYDOWN, if super::prefs::rtl() { 0x25 } else { 0x27 }, 1);
        deliver(&a, NUDGE);
        let folders = widths(&a)[0];
        assert!(folders > original[0]);
        assert_eq!(widths(&b), original); // B's in-memory folder width is stale.
        let handle = b.item(FEED_DIVIDER);
        SendMessageW(handle, 0x0201, 1, 1); // press; capture the native slider
        deliver(&b, BEGIN_DRAG);
        SendMessageW(handle, 0x0200, 1, 33);
        deliver(&b, DRAG_TO);
        let feed = widths(&b)[1];
        assert_ne!(feed, original[1]);
        let mut during = smallthingz_native_ui::mail::adaptive_layout::PaneState::default();
        super::prefs::load(&mut during);
        let (saved_folders, saved_feed) = during.remembered_widths();
        assert_eq!((saved_folders * scale).round() as i32, folders);
        assert_eq!(saved_feed, legacy_feed); // movement isn't committed yet: still the legacy fallback
        SendMessageW(handle, 0x001f, 0, 0); // WM_CANCELMODE releases capture and finishes this drag
        deliver(&b, END_DRAG);

        // A's clamped display is neither its logical preference nor B's newer value.
        // Queue a genuine move and return at the original HWND position before delivering either.
        resize(&a, 2200);
        let clamped = widths(&a)[1];
        assert!(clamped < original[1]);
        let stale = a.item(FEED_DIVIDER);
        SendMessageW(stale, 0x0201, 1, 1);
        deliver(&a, BEGIN_DRAG);
        let mirrored = GetWindowLongPtrW(stale, -20) as u32 & 0x0040_0000 != 0;
        let inward: i16 = if super::prefs::rtl() != mirrored { 33 } else { -31 };
        SendMessageW(stale, 0x0200, 1, inward as u16 as isize);
        SendMessageW(stale, 0x0200, 1, 1);
        deliver(&a, DRAG_TO);
        assert!(widths(&a)[1] < clamped);
        deliver(&a, DRAG_TO);
        assert_eq!(widths(&a)[1], clamped);
        SendMessageW(stale, 0x001f, 0, 0);
        deliver(&a, END_DRAG);
        resize(&a, 3600);
        assert_eq!(widths(&a), [folders, original[1]]); // preserved underlying width, not just pixels
        assert_eq!(widths(&open()), [folders, feed]); // A didn't overwrite B's durable choice

        // A newer keyboard action supersedes a held pointer on the same trackbar.
        SendMessageW(handle, 0x0201, 1, 1);
        deliver(&b, BEGIN_DRAG);
        SendMessageW(handle, WM_KEYDOWN, 0x27, 1);
        deliver(&b, NUDGE);
        let nudged = widths(&b)[1];
        assert_ne!(nudged, feed);
        SendMessageW(handle, 0x0200, 1, 33);
        deliver(&b, DRAG_TO);
        SendMessageW(handle, 0x001f, 0, 0);
        deliver(&b, END_DRAG);
        assert_eq!(widths(&b)[1], nudged);
        assert_eq!(widths(&open()), [folders, nudged]);

        // A native press and motion may both post messages before the top
        // level resizes. Deliver neither until after WM_SIZE is complete.
        let c = open();
        let handle = c.item(FEED_DIVIDER);
        let mirrored = GetWindowLongPtrW(handle, -20) as u32 & 0x0040_0000 != 0;
        let inward: i16 = if super::prefs::rtl() != mirrored { 33 } else { -31 };
        SendMessageW(handle, 0x0201, 1, 1);
        SendMessageW(handle, 0x0200, 1, inward as u16 as isize);
        resize(&c, 3500);
        deliver(&c, BEGIN_DRAG);
        deliver(&c, DRAG_TO);
        deliver(&c, END_DRAG); // resize released native capture
        assert_eq!(widths(&c)[1], nudged);
        assert_eq!(widths(&open()), [folders, nudged]);

        // The same invalidation retires an admitted drag at its last valid
        // movement. A queued extra move cannot persist after the resize.
        SendMessageW(handle, 0x0201, 1, 1);
        deliver(&c, BEGIN_DRAG);
        SendMessageW(handle, 0x0200, 1, inward as u16 as isize);
        deliver(&c, DRAG_TO);
        let moved = widths(&c)[1];
        assert!(moved < nudged);
        SendMessageW(handle, 0x0200, 1, (inward * 4) as u16 as isize);
        resize(&c, 3400);
        deliver(&c, DRAG_TO);
        deliver(&c, END_DRAG);
        assert_eq!(widths(&c)[1], moved);
        assert_eq!(widths(&open()), [folders, moved]);
    }
}

#[test]
fn pointer_press_does_not_retag_child_coordinates_when_focus_resizes_the_window() {
    use super::splitters::{BEGIN_DRAG, DRAG_TO};
    type Sub = unsafe extern "system" fn(Hwnd,u32,usize,isize,usize,usize)->isize;
    #[link(name="comctl32")]
    unsafe extern "system" {
        fn SetWindowSubclass(h:Hwnd, proc:Sub, id:usize, data:usize)->i32;
        fn RemoveWindowSubclass(h:Hwnd, proc:Sub, id:usize)->i32;
        fn DefSubclassProc(h:Hwnd, m:u32, w:usize, l:isize)->isize;
    }
    #[link(name="user32")]
    unsafe extern "system" { fn GetCapture() -> Hwnd; }
    struct ResizeOnFocus { parent: Hwnd, size: i32, resized: Cell<bool> }
    unsafe extern "system" fn resize_on_focus(h:Hwnd,m:u32,w:usize,l:isize,_:usize,data:usize)->isize {
        if m == 0x0007 { // WM_SETFOCUS, on the native slider during mouse-down
            let change = &*(data as *const ResizeOnFocus);
            change.resized.set(SetWindowPos(change.parent, 0, -30_000, -30_000, change.size, 640,
                SWP_NOZORDER | SWP_NOACTIVATE) != 0);
        }
        DefSubclassProc(h,m,w,l)
    }
    let f = Fixture::new();
    f.populate();
    unsafe {
        let w = Window::new(App::open(&f.path()));
        w.show_offscreen();
        let scale = GetDpiForWindow(w.hwnd).max(96);
        let physical = |logical| (logical * scale / 96) as i32;
        assert_ne!(SetWindowPos(w.hwnd, 0, -30_000, -30_000, physical(3300), 640,
            SWP_NOZORDER | SWP_NOACTIVATE), 0);
        let handle = w.item(FEED_DIVIDER);
        SetFocus(w.item(FEED));
        assert_ne!(GetFocus(), handle);

        let change = ResizeOnFocus { parent: w.hwnd, size: physical(3200), resized: Cell::new(false) };
        assert_ne!(SetWindowSubclass(handle, resize_on_focus, 7, &change as *const _ as usize), 0);
        SendMessageW(handle, 0x0201, 1, 1);
        assert_ne!(RemoveWindowSubclass(handle, resize_on_focus, 7), 0);
        assert!(change.resized.get(), "SetFocus must trigger a synchronous geometry change");
        assert_ne!(GetCapture(), handle);
        let mut pending = Msg::default();
        assert_eq!(PeekMessageW(&mut pending, w.hwnd, BEGIN_DRAG, DRAG_TO, 1), 0);

        // A new press on the settled layout still receives ordinary capture.
        SendMessageW(handle, 0x0201, 1, 1);
        assert_eq!(GetCapture(), handle);
        let begin = w.take_post(BEGIN_DRAG);
        assert!(begin.w_param >> 1 > 0);
        SendMessageW(handle, 0x001f, 0, 0);
        assert_ne!(GetCapture(), handle);
    }
}

#[test]
fn native_split_handles_receive_the_top_level_system_color_change() {
    use super::splitters::WM_SYSCOLORCHANGE;
    type Sub = unsafe extern "system" fn(Hwnd,u32,usize,isize,usize,usize)->isize;
    #[link(name="comctl32")]
    unsafe extern "system" {
        fn SetWindowSubclass(h:Hwnd, proc:Sub, id:usize, data:usize)->i32;
        fn DefSubclassProc(h:Hwnd, m:u32, w:usize, l:isize)->isize;
    }
    unsafe extern "system" fn observed(h:Hwnd,m:u32,w:usize,l:isize,_:usize,data:usize)->isize {
        if m == WM_SYSCOLORCHANGE {
            let count = &*(data as *const Cell<u32>);
            count.set(count.get()+1);
        }
        DefSubclassProc(h,m,w,l)
    }
    let f=Fixture::new();
    f.populate();
    // Both counters outlive both HWNDs and the subclass callbacks on destruction.
    let calls=[Cell::new(0u32),Cell::new(0u32)];
    unsafe {
        let window=Window::new(App::open(&f.path()));
        window.show_offscreen();
        let handles=[window.item(FOLDER_DIVIDER),window.item(FEED_DIVIDER)];
        for (&h,calls) in handles.iter().zip(&calls) {
            assert_ne!(SetWindowSubclass(h,observed,1,calls as *const Cell<u32> as usize),0);
        }
        // Compact controls still exist; the next expansion must not use stale colors.
        assert!(!window.visible(FOLDER_DIVIDER) && !window.visible(FEED_DIVIDER));
        SendMessageW(window.hwnd,WM_SYSCOLORCHANGE,0,0);
        assert_eq!(calls.each_ref().map(Cell::get),[1,1]);
        let width=(2200*GetDpiForWindow(window.hwnd).max(96)/96) as i32;
        assert_ne!(SetWindowPos(window.hwnd,0,-30_000,-30_000,width,640,SWP_NOZORDER|SWP_NOACTIVATE),0);
        assert!(window.visible(FOLDER_DIVIDER) && window.visible(FEED_DIVIDER));
        SetFocus(handles[0]);
        let positions=|| handles.map(|h|SendMessageW(h,0x0400,0,0)); // TBM_GETPOS
        let before=positions();
        SendMessageW(window.hwnd,WM_SYSCOLORCHANGE,0,0);
        assert_eq!(calls.each_ref().map(Cell::get),[2,2]);
        assert_eq!(positions(),before);
        assert_eq!(GetFocus(),handles[0]);
        assert_eq!(handles,[window.item(FOLDER_DIVIDER),window.item(FEED_DIVIDER)]);
    }
}

#[test]
fn clipped_feed_subject_reaches_the_original_win32_reader_and_copy_offer() {
    let f = Fixture::new();
    f.populate();
    let prefix = "未".repeat(crate::store::FEED_SUBJECT_CHARS);
    let full = format!("{prefix} 📨 end");
    f.exec(&std::ffi::CString::new(format!("UPDATE messages SET subject='{full}' WHERE id=10")).unwrap());
    unsafe {
        let app = App::open(&f.path());
        assert_eq!(app.messages[0].1, prefix);
        let w = Window::new(app);
        w.show_offscreen();
        let feed = w.item(FEED);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(feed, WM_KEYDOWN, 13, 1);
        w.consume_open();
        w.await_body("Fixture body.");
        let host = w.item(SENDER); // No separate sender: the existing Details button owns the heading.
        assert_eq!(w.text(SENDER), full);
        SetFocus(host);
        let slot = &*w.slot;
        let b = slot.view.borrow();
        let v = b.as_ref().unwrap();
        let offered = v.subject_offer(host).unwrap();
        assert_eq!(v.subject_text(&offered), Some(full));
    }
}

#[test]
fn copy_displayed_reader_heading_uses_the_offered_visit_and_not_the_body_or_sender() {
    #[link(name="user32")]
    unsafe extern "system" { fn GetNextDlgTabItem(parent:Hwnd,child:Hwnd,previous:i32)->Hwnd; }
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list;
        UPDATE messages SET subject='R&D Ω',sender_list='desk@example.invalid;'||char(1)||'Desk' WHERE id=10;
        INSERT INTO message_parts(id,root,parent,mime_type,encoding,charset,data_location,data,seq)
          VALUES(21,21,-1,'text/plain','8bit','utf-8',1,CAST('Second body.' AS BLOB),0),
                (22,22,-1,'text/plain','8bit','utf-8',1,CAST('Third body.' AS BLOB),0),
                (23,23,-1,'text/plain','8bit','utf-8',1,CAST('Another desk.' AS BLOB),0);
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
          VALUES(12,1,'R&D Ω',0,0,1699999998,21),(13,1,'',0,0,1699999997,22),
                (14,1,'R&D Ω',0,0,1699999999,23);
        UPDATE messages SET sender_list='other@example.invalid;'||char(1)||'Another desk' WHERE id=14");
    unsafe {
        let window=Window::new(App::open(&f.path()));
        window.show_offscreen();
        let (root,slot)=(window.hwnd,&*window.slot);
        let width=(2200*GetDpiForWindow(root).max(96)/96) as i32;
        assert_ne!(SetWindowPos(root,0,-30_000,-30_000,width,640,SWP_NOZORDER|SWP_NOACTIVATE),0);
        let feed=window.item(FEED);
        let title=window.item(SUBJECT);
        let sender=window.item(SENDER);
        let body=window.item(READER);
        let open=|i,text| {
            SendMessageW(feed,LB_SETCURSEL,i,0); SendMessageW(feed,WM_KEYDOWN,13,1);
            window.consume_open(); window.await_body(text);
        };
        let writes=RefCell::new(Vec::new());
        let sink=|owner,s:&str| { assert_eq!(owner,root); writes.borrow_mut().push(s.to_owned()); Ok(()) };
        let key=|h,ctrl,lp|super::subject::key(slot,root,
            &Msg { hwnd:h,message:WM_KEYDOWN,w_param:0x43,l_param:lp,..Msg::default() },ctrl,sink);
        let menu=|h,l| {
            let mut v=slot.view.borrow_mut();
            let v=v.as_mut().unwrap();
            v.message(0x7b,h as usize,l,slot.palette.get());
            let Some(super::Modal::SubjectMenu(menu))=v.take_modal() else {panic!("no subject context menu")};
            menu
        };
        open(0,"Fixture body.");
        let labels=super::locale::Catalogs::resolve(&["fr"]);
        let fallback=labels.no_subject;
        slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
        assert_eq!(GetWindowLongPtrW(title,-16) as u32 & 0x10100,0x10100); // TABSTOP + SS_NOTIFY
        let prior=GetNextDlgTabItem(root,title,1);
        assert_ne!(prior,title);
        assert_eq!(GetNextDlgTabItem(root,prior,0),title); // actual dialog tab sequence
        SetFocus(title);
        let old_ime=ImmAssociateContext(title,0);
        assert!(key(title,false,0).is_none());
        key(title,true,0).unwrap().unwrap();
        key(title,true,1<<30).unwrap().unwrap(); // no repeat copy
        ImmAssociateContext(title,old_ime);
        let offered=menu(title,-1); // Shift+F10/Apps-key anchor
        OBSERVE_SENDER_MENU.set(Some((root,None)));
        assert_eq!(offered.chosen(root),None); // Escape: no clipboard side effect
        OBSERVE_SENDER_MENU.set(Some((root,Some(0))));
        assert_eq!(offered.chosen(root),Some(super::subject::Choice::Copy));
        assert_eq!(SENDER_ITEMS.take(),[super::locale::mnemonic(crate::catalog::StockLabel::CopyAction.label(&["fr"]),'c'),
            super::locale::mnemonic(crate::catalog::StockLabel::ShowHeaders.label(&["fr"]),'h')]);
        super::subject::publish(slot,root,&offered.offer,sink).unwrap();
        assert_eq!(GetFocus(),title);
        SetFocus(body);
        assert!(key(body,true,0).is_none()); // RichEdit's own selected-text copy remains native
        SetFocus(sender);
        assert!(key(sender,true,0).is_none()); // contact, not heading
        assert_eq!(writes.borrow().as_slice(),["R&D Ω","R&D Ω"]);
        open(1,"Another desk.");
        assert_eq!(window.item(SUBJECT),title);
        assert_eq!(window.text(SUBJECT),"R&D Ω"); // same actionable HWND AND caption, different visit
        super::subject::publish(slot,root,&offered.offer,sink).unwrap();
        assert_eq!(writes.borrow().len(),2);
        open(2,"Second body.");
        assert!(!window.visible(SUBJECT) && window.visible(SENDER));
        assert_eq!(window.text(SENDER),"R&D Ω"); // same title, different actual reader/host
        super::subject::publish(slot,root,&offered.offer,sink).unwrap();
        assert_eq!(writes.borrow().len(),2);
        let mut r=Rect::default();
        assert_ne!(GetWindowRect(sender,&mut r),0);
        let xy=(u32::from(r.top as u16)<<16)|u32::from(r.left as u16);
        let offered=menu(sender,xy as isize); // pointer on the displayed fallback title
        super::subject::publish(slot,root,&offered.offer,sink).unwrap();
        let mut view=slot.view.borrow_mut();
        let v=view.as_mut().unwrap();
        v.message(WM_COMMAND,SENDER as usize,sender,slot.palette.get());
        assert!(matches!(v.take_modal(),Some(super::Modal::Participants(_)))); // normal click still Details
        drop(view);
        open(3,"Third body.");
        assert_eq!(window.text(SENDER),fallback); // real localized no-subject title
        SetFocus(sender);
        let old_ime=ImmAssociateContext(sender,0);
        key(sender,true,0).unwrap().unwrap();
        ImmAssociateContext(sender,old_ime);
        assert_eq!(writes.borrow().as_slice(),["R&D Ω","R&D Ω","R&D Ω",fallback]);
    }
}

#[test]
fn native_reader_copies_link_target_only_for_its_still_offered_context() {
    use super::reader::{dispatch_input_with,dispatch_popup_with,POINTER_MENU};
    let f=Fixture::new();
    f.populate();
    f.exec(cr#"UPDATE message_parts SET mime_type='text/html',
        data=CAST('near <a href="https://port.example.invalid/dock?tag=1">shipping notice</a> tail' AS BLOB) WHERE id=20"#);
    unsafe {
        let window=Window::new(App::open(&f.path()));
        window.show_offscreen();
        let root=window.hwnd;
        let width=(2200*GetDpiForWindow(root).max(96)/96) as i32;
        assert_ne!(SetWindowPos(root,0,-30_000,-30_000,width,660,SWP_NOZORDER|SWP_NOACTIVATE),0);
        let feed=window.item(FEED);
        SendMessageW(feed,LB_SETCURSEL,0,0); SendMessageW(feed,WM_KEYDOWN,13,1);
        window.consume_open(); window.await_body("shipping notice");
        let h=window.item(READER);
        let text=window.text(READER);
        let (prefix,_)=text.split_once("shipping notice").unwrap();
        let from=prefix.encode_utf16().count();
        let end=from+"shipping notice".len();
        let labels=super::locale::Catalogs::resolve(&["fr"]);
        let captions=[labels.pane(smallthingz_native_ui::mail::pane_labels::PaneLabel::OpenLink),labels.copy_link,labels.copy_link_text];
        window.slot.view.borrow_mut().as_mut().unwrap().refresh_labels(labels);
        SetFocus(h);
        let writes=RefCell::new(Vec::new());
        let sink=|url:&str|{writes.borrow_mut().push(url.to_owned());Ok(())};
        let key=|vk|dispatch_input_with(&window.slot,root,&Msg {
            hwnd:h,message:WM_KEYDOWN,w_param:vk,..Msg::default()
        },sink);
        let choose=|id| OBSERVE_SENDER_MENU.set(Some((root,id)));
        SendMessageW(h,0xb1,from,end as isize);
        choose(Some(1));
        assert!(key(0x5d));
        assert_eq!(SENDER_ITEMS.take().as_slice(),captions);
        assert_eq!(writes.borrow().as_slice(),["https://port.example.invalid/dock?tag=1"]);
        choose(Some(2)); assert!(key(0x5d));
        assert_eq!(writes.borrow_mut().pop().as_deref(), Some("shipping notice"));
        choose(None); assert!(key(0x5d)); // native Escape
        MOVE_LINK_CARET_IN_MENU.set(h);
        choose(Some(1)); assert!(key(0x5d)); // same doc but selection withdrawn during loop
        assert_eq!(writes.borrow().len(),1);
        SendMessageW(h,0xb1,0,end as isize);
        assert!(!key(0x5d)); // mixed range keeps RichEdit's own command, including normal copy
        assert!(!key(0x43));

        // Resolve through the real RichEdit EN_LINK right-down/right-up hit,
        // not a guessed nearest character or the underlying rendered label.
        SendMessageW(h,0xb1,from,from as isize);
        let mut px=Point::default();
        SendMessageW(h,0xd6,&mut px as *mut Point as usize,(from+2) as isize); // EM_POSFROMCHAR v4
        let lp=((px.x+1) as u16 as u32 | (((px.y+2) as u16 as u32)<<16)) as isize;
        SendMessageW(h,0x204,2,lp); SendMessageW(h,0x205,0,lp);
        let msg=window.take_post(POINTER_MENU);
        choose(Some(1)); dispatch_popup_with(&window.slot,root,msg.w_param,msg.l_param,sink);
        assert_eq!(writes.borrow().len(),2);
        // A stale posted ticket or a still-drawn body from an obsolete DB revision
        // cannot copy a former destination. Nothing in this test writes the OS clipboard.
        dispatch_popup_with(&window.slot,root,msg.w_param,msg.l_param,sink);
        f.exec(c"UPDATE messages SET subject='Revised' WHERE id=10");
        SendMessageW(h,0xb1,from,end as isize);
        choose(Some(1)); assert!(key(0x5d));
        assert_eq!(writes.borrow().len(),2);
    }
}

unsafe fn offer_switch_from_settings(window: &Window) -> super::source::Pick {
    let (menu,pos)=menu_leaf(window.hwnd,super::view::SWITCH_ACCOUNT);
    let mut slot=window.slot.view.borrow_mut();
    let view=slot.as_mut().unwrap();
    view.message(0x126,pos,menu,window.slot.palette.get());
    let Some(super::Modal::Pick(p @ super::source::Pick::SwitchAccount {..}))=view.take_modal() else {
        panic!("fresh Settings choice missing");
    };
    p
}

#[test]
fn admitted_settings_choice_reports_unverifiable_origin_without_opening_the_picker() {
    let f=Fixture::new(); f.populate();
    unsafe {
        let w=Window::new(App::open(&f.path())); w.show_offscreen();
        let request=offer_switch_from_settings(&w);
        f.exec(c"PRAGMA application_id=12345"); // same physical file, no longer our account
        assert_eq!(w.slot.pick_source(w.hwnd,request,|_|panic!("cannot capture an origin")).as_deref(),
            Some(crate::store::SOURCE_CHANGED));
        assert_eq!(feed_subjects(&w),["Fixture subject"]);
        assert!(!w.visible(OPEN_ACCOUNT));
    }
}

#[test]
#[ignore = "requires native Windows and permission to create a temporary directory symlink"]
fn an_explicit_new_settings_picker_recovers_the_displaced_mounted_account() {
    use std::{fs,os::windows::fs::symlink_dir};
    let a=Fixture::new(); a.populate();
    let b=Fixture::new(); b.populate(); b.exec(c"UPDATE messages SET subject='Port B' WHERE id=10");
    let c=Fixture::new(); c.populate(); c.exec(c"UPDATE messages SET subject='Port C' WHERE id=10;
        UPDATE message_parts SET data=CAST('Recovered port.' AS BLOB) WHERE id=20");
    let dir=Fixture::new();
    let route=dir.path().with_file_name("route");
    symlink_dir(a.path().parent().unwrap(),&route).unwrap();
    let published=route.join(a.path().file_name().unwrap());
    let move_route=|f:&Fixture| {
        fs::remove_dir(&route).unwrap(); // only unlink the symlink, never the open database
        symlink_dir(f.path().parent().unwrap(),&route).unwrap();
    };
    unsafe {
        let w=Window::new(App::open(&published)); w.show_offscreen();
        let root=w.hwnd;
        let width=(2200*GetDpiForWindow(root).max(96)/96) as i32;
        assert_ne!(SetWindowPos(root,0,-30_000,-30_000,width,640,SWP_NOZORDER|SWP_NOACTIVATE),0);
        let feed=w.item(FEED);
        let open=|| {
            SetFocus(feed); SendMessageW(feed,LB_SETCURSEL,0,0);
            SendMessageW(feed,WM_KEYDOWN,13,1); w.consume_open();
        };
        open(); w.await_body("Fixture body.");
        let key=||w.slot.view.borrow().as_ref().unwrap().header_key();
        let old=key().unwrap();
        let body=w.item(READER); SetFocus(body);
        let offer=||offer_switch_from_settings(&w);
        let retained=|| {
            assert_eq!(key(),Some(old)); assert_eq!(feed_subjects(&w),["Fixture subject"]);
            assert!(w.text(READER).contains("Fixture body."));
            assert_eq!(SendMessageW(feed,LB_GETCURSEL,0,0),0);
            assert_eq!(GetFocus(),body);
        };
        // A healthy A-origin cannot become a recovery authorization while
        // the shell pumps messages. All DBs have the SAME folder/message IDs.
        assert_eq!(w.slot.pick_source(root,offer(),|_| {
            move_route(&b); Ok(Some(published.clone()))
        }).as_deref(),Some(crate::store::SOURCE_CHANGED));
        retained();
        // The fresh recovery picker bound to displaced occupant B also
        // cannot adopt C when it appears during this second dialog.
        assert_eq!(w.slot.pick_source(root,offer(),|_| {
            move_route(&c); Ok(Some(published.clone()))
        }).as_deref(),Some(crate::store::SOURCE_CHANGED));
        retained();
        assert!(w.slot.pick_source(root,offer(),|_| Ok(None)).is_none()); retained();
        let recovery=offer();
        assert!(w.slot.pick_source(root,recovery,|_| Ok(Some(published.clone()))).is_none());
        assert_eq!(feed_subjects(&w),["Port C"]); assert!(key().is_none());
        assert_eq!(GetFocus(),feed);
        assert!(w.slot.pick_source(root,recovery,|_|panic!("retired reader visit")).is_none());
        open(); w.await_body("Recovered port.");
        assert_eq!(key().unwrap().id,old.id); assert_ne!(key(),Some(old));
    }
    fs::remove_dir(route).unwrap();
}
