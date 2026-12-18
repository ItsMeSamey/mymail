//! Reads the offline envelope only after disclosure of the current selection.
pub(super) mod activation;
pub(super) mod clipboard;
pub(super) mod date;
pub(super) mod recipients;
mod dialog;
use super::{
    api::{AppendMenuW, CreatePopupMenu, DestroyMenu, GetFocus, Hwnd, Point, Rect, TrackPopupMenuEx, wide},
    locale::{self, Catalogs},
    surface::Surfaces,
};
use crate::{reader_envelope::{SenderCopy, SenderOffer}, reader_load::ReadRequest, reader_navigation::ReaderVisit, App};
use smallthingz_native_ui::mail::{desktop_details::{details_text, Disclosure}, pane_labels::PaneLabel};
use std::cell::RefCell;

#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindowRect(window: Hwnd, bounds: *mut Rect) -> i32;
}

pub(super) struct SenderMenu {
    pub(super) visit: ReaderVisit,
    pub(super) offered: String,
    name: Option<String>,
    point: Point,
    captions: [&'static str; 3],
    rtl: bool,
}

pub(super) enum SenderAction { Compose, Copy(SenderCopy) }

pub(super) unsafe fn context_point(host:Hwnd,coords:isize,rtl:bool) -> Option<Point> {
    // WM_CONTEXTMENU unifies secondary click, Shift+F10 and the Apps key.
    Some(if coords as u32 == u32::MAX {
        let mut r = Rect::default();
        if GetFocus() != host || GetWindowRect(host, &mut r) == 0 { return None; }
        Point { x: if rtl { r.right } else { r.left }, y: r.bottom }
    } else {
        Point { x: i32::from(coords as i16), y: i32::from((coords >> 16) as i16) }
    })
}

impl SenderMenu {
    pub(super) unsafe fn new(visit: ReaderVisit, offered: SenderOffer<'_>, captions: [&'static str; 3],
        button: Hwnd, coords: isize, rtl: bool) -> Option<Self> {
        let point = context_point(button, coords, rtl)?;
        Some(Self { visit, offered: offered.address.to_owned(), name: offered.name.map(str::to_owned), point, captions, rtl })
    }

    pub(super) fn offer(&self) -> SenderOffer<'_> {
        SenderOffer { address: &self.offered, name: self.name.as_deref() }
    }

    pub(super) unsafe fn chosen(&self, owner: Hwnd) -> Option<SenderAction> {
        // Return-only IDs, never WM_COMMAND handlers.
        const COMPOSE: i32 = 0x7313;
        const ADDRESS: i32 = 0x7314;
        const NAME_ADDRESS: i32 = 0x7315;
        let menu = CreatePopupMenu();
        if menu == 0 { return None; }
        let [compose, address, name] = self.captions;
        let append = |id, text: String| AppendMenuW(menu, 0, id as usize, wide(&text).as_ptr()) != 0;
        let ready = append(COMPOSE, locale::mnemonic(compose, 'c'))
            && append(ADDRESS, locale::mnemonic(address, 'e'))
            && (self.name.is_none() || append(NAME_ADDRESS, locale::mnemonic(name, 'n')));
        let flags = 0x100 | 0x02 | if self.rtl { 0x8000 | 0x08 } else { 0 }; // RETURNCMD | RIGHTBUTTON
        let selected = if ready { TrackPopupMenuEx(menu, flags, self.point.x, self.point.y, owner, std::ptr::null()) } else { 0 };
        DestroyMenu(menu);
        match selected {
            COMPOSE => Some(SenderAction::Compose),
            ADDRESS => Some(SenderAction::Copy(SenderCopy::Address)),
            NAME_ADDRESS if self.name.is_some() => Some(SenderAction::Copy(SenderCopy::NameAndAddress)),
            _ => None,
        }
    }
}

pub(super) fn close_if_showing(owner: Hwnd) {
    dialog::close_if_showing(owner);
}

pub(super) struct Details {
    pub(super) visit: crate::reader_navigation::ReaderVisit,
    title: &'static str,
    close: &'static str,
    body: String,
}

impl Details {
    pub(super) fn for_selection(app: &App, key: ReadRequest, catalog: &Catalogs) -> Option<Self> {
        let visit = app.drawn_reader_visit()?;
        if visit.key != key {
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
        Some(Self { visit, title, close: catalog.details_ok, body })
    }

    pub(super) fn headers(app: &App, visit: &crate::reader_navigation::ReaderVisit, catalog: &Catalogs) -> Option<Self> {
        use crate::reader_headers::HeaderDisclosure;
        let [title, unavailable] = catalog.headers;
        let body = match app.stored_reader_headers(visit) {
            HeaderDisclosure::Stale => return None,
            HeaderDisclosure::Unavailable => unavailable.to_owned(),
            HeaderDisclosure::Text(text) => text,
        };
        Some(Self { visit: visit.clone(), title, close: catalog.details_ok, body })
    }

    pub(super) fn show(self, owner: Hwnd, surfaces: &RefCell<Surfaces>) -> Result<(), String> {
        dialog::show(
            owner,
            self.title,
            self.close,
            &self.body,
            surfaces,
        )
    }
}
