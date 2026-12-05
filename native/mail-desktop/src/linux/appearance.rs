//! Bind shared Mail material to GTK. Portal and desktop theme changes wake
//! the main context on demand; native high contrast takes precedence.
use crate::linux_platform::portal::{Appearance, Watcher};
mod grain;
mod palette;
use super::gtk::{g_object_get, g_signal_connect_data, g_unix_fd_add_full, gtk_settings_get_default, gtk_widget_get_style_context, Widget};
use super::g_source_remove;
use std::ffi::{c_char, c_int, c_uint, c_ulong, c_void, CStr, CString};
use std::io;
use std::marker::PhantomData;
use std::os::fd::AsRawFd;
use std::os::unix::net::UnixDatagram;
use std::ptr;
use std::rc::Rc;
use std::sync::{Arc, Mutex};

type Object = *mut c_void;
const PREFER_DARK: &std::ffi::CStr = c"gtk-application-prefer-dark-theme";

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_css_provider_get_named(name: *const c_char, variant: *const c_char) -> Object;
    fn gtk_style_context_lookup_color(ctx: Object, name: *const c_char, color: *mut [f64;4]) -> c_int;
    fn gtk_css_provider_new() -> Object;
    fn gtk_css_provider_load_from_data(provider: Object, css: *const c_char, len: isize, error: *mut Object) -> c_int;
    fn gtk_style_context_add_provider_for_screen(screen: Object, provider: Object, priority: c_uint);
    fn gtk_style_context_remove_provider_for_screen(screen: Object, provider: Object);
    fn gtk_settings_reset_property(settings: Object, property: *const c_char);
}
#[link(name = "libgdk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" { fn gdk_screen_get_default() -> Object; }
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_ref(obj: Object) -> Object;
    fn g_signal_handler_disconnect(instance: Object, id: c_ulong);
    fn g_object_unref(obj: Object);
    fn g_object_set(obj: Object, first_property: *const c_char, ...);
}
#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_free(ptr: Object);
}

#[derive(Default)]
struct Pending { latest: Option<Appearance>, dirty: bool }
struct Events { wake: UnixDatagram, slot: Mutex<Pending> }
impl Events {
    fn queue(&self, change: Option<Appearance>) {
        let mut slot = self.slot.lock().unwrap_or_else(|p| p.into_inner());
        if change.is_some() {slot.latest = change;}
        if std::mem::replace(&mut slot.dirty, true) { return; }
        drop(slot);
        loop {
            match self.wake.send(&[1]) {
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                _ => break,
            }
        }
    }
}
unsafe extern "C" fn theme_changed(_: Object, _: Object, data: Object) {
    // Disconnected before Receiver releases its Arc.
    unsafe { &*data.cast::<Events>() }.queue(None);
}

#[derive(Clone, Copy, Default, PartialEq)]
enum Style {
    #[default]
    Unset,
    NativeContrast,
    PortalContrast(bool),
    Material { dark: bool, accent: Option<[f64;3]> },
}
fn high_contrast(name: &str) -> bool {
    let key = name.to_ascii_lowercase();
    key.contains("highcontrast") || key.contains("high-contrast") || key.contains("high_contrast")
}

struct Receiver {
    input: UnixDatagram,
    events: Arc<Events>,
    handlers: [c_ulong; 2],
    screen: Object,
    context: Object,
    provider: Object,
    contrast_provider: Object,
    settings: Object,
    portal: Appearance,
    dark_override: Option<bool>,
    style: Style,
    forced_theme: String,
    grain: std::cell::OnceCell<Option<grain::Grain>>,
}
impl Receiver {
    fn named_color(&self, name: &CStr) -> Option<[f64;3]> {
        let mut rgba = [0.;4];
        let found = unsafe {gtk_style_context_lookup_color(self.context,name.as_ptr(),&mut rgba)} != 0;
        (found && rgba[3] > 0.5).then_some([rgba[0],rgba[1],rgba[2]])
    }
    fn apply(&mut self) {
        // Setters only queue later refreshes; the signal never reborrows self.
        unsafe {
            let mut name: *mut c_char = ptr::null_mut();
            let mut prefer_dark: c_int = 0;
            g_object_get(self.settings, c"gtk-theme-name".as_ptr(), &mut name, PREFER_DARK.as_ptr(), &mut prefer_dark, ptr::null::<c_char>());
            let theme = if name.is_null() { "" } else { CStr::from_ptr(name).to_str().unwrap_or("") };
            let native_high = high_contrast(theme) || high_contrast(&self.forced_theme);
            let named_dark = theme.to_ascii_lowercase().contains("dark") || theme.eq_ignore_ascii_case("HighContrastInverse")
                || self.forced_theme.to_ascii_lowercase().contains("dark");
            g_free(name.cast());
            // Consult the actual desktop palette, not the outgoing contrast
            // provider, when normal appearance is restored.
            if (native_high || self.portal.contrast != Some(1)) && !self.contrast_provider.is_null() {
                gtk_style_context_remove_provider_for_screen(self.screen,self.contrast_provider);
                self.contrast_provider = ptr::null_mut();
            }
            let requested = match self.portal.color_scheme { Some(1) => Some(true), Some(2) => Some(false), _ => None };
            let override_dark = if native_high { None } else { requested };
            if override_dark != self.dark_override {
                match override_dark {
                    Some(dark) => g_object_set(self.settings, PREFER_DARK.as_ptr(), i32::from(dark), ptr::null::<c_char>()),
                    None => gtk_settings_reset_property(self.settings, PREFER_DARK.as_ptr()),
                }
                self.dark_override = override_dark;
            }
            let dark = requested.unwrap_or_else(|| named_dark || prefer_dark != 0 ||
                self.named_color(c"theme_bg_color").is_some_and(|[r,g,b]| 0.2126*r + 0.7152*g + 0.0722*b < 0.5));
            let current = if native_high { Style::NativeContrast } else if self.portal.contrast == Some(1) { Style::PortalContrast(dark) }
                else { Style::Material {dark,accent:self.portal.accent_color.or_else(|| self.named_color(c"accent_bg_color"))
                                                                                .or_else(|| self.named_color(c"theme_selected_bg_color"))} };
            if current == self.style { return; }
            if !self.contrast_provider.is_null() {
                gtk_style_context_remove_provider_for_screen(self.screen,self.contrast_provider);
                self.contrast_provider = ptr::null_mut();
            }
            let css = match current {
                Style::PortalContrast(dark) => {
                    let name = if dark { c"HighContrastInverse" } else { c"HighContrast" };
                    let provider = gtk_css_provider_get_named(name.as_ptr(),ptr::null());
                    if !provider.is_null() {
                        gtk_style_context_add_provider_for_screen(self.screen,provider,599);
                        self.contrast_provider = provider;
                    }
                    palette::STRUCTURE.to_owned()
                }
                Style::Material {dark,accent} => {
                    let tile = self.grain.get_or_init(grain::Grain::new).as_ref().map(grain::Grain::css_url);
                    palette::stylesheet(dark,accent,tile.as_deref())
                }
                // Typography and navigation geometry do not override accessible
                // system colors, focus treatment, or any native state indicator.
                Style::NativeContrast => palette::STRUCTURE.to_owned(),
                Style::Unset => String::new(),
            };
            let css = CString::new(css).expect("generated style contains no NUL");
            gtk_css_provider_load_from_data(self.provider,css.as_ptr(),-1,ptr::null_mut());
            self.style = current;
        }
    }
}
impl Drop for Receiver {
    fn drop(&mut self) {
        unsafe {
            for id in self.handlers { if id != 0 { g_signal_handler_disconnect(self.settings,id); } }
            if !self.contrast_provider.is_null() {
                gtk_style_context_remove_provider_for_screen(self.screen,self.contrast_provider);
            }
            gtk_style_context_remove_provider_for_screen(self.screen,self.provider);
            g_object_unref(self.provider);
            g_object_unref(self.context);
            if self.dark_override.is_some() { gtk_settings_reset_property(self.settings,PREFER_DARK.as_ptr()); }
        }
    }
}

