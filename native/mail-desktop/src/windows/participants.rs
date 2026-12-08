//! Reads the offline envelope only after disclosure of the current selection.
pub(super) mod activation;
pub(super) mod date;
mod dialog;
use super::{
    api::{AppendMenuW, CreatePopupMenu, DestroyMenu, GetFocus, Hwnd, Point, Rect, TrackPopupMenuEx, wide},
    locale::{self, Catalogs},
    surface::Surfaces,
};
use crate::{reader_load::ReadRequest, App};
use smallthingz_native_ui::{common_action::CommonAction, mail::{desktop_details::{details_text, Disclosure}, pane_labels::PaneLabel}};
use std::cell::RefCell;

#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindowRect(window: Hwnd, bounds: *mut Rect) -> i32;
}

pub(super) struct SenderMenu {
    pub(super) key: ReadRequest,
    pub(super) offered: String,
    point: Point,
    caption: &'static str,
    rtl: bool,
}

impl SenderMenu {
    pub(super) unsafe fn new(key: ReadRequest, offered: &str, caption: &'static str,
        button: Hwnd, coords: isize, rtl: bool) -> Option<Self> {
        // WM_CONTEXTMENU unifies secondary click, Shift+F10 and the Apps key.
        let point = if coords as u32 == u32::MAX {
            let mut r = Rect::default();
            if GetFocus() != button || GetWindowRect(button, &mut r) == 0 { return None; }
            Point { x: if rtl { r.right } else { r.left }, y: r.bottom }
        } else {
            Point { x: i32::from(coords as i16), y: i32::from((coords >> 16) as i16) }
        };
        Some(Self { key, offered: offered.to_owned(), point, caption, rtl })
    }

    pub(super) unsafe fn chosen(&self, owner: Hwnd) -> bool {
        // This ID belongs only to the popup's return value, never to the
        // window's WM_COMMAND dispatcher. Keep native menu initialization notices.
        const COMPOSE_TO_FROM: u16 = 0x7313;
        let menu = CreatePopupMenu();
        if menu == 0 { return false; }
        let label = locale::menu_caption(self.caption, 'c');
        let flags = 0x100 | 0x02 | if self.rtl { 0x8000 | 0x08 } else { 0 }; // RETURNCMD | RIGHTBUTTON
        let selected = AppendMenuW(menu, 0, usize::from(COMPOSE_TO_FROM), wide(&label).as_ptr()) != 0
            && TrackPopupMenuEx(menu, flags, self.point.x, self.point.y, owner, std::ptr::null()) == i32::from(COMPOSE_TO_FROM);
        DestroyMenu(menu);
        selected
    }
}

pub(super) fn close_if_showing(owner: Hwnd) {
    dialog::close_if_showing(owner);
}

pub(super) struct Details {
    pub(super) key: ReadRequest,
    title: &'static str,
    body: String,
}

impl Details {
    pub(super) fn for_selection(app: &App, key: ReadRequest, catalog: &Catalogs) -> Option<Self> {
        if app.reader_header_key() != Some(key) {
            return None;
        }
        let envelope = app.reader_details(key).ok();
        let title = catalog.pane(PaneLabel::DetailsTitle);
        let mut body = details_text(envelope.as_ref().map(|e| e.presentation()), Disclosure::Dialog,
            |label| catalog.pane(label));
        if let Some(envelope) = &envelope {
            if let Some(date) = envelope.details_date(super::rows::detail_date) {
                if !envelope.incomplete && envelope.groups.iter().all(Vec::is_empty) {
                    body.clear();
                } else {
                    body.push_str("\n\n");
                }
                body.push_str(catalog.pane(PaneLabel::DetailsDate));
                body.push('\n');
                body.push_str(&date);
            }
        }
        Some(Self { key, title, body })
    }

    pub(super) fn show(self, owner: Hwnd, surfaces: &RefCell<Surfaces>) -> Result<(), String> {
        let ids = locale::preferred_ids();
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        dialog::show(
            owner,
            self.title,
            CommonAction::Ok.label(&ids),
            &self.body,
            surfaces,
        )
    }
}
