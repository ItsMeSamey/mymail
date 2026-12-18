//! Passive reader envelope: the SDK chooses visible names; GTK measures the
//! real labels and ellipsizes only the names, keeping the count separate.
use super::{super::captions::catalogs, gtk::*, gtk_label_get_layout, gtk_widget_get_preferred_width, pango_layout_get_pixel_size};
use crate::{catalog::{format_reader_to, StockLabel}, reader_envelope::{CompactRecipients, RecipientNames, select_recipients}};
use smallthingz_native_ui::reader_header::stui_reader_recipient_slot;
use std::{ffi::{c_char, CStr}, ptr};

unsafe extern "C" {
    fn pango_layout_copy(layout: Widget) -> Widget;
    fn pango_layout_set_width(layout: Widget, width: i32);
    fn pango_layout_set_text(layout: Widget, text: *const c_char, bytes: i32);
    fn g_object_unref(object: Widget);
}

pub(super) struct Line { pub root: Widget, name: Widget, count: Widget }
const GAP: i32 = 4;

// One private layout per touched widget, never one per candidate. Reuse the
// winning text and width without publishing speculative accessibility labels.
struct Measure { layout: Widget, last: Option<(i32, String, i32)> }
impl Drop for Measure {
    fn drop(&mut self) {
        if !self.layout.is_null() { unsafe { g_object_unref(self.layout) }; }
    }
}
impl Measure {
    fn new() -> Self { Self { layout: ptr::null_mut(), last: None } }

    unsafe fn width(&mut self, widget: Widget, count: i32, text: String) -> i32 {
        if self.layout.is_null() {
            self.layout = pango_layout_copy(gtk_label_get_layout(widget));
            if self.layout.is_null() { return i32::MAX; }
            pango_layout_set_width(self.layout, -1);
        }
        pango_layout_set_text(self.layout, text.as_ptr().cast(), text.len() as i32);
        let mut width = 0;
        pango_layout_get_pixel_size(self.layout, &mut width, ptr::null_mut());
        self.last = Some((count, text, width));
        width
    }

    fn take(&mut self, count: i32) -> Option<(String, i32)> {
        self.last.take().filter(|(n, _, _)| *n == count).map(|(_, s, width)| (s, width))
    }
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
            let row = RecipientNames::collect(Some(people), show_names, StockLabel::ReaderMe.label(ids));
            let template = StockLabel::ReaderTo.label(ids);
            let prefix = StockLabel::ReaderExtraPrefix.label(ids);
            let label = |n: usize| format_reader_to(template, &row.names()[..n].join(", "));
            let mut name = Measure::new();
            let mut badge = Measure::new();
            let selected = select_recipients(row.names().len(), row.total, width, GAP, |extra, n| {
                if extra { badge.width(self.count, n, format!("{prefix}{n}")) }
                else { name.width(self.name, n, label(n as usize)) }
            });
            if let Some((n, extra)) = selected {
                value = name.take(n as i32).map(|(s, _)| s).unwrap_or_else(|| label(n));
                if extra > 0 {
                    if let Some(measured) = badge.take(extra) {
                        (tail, badge_width) = measured;
                    } else {
                        tail = format!("{prefix}{extra}");
                        badge_width = badge.width(self.count, extra, tail.clone());
                    }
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
