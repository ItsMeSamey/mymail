//! The actionable sender card retains the original name and mailbox labels. Keep each native
//! menu item bound to the exact reader offer; never derive a route from its label.
use super::super::{drafts, gtk::*, Window};
use crate::{draft::DraftSession, reader_load::ReadRequest, App};
use std::{cell::{Cell, RefCell}, ffi::c_char, ptr};

unsafe extern "C" {
    fn gtk_widget_set_halign(widget: Widget, align: i32);
    fn gtk_widget_reparent(widget: Widget, parent: Widget);
    fn gtk_css_provider_new() -> Widget;
    fn gtk_css_provider_load_from_data(provider: Widget, css: *const c_char, len: isize, error: *mut Widget) -> i32;
    fn gtk_style_context_add_provider(context: Widget, provider: Widget, priority: u32);
    fn g_object_unref(object: Widget);
    fn gtk_menu_button_new() -> Widget;
    fn gtk_menu_button_set_popup(button: Widget, menu: Widget);
    fn gtk_toggle_button_set_active(button: Widget, active: i32);
    fn gdk_event_triggers_context_menu(event: Widget) -> i32;
    fn gtk_menu_new() -> Widget;
    fn gtk_menu_shell_append(menu: Widget, item: Widget);
    fn gtk_image_menu_item_new_with_label(text: *const c_char) -> Widget;
    fn gtk_image_menu_item_set_image(item: Widget, image: Widget);
    fn gtk_image_menu_item_set_always_show_image(item: Widget, show: i32);
}

pub(super) struct SenderMenu {
    pub(super) button: Widget,
    pub(super) slot: Widget,
    author: Widget,
    holder: Widget,
    chevron: Widget,
    menu: Widget,
    window: Cell<Widget>,
    offer: RefCell<Option<(Widget, ReadRequest, Box<str>)>>,
}

impl SenderMenu {
    pub(super) unsafe fn new(sender: Widget, address: Widget) -> Self {
        let author = gtk_box_new(1, 0);
        let name_line = gtk_box_new(0, 4);
        gtk_box_pack_start(name_line, sender, 1, 1, 0);
        let chevron = gtk_image_new_from_icon_name(c"pan-down-symbolic".as_ptr(), 1);
        accessible_role(chevron, c"redundant object");
        gtk_widget_set_no_show_all(chevron, 1);
        gtk_box_pack_end(name_line, chevron, 0, 0, 0);
        // The disclosure shares only the name line. The full-width mailbox
        // keeps its original middle ellipsis even at large text sizes.
        gtk_box_pack_start(author, name_line, 0, 0, 0);
        gtk_box_pack_start(author, address, 0, 0, 0);
        let slot = gtk_box_new(1, 0);
        gtk_box_pack_start(slot, author, 0, 1, 0);
        let button = gtk_menu_button_new();
        gtk_widget_set_halign(button, 1); // GTK_ALIGN_START, also follows RTL.
        let style = gtk_widget_get_style_context(button);
        gtk_style_context_add_class(style, c"flat".as_ptr());
        // Keep the passive card's two text baselines and logical start. Change
        // only this control's geometry; preserve native hover and focus paint.
        let css = gtk_css_provider_new();
        gtk_css_provider_load_from_data(css, c"button { min-height:0; min-width:0; padding:0; border-width:0; outline-offset:-1px; }".as_ptr(), -1, ptr::null_mut());
        gtk_style_context_add_provider(style, css, 600);
        g_object_unref(css);
        accessible_description(button, c"");
        let holder = gtk_box_new(1, 0);
        gtk_container_add(button, holder);
        let menu = gtk_menu_new();
        gtk_menu_button_set_popup(button, menu);
        connect(button, c"popup-menu", popup as *const (), ptr::null_mut());
        connect(button, c"button-press-event", context_press as *const (), ptr::null_mut());
        gtk_box_pack_start(slot, button, 0, 1, 0);
        gtk_widget_show_all(holder);
        gtk_widget_set_no_show_all(button, 1);
        Self { button, slot, author, holder, chevron, menu, window: Cell::new(ptr::null_mut()), offer: RefCell::new(None) }
    }

    pub(super) fn connect(&self, window: Widget) { self.window.set(window); }

    pub(super) unsafe fn dismiss(&self) { gtk_toggle_button_set_active(self.button, 0); }

    pub(super) unsafe fn bind(&self, offered: Option<(ReadRequest, &str)>, name: &str) {
        let previous = self.offer.borrow_mut().take();
        if previous.is_some() != offered.is_some() {
            // Keep a single native label pair (and its ellipsis, tooltips and
            // accessible text), reparented only when actionability changes.
            gtk_widget_reparent(self.author, if offered.is_some() { self.holder } else { self.slot });
            gtk_widget_set_visible(self.chevron, i32::from(offered.is_some()));
        }
        if let Some((item, _, _)) = previous { gtk_widget_destroy(item); }
        if let Some((key, address)) = offered {
            let mailbox = cstring(address);
            if name.is_empty() { accessible_name(self.button, &mailbox); }
            else { accessible_name(self.button, &cstring(&format!("{name}, {address}"))); }
            gtk_widget_set_tooltip_text(self.button, mailbox.as_ptr());
            let caption = drafts::compose_caption();
            let item = gtk_image_menu_item_new_with_label(caption.as_ptr());
            let image = gtk_image_new_from_icon_name(drafts::COMPOSE_ICON.as_ptr(), 1);
            gtk_image_menu_item_set_image(item, image);
            gtk_image_menu_item_set_always_show_image(item, 1);
            gtk_menu_shell_append(self.menu, item);
            gtk_widget_show_all(item);
            if !self.window.get().is_null() {
                connect(item, c"activate", activate as *const (), self.window.get());
            }
            *self.offer.borrow_mut() = Some((item, key, address.into()));
        } else {
            accessible_name(self.button, c"");
            gtk_widget_set_tooltip_text(self.button, ptr::null());
        }
        gtk_widget_set_visible(self.button, i32::from(offered.is_some()));
    }

    unsafe fn draft(&self, app: &App, item: Widget) -> Option<DraftSession> {
        if gtk_widget_get_mapped(self.button) == 0 { return None; }
        let offer = self.offer.borrow();
        let (current, key, address) = offer.as_ref()?;
        // Even an activation already queued for a retired native item cannot
        // use a newer row's offer, including the same mailbox on another row.
        if *current != item { return None; }
        app.sender_draft(*key, address)
    }
}

// Normal click/Space uses GtkMenuButton. The platform context gesture and
// Menu/Shift+F10 keybinding open exactly the same native menu.
unsafe extern "C" fn popup(button: Widget, _: Widget) -> i32 {
    gtk_toggle_button_set_active(button, 1);
    1
}
unsafe extern "C" fn context_press(button: Widget, event: Widget, _: Widget) -> i32 {
    if gdk_event_triggers_context_menu(event) != 0 { popup(button, ptr::null_mut()) } else { 0 }
}

unsafe extern "C" fn activate(item: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let draft = w.app.try_borrow().ok().and_then(|app| w.details.sender_menu.draft(&app, item));
    if let Some(draft) = draft { drafts::open_editor(&w.drafts, Some(draft)); }
}
