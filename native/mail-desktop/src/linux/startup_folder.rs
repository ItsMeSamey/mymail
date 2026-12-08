//! Settings chooses an initial folder, not a navigation destination. Only a live
//! native menu owns choice items; the App's published folders are the sole model.
use super::{captions, gtk::*, service_ui::wrap_caption, Window};
use crate::{catalog::StockLabel, App};
use std::{ffi::c_char, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_menu_button_new() -> Widget;
    fn gtk_menu_button_set_popup(button: Widget, menu: Widget);
    fn gtk_menu_new() -> Widget;
    fn gtk_menu_shell_append(menu: Widget, item: Widget);
    fn gtk_menu_shell_cancel(menu: Widget);
    fn gtk_check_menu_item_new_with_label(label: *const c_char) -> Widget;
    fn gtk_check_menu_item_set_draw_as_radio(item: Widget, radio: i32);
    fn gtk_check_menu_item_set_active(item: Widget, active: i32);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn g_object_set_data_full(object: Widget, key: *const c_char, data: Widget, free: Option<unsafe extern "C" fn(Widget)>);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
}

#[derive(Clone, Copy)]
pub(super) struct Field { group: Widget, pub button: Widget, value: Widget, menu: Widget }
struct Visit { epoch: u64, key: String, revision: i64 }
struct Choice { visit: Rc<Visit>, id: Option<i64> }
fn none() -> &'static str { StockLabel::NoFolderSelected.label(captions::catalogs()) }

impl Field {
    pub(super) unsafe fn new(actions: Widget) -> Self {
        let title = cstring(StockLabel::AutoSelectFolder.label(captions::catalogs()));
        let group = gtk_box_new(1, 4);
        let label = gtk_label_new(title.as_ptr());
        gtk_label_set_xalign(label, 0.);
        wrap_caption(label);
        gtk_box_pack_start(group, label, 0, 1, 0);
        let button = gtk_menu_button_new();
        let line = gtk_box_new(0, 4);
        let value = gtk_label_new(ptr::null());
        wrap_caption(value);
        gtk_label_set_xalign(value, 0.);
        gtk_box_pack_start(line, value, 1, 1, 0);
        let arrow = gtk_image_new_from_icon_name(c"pan-down-symbolic".as_ptr(), 1);
        accessible_role(arrow, c"redundant object");
        gtk_box_pack_end(line, arrow, 0, 0, 0);
        gtk_container_add(button, line);
        gtk_label_set_mnemonic_widget(label, button);
        accessible_name(button, &title);
        let menu = gtk_menu_new();
        gtk_menu_button_set_popup(button, menu);
        gtk_box_pack_start(group, button, 0, 1, 0);
        gtk_box_pack_start(actions, group, 0, 1, 0);
        gtk_widget_show_all(group);
        gtk_widget_set_no_show_all(group, 1);
        gtk_widget_set_visible(group, 0);
        Self { group, button, value, menu }
    }

    pub(super) unsafe fn connect(self, window: Widget) {
        connect(self.menu, c"show", show as *const (), window);
        connect(self.menu, c"map-event", mapped as *const (), window);
        connect(self.menu, c"selection-done", done as *const (), window);
    }
    pub(super) unsafe fn bind(self, app: &App) {
        let value = if app.startup_folder_unavailable() {
            StockLabel::FolderNotFound.label(captions::catalogs())
        } else {
            app.startup_folder_id().and_then(|id| app.folders.iter().find(|r| r.id == id))
                .map(|r| r.display_name(captions::folder_names())).unwrap_or_else(|| none())
        };
        let value = cstring(value);
        gtk_label_set_text(self.value, value.as_ptr());
        accessible_description(self.button, &value);
        gtk_widget_set_tooltip_text(self.button, value.as_ptr());
        gtk_widget_set_visible(self.group, i32::from(app.startup_folder_available()));
    }
    pub(super) unsafe fn dismiss(self, w: &Window) {
        invalidate(w);
        if gtk_widget_get_mapped(self.menu) != 0 { gtk_menu_shell_cancel(self.menu); }
    }
}
fn invalidate(w: &Window) -> u64 {
    let staging = (w.startup_visit.get() & !1).wrapping_add(2);
    w.startup_visit.set(staging);
    staging
}

