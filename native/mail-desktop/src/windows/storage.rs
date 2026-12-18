//! Read-only profile accounting. No profile contents are opened or modified.
mod chart;
mod layout;
mod legend;
mod scan;

use super::{
    api::*,
    fonts::MessageFont,
    job::Job,
    locale, prefs,
    surface::{Role, Surfaces},
    theme::Theme,
};
use crate::storage::{Presentation, Snapshot};
use smallthingz_native_ui::mail::storage_labels::StorageLabel;
use std::{
    cell::{Cell, OnceCell, RefCell},
    path::Path,
    ptr,
};

const INIT: u32 = 0x110;
const DONE: u32 = 0x8058;

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxParamW(
        instance: isize,
        template: *const u16,
        owner: Hwnd,
        proc: WndProc,
        param: isize,
    ) -> isize;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
    fn EnableWindow(window: Hwnd, enable: i32) -> i32;
    fn PostMessageW(window: Hwnd, msg: u32, wp: usize, lp: isize) -> i32;
}

#[repr(C)]
struct DrawItem {
    control_type: u32,
    control_id: u32,
    item_id: u32,
    action: u32,
    state: u32,
    window: Hwnd,
    dc: isize,
    rect: Rect,
    data: usize,
}

pub(super) fn show(owner: Hwnd, profile: &Path) -> Result<(), String> {
    let ids = locale::preferred_ids();
    let colors = Theme::read();
    let initial = Presentation::new(None, !colors.dark, &catalogs(&ids));
    let state = Dialog {
        profile,
        ids: RefCell::new(ids),
        colors: Cell::new(colors),
        material: RefCell::new(Surfaces::new(&colors)),
        rtl: Cell::new(prefs::rtl()),
        painter: RefCell::new(chart::Painter::new()),
        data: RefCell::new(None),
        presentation: RefCell::new(initial),
        scan: OnceCell::new(),
        failed_start: Cell::new(false),
        font: RefCell::new(MessageFont::default()),
        extra: Cell::new(false),
    };
    // Nested message loop holds the state. The worker keeps only a weak completion
    // target; it never borrows this dialog or posts pointers into the queue.
    let rc = unsafe {
        DialogBoxParamW(
            GetModuleHandleW(ptr::null()),
            usize::from(layout::DIALOG) as *const u16,
            owner,
            proc,
            &state as *const _ as isize,
        )
    };
    if rc == -1 || rc == 0 {
        Err(last_error("Open Storage"))
    } else {
        Ok(())
    }
}

fn catalogs(ids: &[String]) -> Vec<&str> {
    ids.iter().map(String::as_str).collect()
}

struct Dialog<'a> {
    profile: &'a Path,
    ids: RefCell<Vec<String>>,
    colors: Cell<Theme>,
    material: RefCell<Surfaces>,
    rtl: Cell<bool>,
    painter: RefCell<chart::Painter>,
    data: RefCell<Option<Snapshot>>,
    presentation: RefCell<Presentation>,
    scan: OnceCell<Job<Snapshot>>,
    failed_start: Cell<bool>,
    font: RefCell<MessageFont>,
    extra: Cell<bool>,
}

impl Dialog<'_> {
    fn label(&self, k: StorageLabel) -> &'static str {
        k.label(&catalogs(&self.ids.borrow()))
    }
    unsafe fn captions(&self, w: Hwnd) {
        SetWindowTextW(w, wide(self.label(StorageLabel::Title)).as_ptr());
        for (id, k) in [
            (layout::FILE_LABEL, StorageLabel::Categories),
            (2, StorageLabel::Close),
        ] {
            SetWindowTextW(GetDlgItem(w, id), wide(self.label(k)).as_ptr());
        }
    }
    unsafe fn metrics(&self, w: Hwnd) {
        let controls = [
            layout::SUMMARY,
            layout::FILE_LABEL,
            layout::FILES,
            layout::REFRESH,
            2,
            layout::ADDITIONAL,
        ]
        .map(|id| GetDlgItem(w, id));
        self.font
            .borrow_mut()
            .refresh(GetDpiForWindow(w).max(96), &controls);
        legend::size(GetDlgItem(w, layout::FILES));
        layout::apply(w, self.extra.get());
    }
    unsafe fn bind(&self, w: Hwnd) {
        let m = Presentation::new(
            self.data.borrow().as_ref(),
            !self.colors.get().dark,
            &catalogs(&self.ids.borrow()),
        );
        let retry = m.retry || self.failed_start.get();
        let summary = if self.failed_start.get() {
            self.label(StorageLabel::ProfileError)
        } else {
            &m.summary
        };
        SetWindowTextW(GetDlgItem(w, layout::SUMMARY), wide(summary).as_ptr());
        SetWindowTextW(
            GetDlgItem(w, layout::REFRESH),
            wide(self.label(if retry {
                StorageLabel::Retry
            } else {
                StorageLabel::Refresh
            }))
            .as_ptr(),
        );
        self.extra.set(m.shared_drafts.is_some());
        if let Some(r) = &m.shared_drafts {
            SetWindowTextW(
                GetDlgItem(w, layout::ADDITIONAL),
                wide(&format!("{}: {}", r.label, r.value)).as_ptr(),
            );
        }
        let rows = if self.data.borrow().is_some() {
            &m.files[..]
        } else {
            &[]
        };
        let ok = legend::populate(GetDlgItem(w, layout::FILES), rows).is_ok();
        self.presentation.replace(m);
        if !ok {
            SetWindowTextW(
                GetDlgItem(w, layout::SUMMARY),
                wide(self.label(StorageLabel::ProfileError)).as_ptr(),
            );
        }
        layout::apply(w, self.extra.get());
        InvalidateRect(GetDlgItem(w, layout::CHART), ptr::null(), 1);
    }
    unsafe fn receive(&self, w: Hwnd, token: usize) {
        let Some(usage) = self.scan.get().and_then(|s| s.take(token)) else {
            return;
        };
        self.data.replace(Some(usage));
        self.failed_start.set(false);
        self.bind(w);
        EnableWindow(GetDlgItem(w, layout::REFRESH), 1);
    }
    unsafe fn start(&self, w: Hwnd) {
        let job = self.scan.get_or_init(|| Job::new(w));
        match job.begin() {
            Ok(Some(ticket)) => {
                let id = ticket.token;
                let res = scan::start(self.profile.to_owned(), ticket);
                if res.is_ok() {
                    let refresh = GetDlgItem(w, layout::REFRESH);
                    if GetFocus() == refresh {
                        SetFocus(GetDlgItem(w, layout::FILES));
                    }
                    EnableWindow(refresh, 0);
                    return;
                }
                job.cancel(id);
            }
            Ok(None) => return,
            Err(_) => {}
        }
        self.failed_start.set(true);
        self.bind(w);
    }
}

