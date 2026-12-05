//! GTK disclosure for the selected reader. No envelope query or detail content on first paint.
use super::{captions::caption, gtk::*, inbox_row, margins, Window};
use crate::{reader_envelope::{compact_sender, inline_date}, reader_load::ReadRequest, App};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::{cell::Cell, ffi::{c_char, c_void, CStr}, ptr};

unsafe extern "C" {
    fn gtk_menu_button_new() -> Widget;
    fn gtk_menu_button_set_popover(button: Widget, popover: Widget);
    fn gtk_popover_new(relative_to: Widget) -> Widget;
    fn gtk_label_get_layout(label: Widget) -> Widget;
    fn gtk_label_get_text(label: Widget) -> *const c_char;
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
    fn gtk_widget_get_allocated_height(widget: Widget) -> i32;
    fn gtk_widget_get_toplevel(widget: Widget) -> Widget;
    fn gtk_scrolled_window_set_min_content_width(scroll: Widget, width: i32);
    fn gtk_scrolled_window_set_max_content_height(scroll: Widget, height: i32);
    fn gtk_scrolled_window_set_propagate_natural_height(scroll: Widget, propagate: i32);
    fn gtk_scrolled_window_get_vadjustment(scroll: Widget) -> Widget;
    fn gtk_adjustment_set_value(adjustment: Widget, value: f64);
    fn g_signal_connect_object(object: Widget, signal: *const c_char,
        callback: unsafe extern "C" fn(Widget, Widget), target: Widget, flags: u32) -> std::ffi::c_ulong;
    fn pango_layout_get_pixel_size(layout: Widget, width: *mut i32, height: *mut i32);
}

#[derive(Clone, Copy)]
struct Panel { text: Widget, scroll: Widget }

pub(super) struct Controls {
    pub(super) root: Widget,
    sender: Widget,
    date: Widget,
    button: Widget,
    popover: Widget,
    panel: Cell<Option<Panel>>,
    selection: Cell<Option<ReadRequest>>,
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
        let button = gtk_menu_button_new();
        accessible_name(button, caption(DetailsTitle));
        gtk_widget_set_tooltip_text(button, caption(DetailsTitle).as_ptr());
        gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
        gtk_box_pack_start(root, sender, 1, 1, 0);
        gtk_box_pack_end(root, button, 0, 0, 0);
        gtk_box_pack_end(root, date, 0, 0, 0);
        let popover = gtk_popover_new(ptr::null_mut());
        accessible_name(popover, caption(DetailsTitle));
        gtk_widget_set_no_show_all(popover, 1);
        gtk_menu_button_set_popover(button, popover);
        g_signal_connect_object(button, c"destroy".as_ptr(), destroy_popover, popover, 2); // G_CONNECT_SWAPPED
        gtk_widget_show_all(root);
        gtk_widget_set_no_show_all(date, 1);
        gtk_widget_set_visible(date, 0);
        gtk_widget_set_no_show_all(root, 1);
        gtk_widget_set_visible(root, 0);
        Self { root, sender, date, button, popover, panel: Cell::new(None), selection: Cell::new(None) }
    }

    pub(super) unsafe fn connect(&self, state: *mut c_void) {
        connect(self.root, c"size-allocate", allocate as *const (), state);
        connect(self.popover, c"show", expand as *const (), state);
    }

    pub(super) unsafe fn dismiss(&self) {
        if let Some(panel) = self.panel.get() {
            gtk_label_set_text(panel.text, c"".as_ptr());
        }
        if gtk_toggle_button_get_active(self.button) != 0 {
            gtk_widget_set_visible(self.popover, 0); // Retire without fading old addresses.
            gtk_toggle_button_set_active(self.button, 0);
        }
    }

    pub(super) unsafe fn update(&self, app: &App) {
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
            let available = width - gtk_widget_get_allocated_width(self.button) - 12;
            inline_date(available, date_width, (10. * 96. / 72.) * font_scale(self.sender), 1.)
        };
        gtk_widget_set_visible(self.date, i32::from(visible));
    }

    unsafe fn panel(&self) -> Panel {
        if let Some(panel) = self.panel.get() { return panel; }
        let scroll = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
        gtk_scrolled_window_set_policy(scroll, 2, 1);
        gtk_scrolled_window_set_propagate_natural_height(scroll, 1);
        let text = gtk_label_new(ptr::null());
        gtk_label_set_xalign(text, 0.);
        gtk_label_set_yalign(text, 0.);
        gtk_label_set_line_wrap(text, 1);
        gtk_label_set_line_wrap_mode(text, 2);
        gtk_label_set_max_width_chars(text, 46);
        gtk_label_set_selectable(text, 1);
        margins(text, 12, 8);
        gtk_container_add(scroll, text);
        gtk_container_add(self.popover, scroll);
        gtk_widget_show_all(scroll);
        let panel = Panel { scroll, text };
        self.panel.set(Some(panel));
        panel
    }
}

unsafe extern "C" fn destroy_popover(popover: Widget, _: Widget) { gtk_widget_destroy(popover); }

unsafe extern "C" fn allocate(_: Widget, allocation: *const Allocation, state: *mut c_void) {
    let w = &*state.cast::<Window>();
    w.details.place_date((*allocation).width);
}

fn label_text(key: PaneLabel) -> &'static str {
    caption(key).to_str().expect("SDK captions are UTF-8")
}

unsafe extern "C" fn expand(_: Widget, state: *mut c_void) {
    use PaneLabel::*;
    let w = &*state.cast::<Window>();
    let ui = &w.details;
    let Some(key) = ui.selection.get() else { ui.dismiss(); return };
    let result = {
        let Ok(app) = w.app.try_borrow() else { ui.dismiss(); return };
        if app.reader_header_key() != Some(key) { ui.dismiss(); return; }
        app.reader_details(key)
    };
    let mut text = match result {
        Ok(envelope) => {
            let labels = [DetailsFrom, DetailsSender, DetailsReplyTo, DetailsTo, DetailsCc, DetailsBcc].map(label_text);
            let mut text = envelope.details_text(&labels);
            if envelope.incomplete {
                if text.is_empty() { text.push_str(label_text(DetailsError)); }
                else { text.push_str("\n…"); }
            }
            text
        }
        Err(_) => label_text(DetailsError).to_owned(),
    };
    let date = CStr::from_ptr(gtk_label_get_text(ui.date));
    if !date.to_bytes().is_empty() {
        if !text.is_empty() { text.push_str("\n\n"); }
        text.push_str(label_text(DetailsDate));
        text.push('\n');
        text.push_str(&date.to_string_lossy());
    }
    if text.is_empty() {
        text.push_str(label_text(DetailsTitle));
        text.push_str("\n—");
    }
    let panel = ui.panel();
    let top = gtk_widget_get_toplevel(ui.root);
    gtk_scrolled_window_set_min_content_width(panel.scroll, (gtk_widget_get_allocated_width(top) - 48).clamp(1, 420));
    gtk_scrolled_window_set_max_content_height(panel.scroll, (gtk_widget_get_allocated_height(top) / 2).clamp(1, 400));
    gtk_label_set_text(panel.text, cstring(&text).as_ptr());
    gtk_adjustment_set_value(gtk_scrolled_window_get_vadjustment(panel.scroll), 0.);
}