// Odd tokens admit input only after all items have been appended. Rebinding,
// dismissal, or a reentrant new show revokes every old item.
unsafe extern "C" fn show(menu: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let staging = invalidate(w);
    clear(menu);
    if w.startup_visit.get() != staging || w.publishing.get() { return; }
    let (visit, current, rows) = {
        let Ok(app) = w.app.try_borrow() else { return };
        if !app.startup_folder_available() { return; }
        let key = match app.startup_folder_pref_key() {
            Ok(key) => key,
            Err(error) => { drop(app); if w.app.try_borrow_mut().is_ok() { w.set_notice(&error); } return; }
        };
        let names = captions::folder_names();
        let rows = app.folders.iter().filter(|r| r.can_set_startup_folder())
            .map(|r| (Some(r.id), cstring(r.display_name(names)))).collect::<Vec<_>>();
        let current = (!app.startup_folder_unavailable()).then(|| app.startup_folder_id());
        (Rc::new(Visit { epoch: staging | 1, key, revision: app.startup_folder_revision() }), current, rows)
    };
    for (id, name) in std::iter::once((None, cstring(none()))).chain(rows) {
        if w.startup_visit.get() != staging { return; }
        let item = gtk_check_menu_item_new_with_label(name.as_ptr());
        gtk_check_menu_item_set_draw_as_radio(item, 1);
        gtk_check_menu_item_set_active(item, i32::from(Some(id) == current));
        wrap_caption(gtk_bin_get_child(item));
        let choice = Box::new(Choice { visit: visit.clone(), id });
        g_object_set_data_full(item, c"mail-start-choice".as_ptr(), Box::into_raw(choice).cast(), Some(free_choice));
        connect(item, c"activate", activate as *const (), data);
        gtk_widget_show_all(item);
        gtk_menu_shell_append(menu, item);
    }
    if w.startup_visit.get() == staging { w.startup_visit.set(visit.epoch); }
}

unsafe extern "C" fn free_choice(data: Widget) { drop(Box::from_raw(data.cast::<Choice>())); }
unsafe extern "C" fn mapped(menu: Widget, _: Widget, data: Widget) -> i32 {
    if (*data.cast::<Window>()).startup_visit.get() & 1 == 0 { gtk_menu_shell_cancel(menu); }
    0
}
unsafe extern "C" fn done(menu: Widget, data: Widget) {
    // GtkMenuShell emits selection-done AFTER activation, including for AT.
    if gtk_widget_get_mapped(menu) == 0 { invalidate(&*data.cast::<Window>()); clear(menu); }
}
unsafe extern "C" fn activate(item: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let field = w.inbox_settings.startup;
    if w.publishing.get() || gtk_widget_get_mapped(field.button) == 0 || gtk_widget_get_parent(item) != field.menu { return; }
    let choice = g_object_get_data(item, c"mail-start-choice".as_ptr()).cast::<Choice>();
    let Some(choice) = choice.as_ref() else { return };
    let (id, visit) = (choice.id, choice.visit.clone());
    if visit.epoch != w.startup_visit.get() { return; }
    let result = {
        let Ok(mut app) = w.app.try_borrow_mut() else { return };
        if !app.startup_folder_available() || app.startup_folder_revision() != visit.revision {
            Err(StockLabel::FolderNotFound.label(captions::catalogs()).to_owned())
        } else {
            app.set_startup_folder_with(id, |key, token| {
                if key != visit.key { return Err(crate::store::SOURCE_CHANGED.into()); }
                w.prefs.save_startup_folder(key, token)
            })
        }
    };
    if let Err(error) = result { w.set_notice(&error); }
    // Only the setting changes; leave the folder, reader and scroll untouched.
    field.bind(&w.app.borrow());
}

#[cfg(test)]
#[path = "startup_folder_tests.rs"]
mod tests;
