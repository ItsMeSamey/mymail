//! The actionable sender card retains the original name and mailbox labels. Keep each native
//! menu item bound to the exact reader offer; never derive a route from its label.
use super::super::{captions::catalogs, drafts, gtk::*, Window};
use crate::{catalog::{sender_copy_label, StockLabel}, draft::DraftSession, reader_envelope::{SenderCopy, SenderOffer}, reader_load::ReadRequest, App};
use std::{cell::{Cell, RefCell}, ffi::{c_char, CStr}, ptr};

unsafe extern "C" {
    fn gtk_widget_set_halign(widget: Widget, align: i32);
    fn gtk_widget_reparent(widget: Widget, parent: Widget);
    fn gtk_css_provider_new() -> Widget;
    fn gtk_css_provider_load_from_data(provider: Widget, css: *const c_char, len: isize, error: *mut Widget) -> i32;
    fn gtk_style_context_add_provider(context: Widget, provider: Widget, priority: u32);
    fn g_object_ref_sink(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn gtk_widget_get_clipboard(widget: Widget, selection: Widget) -> Widget;
    fn gdk_atom_intern_static_string(name: *const c_char) -> Widget;
    fn gtk_clipboard_set_text(clipboard: Widget, text: *const c_char, len: i32);
    fn gtk_menu_button_new() -> Widget;
    fn gtk_menu_button_set_popup(button: Widget, menu: Widget);
    fn gtk_toggle_button_set_active(button: Widget, active: i32);
    fn gtk_toggle_button_get_active(button: Widget) -> i32;
    fn gtk_widget_get_visible(widget: Widget) -> i32;
    fn gtk_menu_shell_cancel(menu: Widget);
    fn gdk_event_triggers_context_menu(event: Widget) -> i32;
    fn gtk_menu_new() -> Widget;
    fn gtk_menu_shell_append(menu: Widget, item: Widget);
    fn gtk_image_menu_item_new_with_label(text: *const c_char) -> Widget;
    fn gtk_image_menu_item_set_image(item: Widget, image: Widget);
    fn gtk_image_menu_item_set_always_show_image(item: Widget, show: i32);
}

// GTK's insert/show/destroy signals can synchronously retire or replace the
// menu. Own a reference to every staged item before exposing it to GTK.
struct MenuItems([Widget; 3]);
impl Drop for MenuItems {
    fn drop(&mut self) {
        for &item in &self.0 {
            if !item.is_null() { unsafe { gtk_widget_destroy(item); g_object_unref(item); } }
        }
    }
}

struct BoundOffer {
    key: ReadRequest,
    address: Box<str>,
    name: Option<Box<str>>,
    // Compose, Copy address, optional Copy name and address.
    items: Option<MenuItems>,
}

enum Activation { Compose(DraftSession), Copy(String) }

pub(super) struct SenderMenu {
    pub(super) button: Widget,
    pub(super) slot: Widget,
    author: Widget,
    holder: Widget,
    chevron: Widget,
    menu: Widget,
    offer: RefCell<Option<BoundOffer>>,
    generation: Cell<u64>,
    binding: Cell<u64>, // Last bind, unaffected by popup show/dismiss on that same sender.
    interrupted_map: Cell<bool>,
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
        Self { button, slot, author, holder, chevron, menu, offer: RefCell::new(None), generation: Cell::new(0),
            binding: Cell::new(0), interrupted_map: Cell::new(false) }
    }

    pub(super) unsafe fn connect(&self, window: Widget) {
        connect(self.menu, c"show", menu_shown as *const (), window);
        connect(self.menu, c"map-event", menu_mapped as *const (), window);
        // selection-done follows activation (unmapping precedes it), and also runs for Escape.
        connect(self.menu, c"selection-done", menu_done as *const (), window);
    }

    fn invalidate(&self) -> u64 {
        let generation = self.generation.get().wrapping_add(1);
        self.generation.set(generation);
        generation
    }

    fn retire_items(&self) -> u64 {
        let generation = self.invalidate();
        let retired = self.offer.borrow_mut().as_mut().and_then(|o| o.items.take());
        drop(retired); // No RefCell borrow across GTK destruction.
        generation
    }

    pub(super) unsafe fn dismiss(&self) {
        let generation = self.retire_items();
        if self.generation.get() != generation { return; }
        if gtk_widget_get_mapped(self.menu) != 0 {
            gtk_menu_shell_cancel(self.menu); // Unchecking GtkMenuButton alone leaves GtkMenu's grab.
        } else if gtk_widget_get_visible(self.menu) != 0 {
            // GtkMenu::show runs before GTK has mapped its popup/grab window.
            // Don't cancel that half-open grab; resolve the intent on map-event.
            self.interrupted_map.set(true);
        }
        if self.generation.get() == generation { gtk_toggle_button_set_active(self.button, 0); }
    }

    unsafe fn item(&self, caption: &CStr, icon: &CStr, window: Widget) -> Widget {
        let item = g_object_ref_sink(gtk_image_menu_item_new_with_label(caption.as_ptr()));
        gtk_image_menu_item_set_image(item, gtk_image_new_from_icon_name(icon.as_ptr(), 1));
        gtk_image_menu_item_set_always_show_image(item, 1);
        connect(item, c"activate", activate as *const (), window);
        item
    }

    pub(super) unsafe fn bind(&self, offered: Option<(ReadRequest, SenderOffer<'_>)>, name: &str) {
        let generation = self.invalidate();
        self.binding.set(generation);
        let current = || self.binding.get() == generation;
        let next = offered.map(|(key, p)| BoundOffer { key, items: None, address: p.address.into(), name: p.name.map(Into::into) });
        let previous = self.offer.replace(next);
        drop(previous);
        if !current() { return; }
        let parent = if offered.is_some() { self.holder } else { self.slot };
        if gtk_widget_get_parent(self.author) != parent {
            // Keep one native label pair; consult its actual GTK parent even
            // if a previous binding was interrupted before moving the labels.
            gtk_widget_reparent(self.author, parent);
            if !current() { return; }
        }
        gtk_widget_set_visible(self.chevron, i32::from(offered.is_some()));
        if !current() { return; }
        if let Some((_, participant)) = offered {
            let address = participant.address;
            let mailbox = cstring(address);
            if name.is_empty() { accessible_name(self.button, &mailbox); }
            else { accessible_name(self.button, &cstring(&format!("{name}, {address}"))); }
            if !current() { return; }
            gtk_widget_set_tooltip_text(self.button, mailbox.as_ptr());
        } else {
            accessible_name(self.button, c"");
            if !current() { return; }
            gtk_widget_set_tooltip_text(self.button, ptr::null());
        }
        if current() { gtk_widget_set_visible(self.button, i32::from(offered.is_some())); }
    }

    unsafe fn show_items(&self, window: Widget) {
        let generation = self.retire_items();
        if self.generation.get() != generation { return; }
        let Some(named) = self.offer.borrow().as_ref().map(|o| o.name.is_some()) else { return };
        let copy = |action| self.item(&cstring(sender_copy_label(action, catalogs())), c"edit-copy-symbolic", window);
        let compose_to = cstring(StockLabel::ComposeMessageTo.label(catalogs()));
        let staged = MenuItems([self.item(&compose_to, drafts::COMPOSE_ICON, window),
            copy(SenderCopy::Address), if named { copy(SenderCopy::NameAndAddress) } else { ptr::null_mut() }]);
        for &item in staged.0.iter().filter(|item| !item.is_null()) {
            if self.generation.get() != generation { return; }
            gtk_menu_shell_append(self.menu, item);
            if self.generation.get() != generation || gtk_widget_get_parent(item) != self.menu { return; }
            gtk_widget_show_all(item);
            if self.generation.get() != generation || gtk_widget_get_parent(item) != self.menu { return; }
        }
        if self.generation.get() == generation
            && staged.0.iter().all(|&item| item.is_null() || gtk_widget_get_parent(item) == self.menu) {
            if let Some(offer) = self.offer.borrow_mut().as_mut() { offer.items = Some(staged); }
        }
    }

    unsafe fn activation(&self, app: &App, item: Widget) -> Option<Activation> {
        if gtk_widget_get_mapped(self.button) == 0 { return None; }
        let offer = self.offer.borrow();
        let bound = offer.as_ref()?;
        // A native item already retired by selection/reload never retargets.
        let action = match bound.items.as_ref()?.0.iter().position(|&current| current == item)? {
            0 => return app.sender_draft(bound.key, &bound.address).map(Activation::Compose),
            1 => SenderCopy::Address,
            _ => SenderCopy::NameAndAddress,
        };
        let exact = SenderOffer { address: &bound.address, name: bound.name.as_deref() };
        app.sender_copy(bound.key, exact, action).map(Activation::Copy)
    }
}

unsafe extern "C" fn menu_shown(_: Widget, window: Widget) {
    let sender = &(*window.cast::<Window>()).details.sender_menu;
    sender.interrupted_map.set(false);
    sender.show_items(window);
    // A recursive open of this same menu does not emit show again. Once
    // that interrupted publication has unwound, let GTK measure the new
    // sender's rows before it sizes the popup, not a temporarily empty menu.
    let needs_items = sender.offer.borrow().as_ref().is_some_and(|o| o.items.is_none());
    if sender.interrupted_map.get() && gtk_toggle_button_get_active(sender.button) != 0 && needs_items {
        sender.show_items(window);
    }
}
unsafe extern "C" fn menu_mapped(menu: Widget, _: Widget, window: Widget) -> i32 {
    let sender = &(*window.cast::<Window>()).details.sender_menu;
    if sender.interrupted_map.replace(false) {
        let offered = sender.offer.borrow().as_ref().map(|o| o.items.is_some());
        if gtk_toggle_button_get_active(sender.button) == 0 || offered.is_none() {
            gtk_menu_shell_cancel(menu);
        } else if offered == Some(false) {
            // A fresh open while GTK was already showing the same GtkMenu
            // doesn't emit show a second time. Only publish the latest binding.
            sender.show_items(window);
        }
    }
    0
}
unsafe extern "C" fn menu_done(menu: Widget, window: Widget) {
    // An activation callback can already have reopened this very GtkMenu.
    if gtk_widget_get_mapped(menu) == 0 { (*window.cast::<Window>()).details.sender_menu.retire_items(); }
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
    let menu = &w.details.sender_menu;
    let action = w.app.try_borrow().ok().and_then(|app| menu.activation(&app, item));
    match action {
        Some(Activation::Compose(draft)) => { drafts::open_editor(&w.drafts, Some(draft)); }
        Some(Activation::Copy(text)) => {
            // Use only this display's explicit CLIPBOARD, never its primary
            // selection. GTK copies the UTF-8 bytes before returning.
            if text.is_empty() || text.contains('\0') { return; }
            let Ok(len) = i32::try_from(text.len()) else { return };
            let clipboard = gtk_widget_get_clipboard(menu.button, gdk_atom_intern_static_string(c"CLIPBOARD".as_ptr()));
            if !clipboard.is_null() { gtk_clipboard_set_text(clipboard, text.as_ptr().cast(), len); }
        }
        None => {}
    }
}


#[cfg(test)]
#[path = "sender_menu_reentry_tests.rs"]
mod reentry_tests;
