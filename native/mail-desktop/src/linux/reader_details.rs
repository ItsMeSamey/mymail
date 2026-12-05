//! GTK disclosure for the selected reader. No envelope query or detail content on first paint.
use super::{captions::caption, gtk::*, inbox_row, margins, Window};
use crate::{reader_envelope::inline_date, reader_load::ReadRequest, App};
use smallthingz_native_ui::mail::{
    desktop_details::{compact_sender, details_text, Disclosure},
    linux::reader_details::DetailsPopover, pane_labels::PaneLabel,
};
use std::{cell::Cell, ffi::{c_char, c_void, CStr}, ptr};

unsafe extern "C" {
    fn gtk_widget_get_visible(w: Widget) -> i32;
    fn gtk_box_reorder_child(parent: Widget, child: Widget, position: i32);
    fn gtk_label_get_layout(label: Widget) -> Widget;
    fn gtk_label_get_text(label: Widget) -> *const c_char;
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
    fn pango_layout_get_pixel_size(layout: Widget, width: *mut i32, height: *mut i32);
}

pub(super) struct Controls {
    pub(super) root: Widget,
    sender: Widget,
    date: Widget,
    disclosure: DetailsPopover,
    reply: Widget,
    selection: Cell<Option<ReadRequest>>,
    press: Cell<Option<ReadRequest>>,
}

impl Controls {
    pub(super) unsafe fn new() -> Self {
        use PaneLabel::DetailsTitle;
        let root = gtk_box_new(0, 6);
        margins(root, 16, 0);
        let sender = gtk_label_new(ptr::null());
        gtk_label_set_xalign(sender, 0.);
        gtk_label_set_ellipsize(sender, 3);
        let date = gtk_label_new(ptr::null());
        gtk_style_context_add_class(gtk_widget_get_style_context(date), c"mail-secondary".as_ptr());
        let disclosure = DetailsPopover::new(caption(DetailsTitle));
        gtk_box_pack_start(root, sender, 1, 1, 0);
        gtk_box_pack_end(root, disclosure.button(), 0, 0, 0);
        gtk_box_pack_end(root, date, 0, 0, 0);
        let reply = super::reply_button::new();
        gtk_widget_show_all(reply);
        gtk_widget_set_no_show_all(reply, 1);
        gtk_widget_set_visible(reply, 0);
        gtk_box_pack_start(root, reply, 0, 0, 0);
        gtk_box_reorder_child(root, reply, 0);
        gtk_widget_show_all(root);
        gtk_widget_set_no_show_all(date, 1);
        gtk_widget_set_visible(date, 0);
        gtk_widget_set_no_show_all(root, 1);
        gtk_widget_set_visible(root, 0);
        Self { root, sender, date, disclosure, reply, selection: Cell::new(None), press: Cell::new(None) }
    }

    pub(super) unsafe fn connect(&self, state: *mut c_void) {
        connect(self.reply, c"pressed", press_reply as *const (), state);
        connect(self.reply, c"clicked", activate_reply as *const (), state);
        connect(self.root, c"size-allocate", allocate as *const (), state);
        connect(self.disclosure.popover(), c"show", expand as *const (), state);
    }

    pub(super) unsafe fn dismiss(&self) {
        self.disclosure.dismiss();
    }

    pub(super) unsafe fn update(&self, app: &App) {
        gtk_widget_set_visible(self.reply, i32::from(app.drawn_reply().is_some()));
        let key = app.reader_header_key();
        if self.selection.replace(key) == key { return; }
        self.dismiss();
        let row = key.and_then(|k| app.messages.iter().find(|r| r.0 == k.id));
        if let Some(row) = row {
            let meta = &row.2;
            let name = cstring(&compact_sender(&meta.sender, &meta.address));
            gtk_label_set_text(self.sender, name.as_ptr());
            gtk_widget_set_tooltip_text(self.sender, if name.as_bytes().is_empty() { ptr::null() } else { name.as_ptr() });
            let date = meta.timestamp_ms.and_then(|ms| inbox_row::local_date(ms));
            gtk_label_set_text(self.date, date.as_deref().unwrap_or(c"").as_ptr());
            self.place_date(gtk_widget_get_allocated_width(self.root));
        } else {
            gtk_label_set_text(self.sender, c"".as_ptr());
            gtk_widget_set_tooltip_text(self.sender, ptr::null());
            gtk_label_set_text(self.date, c"".as_ptr());
        }
        gtk_widget_set_visible(self.root, i32::from(row.is_some()));
    }

    unsafe fn place_date(&self, width: i32) {
        let present = !CStr::from_ptr(gtk_label_get_text(self.date)).to_bytes().is_empty();
        let visible = present && {
            let mut date_width = 0;
            pango_layout_get_pixel_size(gtk_label_get_layout(self.date), &mut date_width, ptr::null_mut());
            let reply = if gtk_widget_get_visible(self.reply) != 0 { gtk_widget_get_allocated_width(self.reply) + 6 } else { 0 };
            let available = width - gtk_widget_get_allocated_width(self.disclosure.button()) - reply - 12;
            inline_date(available, date_width, (10. * 96. / 72.) * font_scale(self.sender), 1.)
        };
        gtk_widget_set_visible(self.date, i32::from(visible));
    }
}

unsafe extern "C" fn allocate(_: Widget, allocation: *const Allocation, state: *mut c_void) {
    let w = &*state.cast::<Window>();
    w.details.place_date((*allocation).width);
}

fn label_text(key: PaneLabel) -> &'static str {
    caption(key).to_str().expect("SDK captions are UTF-8")
}

unsafe extern "C" fn expand(_: Widget, state: *mut c_void) {
    let w = &*state.cast::<Window>();
    let ui = &w.details;
    let Some(key) = ui.selection.get() else { ui.dismiss(); return };
    let result = {
        let Ok(app) = w.app.try_borrow() else { ui.dismiss(); return };
        if app.reader_header_key() != Some(key) { ui.dismiss(); return; }
        app.reader_details(key)
    };
    let date = CStr::from_ptr(gtk_label_get_text(ui.date)).to_string_lossy();
    let text = details_text(result.as_ref().ok().map(|e| e.presentation()),
        Disclosure::Popover { date: &date }, label_text);
    ui.disclosure.present(text);
}

unsafe extern "C" fn press_reply(_: Widget, state: Widget) {
    let w = &*state.cast::<Window>();
    w.details.press.set(w.details.selection.get());
}
unsafe extern "C" fn activate_reply(_: Widget, state: Widget) {
    let w = &*state.cast::<Window>();
    if w.details.press.take().is_some_and(|old| Some(old) != w.details.selection.get()) { return; }
    let session = {
        let Ok(app) = w.app.try_borrow() else { return; };
        app.drawn_reply().filter(|_| app.reader_header_key() == w.details.selection.get())
            .and_then(|drawn| app.reply_draft(drawn))
    };
    if let Some(session) = session {
        super::drafts::open_editor(&w.drafts, Some(session));
    } else {
        gtk_widget_set_visible(w.details.reply, 0);
    }
}