unsafe extern "system" fn proc(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    if msg == INIT {
        SetWindowLongPtrW(w, GWLP_USERDATA, lp);
    }
    // The owner can ask for a list row height before it initializes the dialog.
    if msg == 0x2c && legend::measure(lp, layout::FILES as u16) {
        return 1;
    }
    let Some(s) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Dialog).as_ref() else {
        return 0;
    };
    if msg == DONE {
        s.receive(w, wp);
        return 1;
    }
    if matches!(msg, WM_COMMAND | 0x0007 | 0x000f) {
        if let Some(id) = s.scan.get().and_then(Job::ready) {
            s.receive(w, id);
        }
    }
    match msg {
        INIT => {
            s.captions(w);
            s.colors.get().apply_title_bar(w);
            s.metrics(w);
            s.bind(w);
            s.start(w);
            SetFocus(GetDlgItem(w, layout::FILES));
            0
        }
        WM_CLOSE => {
            EndDialog(w, 1);
            1
        }
        WM_COMMAND => match wp as u16 {
            2 => {
                EndDialog(w, 1);
                1
            }
            id if i32::from(id) == layout::REFRESH => {
                s.start(w);
                1
            }
            _ => 0,
        },
        WM_SIZE => {
            layout::apply(w, s.extra.get());
            0
        }
        0x24 => {
            layout::min_track(w, lp);
            0
        }
        WM_DPICHANGED => {
            s.metrics(w);
            0
        }
        WM_NCDESTROY => {
            if let Some(job) = s.scan.get() {
                job.retire();
            }
            SetWindowLongPtrW(w, GWLP_USERDATA, 0);
            0
        }
        m if Theme::is_change_message(m) => {
            let t = Theme::read();
            s.colors.set(t);
            s.material.borrow_mut().retheme(&t);
            s.rtl.set(prefs::rtl());
            s.ids.replace(locale::preferred_ids());
            t.apply_title_bar(w);
            s.captions(w);
            s.metrics(w);
            s.bind(w);
            InvalidateRect(w, ptr::null(), 1);
            0
        }
        0x2b => {
            let t = s.colors.get();
            if legend::draw(
                lp,
                layout::FILES as u16,
                &t,
                &s.material.borrow(),
                s.rtl.get(),
            ) {
                return 1;
            }
            let Some(d) = (lp as *const DrawItem).as_ref() else {
                return 0;
            };
            if d.control_type != 5 || d.control_id != layout::CHART as u32 {
                return 0;
            }
            s.material.borrow().fill(d.dc, &d.rect, Role::Base);
            if let (Ok(p), Ok(mut painter)) =
                (s.presentation.try_borrow(), s.painter.try_borrow_mut())
            {
                painter.draw(d.dc, d.rect, &p.chart, &t, GetDpiForWindow(w).max(96));
            }
            1
        }
        WM_CTLCOLORSTATIC | WM_CTLCOLORLISTBOX | 0x136 => {
            let t = s.colors.get();
            SetTextColor(wp as isize, t.text);
            SetBkColor(wp as isize, t.background);
            SetBkMode(wp as isize, 1);
            s.material.borrow().brush(wp as isize, Role::Base)
        }
        _ => 0,
    }
}
