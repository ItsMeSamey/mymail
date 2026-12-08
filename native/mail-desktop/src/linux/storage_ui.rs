//! GTK adapter for the shared storage chart. Only the selected profile and its dialog's cancellation flag cross to GIO's worker.
use super::{captions::catalogs, gtk::*};
use crate::storage::{measure_view_while, Presentation, Row, Snapshot};
use smallthingz_native_ui::mail::storage_labels::StorageLabel;
use smallthingz_native_ui::{footer::Rect, ring::RingPaint};
use std::{
    cell::{Cell, RefCell},
    ffi::c_char,
    path::{Path, PathBuf},
    ptr,
    rc::{Rc, Weak},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
};

type Destroy = Option<unsafe extern "C" fn(Widget)>;
#[link(name = "libgio-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_task_new(
        source: Widget,
        cancel: Widget,
        callback: unsafe extern "C" fn(Widget, Widget, Widget),
        data: Widget,
    ) -> Widget;
    fn g_task_set_task_data(task: Widget, data: Widget, destroy: Destroy);
    fn g_task_run_in_thread(
        task: Widget,
        worker: unsafe extern "C" fn(Widget, Widget, Widget, Widget),
    );
    fn g_task_return_pointer(task: Widget, value: Widget, destroy: Destroy);
    fn g_task_propagate_pointer(task: Widget, error: *mut Widget) -> Widget;
}
#[link(name = "libcairo.so.2", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn cairo_set_source_rgba(cr: Widget, r: f64, g: f64, b: f64, a: f64);
    fn cairo_set_line_width(cr: Widget, w: f64);
    fn cairo_arc(cr: Widget, x: f64, y: f64, r: f64, start: f64, end: f64);
    fn cairo_stroke(cr: Widget);
    fn cairo_save(cr: Widget);
    fn cairo_restore(cr: Widget);
    fn cairo_new_sub_path(cr: Widget);
    fn cairo_clip(cr: Widget);
    fn cairo_arc_negative(cr: Widget, x: f64, y: f64, r: f64, start: f64, end: f64);
    fn cairo_fill(cr: Widget);
}
unsafe extern "C" {
    fn gtk_expander_new(text: *const c_char) -> Widget;
    fn gtk_expander_set_expanded(expander: Widget, expanded: i32);
    fn gtk_popover_get_type() -> usize;
    fn gtk_widget_get_ancestor(w: Widget, t: usize) -> Widget;
    fn gtk_popover_popdown(p: Widget);
    fn gtk_dialog_new() -> Widget;
    fn gtk_dialog_get_content_area(dialog: Widget) -> Widget;
    fn gtk_dialog_add_button(dialog: Widget, label: *const c_char, response: i32) -> Widget;
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_window_set_destroy_with_parent(window: Widget, enabled: i32);
    fn gtk_window_set_modal(window: Widget, enabled: i32);
    fn gtk_container_set_border_width(container: Widget, width: u32);
    fn gtk_button_new_with_label(label: *const c_char) -> Widget;
    fn gtk_button_set_image(button: Widget, image: Widget);
    fn gtk_button_set_always_show_image(button: Widget, show: i32);
    fn gtk_drawing_area_new() -> Widget;
    fn gtk_widget_set_size_request(widget: Widget, w: i32, h: i32);
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
    fn gtk_widget_get_allocated_height(widget: Widget) -> i32;
    fn gtk_widget_queue_draw(widget: Widget);
    fn gtk_style_context_get_color(context: Widget, state: u32, color: *mut [f64; 4]);
    fn gtk_style_context_lookup_color(
        context: Widget,
        name: *const c_char,
        color: *mut [f64; 4],
    ) -> i32;
    fn gtk_style_context_save(context: Widget);
    fn gtk_style_context_restore(context: Widget);
    fn gtk_render_background(context: Widget, cr: Widget, x: f64, y: f64, width: f64, height: f64);
    fn gtk_widget_set_valign(widget: Widget, align: i32);
    fn g_object_set_data_full(object: Widget, key: *const c_char, data: Widget, destroy: Destroy);
    fn g_object_unref(object: Widget);
}
unsafe extern "C" fn free<T>(p: Widget) {
    drop(Box::from_raw(p.cast::<T>()));
}
fn boxed<T>(x: T) -> Widget {
    Box::into_raw(Box::new(x)).cast()
}
struct Action {
    parent: Widget,
    account: super::AccountRef,
}
// One per dialog, shared only with that dialog's worker. Reopening the same
// profile never revives work belonging to a destroyed dialog.
struct Scan {
    path: PathBuf,
    closed: AtomicBool,
}
impl Scan {
    fn closed(&self) -> bool {
        self.closed.load(Ordering::Acquire)
    }
}
unsafe extern "C" fn release_scan(data: Widget) {
    drop(Arc::from_raw(data.cast::<Scan>()));
}
struct Ui {
    scan: Arc<Scan>,
    area: Widget,
    summary: Widget,
    legend: Widget,
    retry: Widget,
    busy: Cell<bool>,
    view: RefCell<Presentation>,
    usage: Cell<Option<Snapshot>>,
    light: Cell<bool>,
}
unsafe fn label(text: &str) -> Widget {
    let w = gtk_label_new(cstring(text).as_ptr());
    gtk_label_set_xalign(w, 0.);
    gtk_label_set_line_wrap(w, 1);
    gtk_label_set_line_wrap_mode(w, 2);
    gtk_label_set_max_width_chars(w, 44);
    w
}
unsafe fn foreground(w: Widget) -> [f64; 4] {
    let mut c = [0.; 4];
    gtk_style_context_get_color(gtk_widget_get_style_context(w), 0, &mut c);
    c
}
unsafe fn light(w: Widget) -> bool {
    let [r, g, b, _] = foreground(w);
    0.2126 * r + 0.7152 * g + 0.0722 * b < 0.5
}
unsafe extern "C" fn draw(w: Widget, cr: Widget, data: Widget) -> i32 {
    let ui = &*data.cast::<Rc<Ui>>();
    let [r, g, b, _] = foreground(w);
    let outline =
        0x66000000 | ((r * 255.) as u32) << 16 | ((g * 255.) as u32) << 8 | (b * 255.) as u32;
    let rect = Rect {
        x: 0,
        y: 0,
        width: gtk_widget_get_allocated_width(w).max(0) as u32,
        height: gtk_widget_get_allocated_height(w).max(0) as u32,
    };
    let style = gtk_widget_get_style_context(w);
    let mut marker = [0.; 4];
    // Only the material provider with a usable cached tile publishes this name.
    let grain = if gtk_style_context_lookup_color(
        style,
        c"mail_storage_grain".as_ptr(),
        &mut marker,
    ) != 0
    {
        (marker[3] * 255.).round() as u8
    } else {
        0
    };
    ui.view
        .borrow()
        .chart
        .paint(rect, 1., outline, grain, |op| {
            let (argb, start, sweep) = match op.paint {
                RingPaint::Oval { argb } => (argb, 0., 360.),
                RingPaint::Arc {
                    argb,
                    start_degrees,
                    sweep_degrees,
                    ..
                } => (argb, start_degrees, sweep_degrees),
                RingPaint::Grain { .. } => {
                    // GTK owns the precomposited tile; clip its transparent CSS
                    // layer to the SDK annulus without touching the sector ink.
                    let b = op.bounds;
                    cairo_save(cr);
                    cairo_new_sub_path(cr);
                    cairo_arc(
                        cr,
                        b.center_x,
                        b.center_y,
                        b.outer_radius,
                        0.,
                        std::f64::consts::TAU,
                    );
                    cairo_new_sub_path(cr);
                    cairo_arc_negative(
                        cr,
                        b.center_x,
                        b.center_y,
                        b.inner_radius,
                        std::f64::consts::TAU,
                        0.,
                    );
                    cairo_clip(cr);
                    gtk_style_context_save(style);
                    gtk_style_context_add_class(style, c"mail-material-grain".as_ptr());
                    gtk_render_background(
                        style,
                        cr,
                        0.,
                        0.,
                        f64::from(rect.width),
                        f64::from(rect.height),
                    );
                    gtk_style_context_restore(style);
                    cairo_restore(cr);
                    return;
                }
            };
            let channel = |s: u32| f64::from((argb >> s) & 255) / 255.;
            let b = op.bounds;
            cairo_set_source_rgba(cr, channel(16), channel(8), channel(0), channel(24));
            cairo_set_line_width(cr, b.outer_radius - b.inner_radius);
            cairo_arc(
                cr,
                b.center_x,
                b.center_y,
                (b.outer_radius + b.inner_radius) * 0.5,
                f64::from(start).to_radians(),
                f64::from(start + sweep).to_radians(),
            );
            cairo_stroke(cr);
        });
    0
}
unsafe extern "C" fn swatch(_: Widget, cr: Widget, color: Widget) -> i32 {
    let color = color.addr() as u32;
    let channel = |s: u32| f64::from((color >> s) & 255) / 255.;
    cairo_set_source_rgba(cr, channel(16), channel(8), channel(0), channel(24));
    cairo_arc(cr, 6., 6., 5., 0., std::f64::consts::TAU);
    cairo_fill(cr);
    0
}
unsafe fn pack_row(container: Widget, row: &Row) {
    let line = gtk_box_new(0, 8);
    if let Some(color) = row.argb {
        let marker = gtk_drawing_area_new();
        gtk_widget_set_size_request(marker, 12, 12);
        gtk_widget_set_valign(marker, 3);
        connect(
            marker,
            c"draw",
            swatch as *const (),
            std::ptr::without_provenance_mut(color as usize),
        );
        accessible_name(marker, c"");
        gtk_box_pack_start(line, marker, 0, 0, 0);
    }
    gtk_box_pack_start(
        line,
        label(&format!("{}: {}", row.label, row.value)),
        1,
        1,
        0,
    );
    gtk_box_pack_start(container, line, 0, 0, 0);
}
unsafe fn show(ui: &Ui, usage: Option<&Snapshot>) {
    let palette = light(ui.area);
    ui.light.set(palette);
    ui.usage.set(usage.copied());
    let view = Presentation::new(usage, palette, catalogs());
    gtk_label_set_text(ui.summary, cstring(&view.summary).as_ptr());
    accessible_description(ui.area, &cstring(&view.summary));
    clear(ui.legend);
    if usage.is_some() {
        let details = gtk_expander_new(cstring(StorageLabel::Categories.label(catalogs())).as_ptr());
        let list = gtk_box_new(1, 6);
        for row in &view.files {
            pack_row(list, row);
        }
        gtk_container_add(details, list);
        gtk_expander_set_expanded(details, 1);
        gtk_box_pack_start(ui.legend, details, 0, 0, 0);
        if let Some(row) = &view.shared_drafts {
            pack_row(ui.legend, row);
        }
    }
    gtk_widget_set_visible(ui.retry, i32::from(view.retry));
    ui.view.replace(view);
    gtk_widget_show_all(ui.legend);
    gtk_widget_queue_draw(ui.area);
}
unsafe extern "C" fn style(w: Widget, data: Widget) {
    let ui = &*data.cast::<Rc<Ui>>();
    if !ui.scan.closed() && ui.light.get() != light(w) {
        show(ui, ui.usage.get().as_ref());
    }
}
unsafe extern "C" fn work(task: Widget, _: Widget, data: Widget, _: Widget) {
    let default = crate::default_profile().ok();
    let scan = &*data.cast::<Scan>();
    let usage = measure_view_while(
        Some(scan.path.as_path()),
        default.as_deref().and_then(Path::parent),
        || scan.closed(),
    );
    g_task_return_pointer(task, boxed(usage), Some(free::<Option<Snapshot>>));
}
unsafe extern "C" fn finished(_: Widget, task: Widget, data: Widget) {
    let owner = Box::from_raw(data.cast::<Weak<Ui>>());
    let result = g_task_propagate_pointer(task, ptr::null_mut()).cast::<Option<Snapshot>>();
    let usage = if result.is_null() {
        Some(Snapshot::failed())
    } else {
        *Box::from_raw(result)
    };
    if let (Some(ui), Some(usage)) = (owner.upgrade(), usage) {
        if !ui.scan.closed() {
            ui.busy.set(false);
            show(&ui, Some(&usage));
        }
    }
}
unsafe fn read(ui: &Rc<Ui>) {
    if ui.scan.closed() || ui.busy.replace(true) {
        return;
    }
    show(ui, None);
    let task = g_task_new(
        ptr::null_mut(),
        ptr::null_mut(),
        finished,
        boxed(Rc::downgrade(ui)),
    );
    g_task_set_task_data(task, Arc::into_raw(Arc::clone(&ui.scan)).cast_mut().cast(), Some(release_scan));
    g_task_run_in_thread(task, work);
    g_object_unref(task);
}
unsafe extern "C" fn response(dialog: Widget, id: i32, data: Widget) {
    if id == 1 {
        read(&*data.cast::<Rc<Ui>>());
    } else {
        gtk_widget_destroy(dialog);
    }
}
unsafe extern "C" fn destroyed(_: Widget, data: Widget) {
    (&*data.cast::<Rc<Ui>>()).scan.closed.store(true, Ordering::Release);
}
unsafe extern "C" fn open(button: Widget, data: Widget) {
    let a = &*data.cast::<Action>();
    let Some(path) = super::action_profile(&a.account) else { return };
    // Release the popover grab before showing a modal dialog. Its owner keeps
    // the settings action attached when the popover is hidden.
    let popover = gtk_widget_get_ancestor(button, gtk_popover_get_type());
    if !popover.is_null() {
        gtk_popover_popdown(popover);
    }
    let dialog = gtk_dialog_new();
    // A transient is a separate CSS root. Bind the same material as the main
    // window so its viewport, buttons and inherited ink follow live appearance.
    gtk_widget_set_name(dialog, c"smallthingz-mail".as_ptr());
    gtk_window_set_title(
        dialog,
        cstring(StorageLabel::Title.label(catalogs())).as_ptr(),
    );
    gtk_window_set_transient_for(dialog, a.parent);
    gtk_window_set_destroy_with_parent(dialog, 1);
    gtk_window_set_modal(dialog, 1);
    gtk_window_set_default_size(dialog, 400, 460);
    let scroll = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
    gtk_scrolled_window_set_policy(scroll, 2, 1);
    let content = gtk_box_new(1, 10);
    gtk_container_set_border_width(content, 16);
    gtk_container_add(scroll, content);
    gtk_box_pack_start(gtk_dialog_get_content_area(dialog), scroll, 1, 1, 0);

    let summary = label("");
    gtk_box_pack_start(content, summary, 0, 0, 0);
    let area = gtk_drawing_area_new();
    accessible_name(area, &cstring(StorageLabel::Breakdown.label(catalogs())));
    gtk_widget_set_size_request(area, -1, 128);
    gtk_box_pack_start(content, area, 0, 0, 0);
    let legend = gtk_box_new(1, 6);
    gtk_box_pack_start(content, legend, 0, 0, 0);
    let retry = gtk_dialog_add_button(
        dialog,
        cstring(StorageLabel::Retry.label(catalogs())).as_ptr(),
        1,
    );
    gtk_widget_set_no_show_all(retry, 1);
    let close = gtk_dialog_add_button(
        dialog,
        cstring(StorageLabel::Close.label(catalogs())).as_ptr(),
        -7,
    );
    let state = boxed(Rc::new(Ui {
        scan: Arc::new(Scan {
            path,
            closed: AtomicBool::new(false),
        }),
        area,
        legend,
        summary,
        retry,
        busy: Cell::new(false),
        usage: Cell::new(None),
        light: Cell::new(light(area)),
        view: RefCell::new(Presentation::new(None, light(area), catalogs())),
    }));
    g_object_set_data_full(
        dialog,
        c"mail-storage".as_ptr(),
        state,
        Some(free::<Rc<Ui>>),
    );
    connect(dialog, c"destroy", destroyed as *const (), state);
    connect(dialog, c"response", response as *const (), state);
    connect(area, c"style-updated", style as *const (), state);
    connect(area, c"draw", draw as *const (), state);
    gtk_widget_show_all(dialog);
    gtk_widget_grab_focus(close);
    read(&*state.cast::<Rc<Ui>>());
}
pub(super) unsafe fn action(parent: Widget, account: super::AccountRef) -> Widget {
    let w = gtk_button_new_with_label(cstring(StorageLabel::Title.label(catalogs())).as_ptr());
    gtk_button_set_image(
        w,
        gtk_image_new_from_icon_name(c"drive-harddisk-symbolic".as_ptr(), 1),
    );
    gtk_button_set_always_show_image(w, 1);
    accessible_name(w, &cstring(StorageLabel::Title.label(catalogs())));
    let data = boxed(Action {
        parent,
        account,
    });
    g_object_set_data_full(
        w,
        c"mail-storage-action".as_ptr(),
        data,
        Some(free::<Action>),
    );
    connect(w, c"clicked", open as *const (), data);
    w
}
