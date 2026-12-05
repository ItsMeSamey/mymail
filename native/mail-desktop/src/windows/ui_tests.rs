//! These cases require a Windows desktop and its actual common controls and SQLite.
//! The window stays hidden; only the test's private database is created.
use super::{api::*, body, feed, view::View, window_proc, Slot};
use crate::{tests::Fixture, App};
use std::{
    ptr,
    sync::atomic::{AtomicU32, Ordering},
    time::{Duration, Instant},
};

#[link(name = "user32")]
extern "system" {
    fn GetDlgItem(root: Hwnd, id: i32) -> Hwnd;
    fn MsgWaitForMultipleObjects(
        count: u32,
        handles: *const isize,
        all: i32,
        timeout: u32,
        wake: u32,
    ) -> u32;
    fn GetWindowRect(window: Hwnd, bounds: *mut Rect) -> i32;
    fn PeekMessageW(message: *mut Msg, window: Hwnd, first: u32, last: u32, remove: u32) -> i32;
}

const RAIL: i32 = 100;
const FOLDERS: i32 = 101;
const FEED: i32 = 102;
const READER: i32 = 103;
const BACK: i32 = 104;
const STATUS: i32 = 105;
const SUBJECT: i32 = 106;
const SENDER: i32 = 107;
const NOTICE: i32 = 108;
const FOLDER_DIVIDER: i32 = 0x7300;
const FEED_DIVIDER: i32 = 0x7301;

// Production handles every control message. Only remove normal desktop monitor
// tracking bounds, so the same offscreen window can cover wide mode on small hosts.
unsafe extern "system" fn fixture_proc(h: Hwnd, m: u32, w: usize, l: isize) -> isize {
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

    unsafe fn visible(&self, id: i32) -> bool {
        // IsWindowVisible would always be false because the root is hidden.
        GetWindowLongPtrW(self.item(id), -16) as u32 & WS_VISIBLE != 0
    }

    unsafe fn text(&self, id: i32) -> String {
        let child = self.item(id);
        let len = SendMessageW(child, 0x0e, 0, 0); // WM_GETTEXTLENGTH
        assert!(
            (0..=8192).contains(&len),
            "unexpected synthetic text length {len}"
        );
        let mut buf = vec![0u16; len as usize + 1];
        let got = SendMessageW(child, 0x0d, buf.len(), buf.as_mut_ptr() as isize);
        assert!((0..=len).contains(&got));
        String::from_utf16(&buf[..got as usize]).unwrap()
    }

    // Production bodies can finish before or after this method is called. Dispatch
    // only this window's worker posts; wait on the OS queue rather than sleeping.
    unsafe fn await_body(&self, text: &str) {
        let deadline = Instant::now() + Duration::from_secs(8);
        loop {
            let mut msg = Msg::default();
            while PeekMessageW(&mut msg, self.hwnd, body::READY, body::READY, 1) != 0 {
                DispatchMessageW(&msg);
            }
            if self.text(READER).contains(text) {
                return;
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            assert!(
                !remaining.is_zero(),
                "Windows reader never painted the expected synthetic body"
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

    unsafe fn consume_open(&self) {
        let mut msg = Msg::default();
        assert_ne!(
            PeekMessageW(&mut msg, self.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1),
            0,
            "real list control did not request activation"
        );
        DispatchMessageW(&msg);
        assert_eq!(
            PeekMessageW(&mut msg, self.hwnd, feed::ACTIVATE, feed::ACTIVATE, 1),
            0,
            "one interaction requested multiple opens"
        );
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
        window.await_body("Fixture body.");

        SendMessageW(window.item(BACK), 0x00f5, 0, 0); // BM_CLICK
        assert!(window.visible(FEED) && !window.visible(READER));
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
        assert!(!window.visible(FOLDERS) && !window.visible(BACK));

        let feed = window.item(FEED);
        let mut feed_rc = Rect::default();
        assert_ne!(GetWindowRect(feed, &mut feed_rc), 0);
        SendMessageW(feed, LB_SETCURSEL, 0, 0);
        SendMessageW(
            window.hwnd,
            WM_COMMAND,
            FEED as usize | ((LBN_SELCHANGE as usize) << 16),
            feed,
        );
        assert_eq!(window.text(SUBJECT), "Fixture subject");
        assert!(window.visible(SENDER));
        assert_eq!(window.text(SENDER), "sender@example.invalid");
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
        assert_eq!(empty, "This folder is empty.");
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
        assert!(!window.visible(NOTICE));
        let reader = window.text(READER);
        assert!(!reader.contains(&empty) && !reader.contains("Fixture body."));
    }
}
