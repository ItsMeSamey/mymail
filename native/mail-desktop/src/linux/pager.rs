//! Message-list navigation; the footer does not consume space for a single page.
use super::{gtk::*, margins, SinglePane, Window};
use std::ffi::{c_void, CStr};

pub(super) struct Controls {
    pub(super) root: Widget,
    footer: Widget,
    newer: Widget,
    older: Widget,
}

impl Controls {
    pub(super) unsafe fn new(feed_scroll: Widget) -> Self {
        unsafe fn button(icon: &CStr, label: &CStr) -> Widget {
            let b = gtk_button_new_from_icon_name(icon.as_ptr(), 1);
            accessible_name(b, label);
            gtk_widget_set_tooltip_text(b, label.as_ptr());
            b
        }

        let root = gtk_box_new(1, 0);
        let footer = gtk_box_new(0, 4);
        margins(footer, 6, 4);
        let newer = button(c"go-previous-symbolic", c"Newer messages");
        let older = button(c"go-next-symbolic", c"Older messages");
        gtk_box_pack_start(footer, newer, 0, 0, 0);
        gtk_box_pack_end(footer, older, 0, 0, 0);
        gtk_box_pack_start(root, feed_scroll, 1, 1, 0);
        gtk_box_pack_end(root, footer, 0, 1, 0);
        gtk_widget_show_all(footer);
        gtk_widget_set_no_show_all(footer, 1);
        gtk_widget_set_visible(footer, 0);
        Self {
            root,
            footer,
            newer,
            older,
        }
    }

    pub(super) unsafe fn connect(&self, state: *mut c_void) {
        connect(self.newer, c"clicked", turn::<false> as *const (), state);
        connect(self.older, c"clicked", turn::<true> as *const (), state);
    }

    pub(super) unsafe fn update(&self, has_newer: bool, has_older: bool) {
        gtk_widget_set_sensitive(self.newer, i32::from(has_newer));
        gtk_widget_set_sensitive(self.older, i32::from(has_older));
        gtk_widget_set_visible(self.footer, i32::from(has_newer || has_older));
    }
}

unsafe extern "C" fn turn<const OLDER: bool>(_: Widget, state: *mut c_void) {
    let s = &*state.cast::<Window>();
    s.app.borrow_mut().turn_page(OLDER);
    s.single.set(SinglePane::Feed);
    s.publish_messages();
}
