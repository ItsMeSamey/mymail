//! Reads the offline envelope only after disclosure of the current selection.
pub(super) mod activation;
pub(super) mod date;
mod dialog;
use super::{
    api::Hwnd,
    locale::{self, Catalogs},
    surface::Surfaces,
};
use crate::{reader_load::ReadRequest, App};
use smallthingz_native_ui::{common_action::CommonAction, mail::{desktop_details::{details_text, Disclosure}, pane_labels::PaneLabel}};
use std::cell::RefCell;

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
        let body = details_text(envelope.as_ref().map(|e| e.presentation()), Disclosure::Dialog,
            |label| catalog.pane(label));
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
