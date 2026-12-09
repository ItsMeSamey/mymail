//! Passive reader envelope: the SDK chooses visible names; GTK measures the
//! real labels and ellipsizes only the names, keeping the count separate.
use super::{super::captions::catalogs, gtk::*, gtk_label_get_layout, gtk_widget_get_preferred_width, pango_layout_get_pixel_size};
use crate::{catalog::{format_reader_to, StockLabel}, reader_envelope::CompactRecipients};
use smallthingz_native_ui::reader_header::{stui_reader_recipient_selection, stui_reader_recipient_slot};
use std::{ffi::{c_char, c_void, CStr}, ptr};

unsafe extern "C" {
    fn pango_layout_copy(layout: Widget) -> Widget;
    fn pango_layout_set_width(layout: Widget, width: i32);
    fn pango_layout_set_text(layout: Widget, text: *const c_char, bytes: i32);
    fn g_object_unref(object: Widget);
}

pub(super) struct Line { pub root: Widget, name: Widget, count: Widget }
const GAP: i32 = 4;
const LIMIT: usize = 5;

struct Measure<'a> { line: &'a Line, names: Vec<&'a str>, template: &'static str, prefix: &'static str }
impl Measure<'_> {
    fn label(&self, count: usize) -> String { format_reader_to(self.template, &self.names[..count].join(", ")) }
    fn tail(&self, count: i32) -> String { format!("{}{count}", self.prefix) }
    unsafe fn width(&self, badge: bool, n: i32) -> i32 {
        let (widget, text) = if badge { (self.line.count, self.tail(n)) }
            else { (self.line.name, self.label(n as usize)) };
        // Do not publish speculative candidates to the UI or accessibility tree.
        let layout = pango_layout_copy(gtk_label_get_layout(widget));
        pango_layout_set_width(layout, -1);
        pango_layout_set_text(layout, text.as_ptr().cast(), text.len() as i32);
        let mut width = 0;
        pango_layout_get_pixel_size(layout, &mut width, ptr::null_mut());
        g_object_unref(layout);
        width
    }
}
extern "C" fn measure(data: *mut c_void, badge: bool, n: i32) -> i32 {
    unsafe { (&*data.cast::<Measure<'_>>()).width(badge, n) }
}

impl Line {
    pub(super) unsafe fn new() -> Self {
        let root = gtk_box_new(0, GAP);
        let name = gtk_label_new(ptr::null());
        let count = gtk_label_new(ptr::null());
        gtk_label_set_ellipsize(name, 3); // PANGO_ELLIPSIZE_END
        for label in [name, count] {
            gtk_label_set_xalign(label, 0.);
            gtk_style_context_add_class(gtk_widget_get_style_context(label), c"mail-secondary".as_ptr());
            gtk_box_pack_start(root, label, 0, 1, 0);
        }
        gtk_widget_show_all(root);
        for widget in [root, count] {
            gtk_widget_set_no_show_all(widget, 1);
            gtk_widget_set_visible(widget, 0);
        }
        Self { root, name, count }
    }

    pub(super) unsafe fn bind(&self, recipients: Option<&CompactRecipients>, show_names: bool, width: i32) {
        let mut value = String::new();
        let mut tail = String::new();
        let mut badge_width = 0;
        if let Some(people) = recipients.filter(|_| width > 0) {
            let ids = catalogs();
            let names: Vec<_> = people.names(show_names, StockLabel::ReaderMe.label(ids)).take(LIMIT).collect();
            if !names.is_empty() {
                let mut host = Measure { line: self, names, template: StockLabel::ReaderTo.label(ids), prefix: StockLabel::ReaderExtraPrefix.label(ids) };
                let selected = stui_reader_recipient_selection(host.names.len() as i32, LIMIT as i32, people.total() as i32,
                    width, GAP, ptr::from_mut(&mut host).cast(), measure);
                value = host.label((selected >> 32) as usize);
                let extra = selected as i32;
                if extra > 0 {
                    tail = host.tail(extra);
                    badge_width = host.width(true, extra);
                }
            }
        }
        let set_text = |widget, text: &str| {
            if CStr::from_ptr(gtk_label_get_text(widget)).to_bytes() != text.as_bytes() {
                gtk_label_set_text(widget, cstring(text).as_ptr());
            }
        };
        set_text(self.name, &value);
        let mut gap = 0;
        if !tail.is_empty() {
            // GtkBox won't allocate an ellipsized label below its theme/font minimum.
            // Even a badge narrower than the row can otherwise be clipped to "+1"
            // instead of "+12". Keep the first name and restore the badge on resize.
            let mut minimum = 0;
            gtk_widget_get_preferred_width(self.name, &mut minimum, ptr::null_mut());
            let spare = width.saturating_sub(badge_width).saturating_sub(minimum);
            if badge_width > 0 && spare >= 0 {
                gap = (stui_reader_recipient_slot(width, badge_width, GAP) as i32).min(spare);
            } else {
                tail.clear();
            }
        }
        set_text(self.count, &tail);
        gtk_box_set_spacing(self.root, gap);
        gtk_widget_set_visible(self.count, i32::from(!tail.is_empty()));
        gtk_widget_set_visible(self.root, i32::from(!value.is_empty()));
    }

    #[cfg(test)]
    pub(super) unsafe fn text(&self) -> (&CStr, &CStr) {
        (CStr::from_ptr(gtk_label_get_text(self.name)), CStr::from_ptr(gtk_label_get_text(self.count)))
    }
}
