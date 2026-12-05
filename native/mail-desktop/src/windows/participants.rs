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
use smallthingz_native_ui::{common_action::CommonAction, mail::pane_labels::PaneLabel};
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
        use PaneLabel::*;
        if app.reader_header_key() != Some(key) {
            return None;
        }
        let title = catalog.pane(DetailsTitle);
        let unavailable = catalog.pane(DetailsError);
        let body = match app.reader_details(key) {
            Ok(envelope) => {
                let labels = [
                    DetailsFrom,
                    DetailsSender,
                    DetailsReplyTo,
                    DetailsTo,
                    DetailsCc,
                    DetailsBcc,
                ]
                .map(|label| catalog.pane(label));
                let mut text = envelope.details_text(&labels);
                if envelope.incomplete {
                    if !text.is_empty() {
                        text.push_str("\n\n");
                    }
                    text.push_str(unavailable);
                } else if text.is_empty() {
                    text.push('—');
                }
                text
            }
            Err(_) => unavailable.into(),
        };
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