unsafe extern "C" fn ready(_: c_int, _: c_uint, data: Object) -> c_int {
    let receiver = unsafe { &mut *data.cast::<Receiver>() };
    if receiver.input.recv(&mut [0]).is_ok() {
        let pending = std::mem::take(&mut *receiver.events.slot.lock().unwrap_or_else(|p| p.into_inner()));
        if let Some(next) = pending.latest { receiver.portal = next; }
        receiver.apply();
    }
    1 // G_SOURCE_CONTINUE
}
unsafe extern "C" fn destroy(data: Object) { unsafe { drop(Box::from_raw(data.cast::<Receiver>())) } }

pub(super) struct ThemeBinding {
    watch: Option<Watcher>,
    source_id: c_uint,
    _main_thread: PhantomData<Rc<()>>,
}
impl ThemeBinding {
    /// Root is a live GtkWindow and this binding stays on its GTK thread.
    pub(super) unsafe fn start(root: Widget) -> io::Result<Self> {
        let (input,wake) = UnixDatagram::pair()?;
        input.set_nonblocking(true)?;
        wake.set_nonblocking(true)?;
        let events = Arc::new(Events {wake,slot:Mutex::default()});
        let source_id = unsafe {
            let screen = gdk_screen_get_default();
            let settings = gtk_settings_get_default();
            if screen.is_null() || settings.is_null() || root.is_null() {
                return Err(io::Error::other("GTK display is unavailable"));
            }
            let provider = gtk_css_provider_new();
            gtk_style_context_add_provider_for_screen(screen,provider,600); // GTK application priority
            let context = g_object_ref(gtk_widget_get_style_context(root));
            let fd = input.as_raw_fd();
            let mut receiver = Box::new(Receiver {
                input,events:events.clone(),handlers:[0;2],screen,context,settings,provider,
                contrast_provider:ptr::null_mut(),dark_override:None,portal:Appearance::default(),
                style:Style::Unset,forced_theme:std::env::var("GTK_THEME").unwrap_or_default(),grain:Default::default(),
            });
            let cb = std::mem::transmute::<unsafe extern "C" fn(Object,Object,Object),unsafe extern "C" fn()>(theme_changed);
            for (id,name) in receiver.handlers.iter_mut().zip([c"notify::gtk-theme-name",c"notify::gtk-application-prefer-dark-theme"]) {
                *id = g_signal_connect_data(settings,name.as_ptr(),cb,Arc::as_ptr(&events).cast_mut().cast(),None,0);
            }
            receiver.apply();
            g_unix_fd_add_full(0,fd,1,ready,Box::into_raw(receiver).cast(),Some(destroy))
        };
        let watch = Watcher::start(move |next| events.queue(Some(next)));
        Ok(Self { source_id,watch:Some(watch),_main_thread:PhantomData })
    }
}
impl Drop for ThemeBinding {
    fn drop(&mut self) {
        drop(self.watch.take());
        unsafe { g_source_remove(self.source_id); }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn honors_accessibility_themes_without_a_portal() {
        for theme in ["HighContrast","HighContrastInverse","HighContrast:dark","high-contrast"] {
            assert!(super::high_contrast(theme));
        }
        assert!(!super::high_contrast("Adwaita-dark"));
    }
}
