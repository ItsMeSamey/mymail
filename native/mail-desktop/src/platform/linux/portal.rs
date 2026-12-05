//! System appearance from the freedesktop Settings portal. Each watcher owns a
//! private GLib dispatch context. GIO delivers its signals on that thread.
use std::ffi::{c_char, c_int, c_void, CStr};
use std::ptr::null_mut;
use std::sync::Arc;
use std::thread::{self, JoinHandle};

type Ptr = *mut c_void;
type Signal =
    unsafe extern "C" fn(Ptr, *const c_char, *const c_char, *const c_char, *const c_char, Ptr, Ptr);

#[link(name = "libgio-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_cancellable_new() -> Ptr;
    fn g_cancellable_cancel(cancel: Ptr);
    fn g_cancellable_is_cancelled(cancel: Ptr) -> c_int;
    fn g_bus_get_sync(bus: c_int, cancel: Ptr, error: Ptr) -> Ptr;
    fn g_dbus_connection_call_sync(
        bus: Ptr,
        service: *const c_char,
        path: *const c_char,
        interface: *const c_char,
        method: *const c_char,
        args: Ptr,
        reply_type: Ptr,
        flags: c_int,
        timeout: c_int,
        cancel: Ptr,
        error: Ptr,
    ) -> Ptr;
    fn g_dbus_connection_signal_subscribe(
        bus: Ptr,
        sender: *const c_char,
        interface: *const c_char,
        member: *const c_char,
        path: *const c_char,
        arg0: *const c_char,
        flags: c_int,
        callback: Signal,
        data: Ptr,
        destroy: Option<unsafe extern "C" fn(Ptr)>,
    ) -> u32;
    fn g_dbus_connection_signal_unsubscribe(bus: Ptr, id: u32);
}
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_unref(object: Ptr);
}
#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_main_context_new() -> Ptr;
    fn g_main_context_push_thread_default(context: Ptr);
    fn g_main_context_pop_thread_default(context: Ptr);
    fn g_main_context_wakeup(context: Ptr);
    fn g_main_context_iteration(context: Ptr, block: c_int) -> c_int;
    fn g_main_context_unref(context: Ptr);
    fn g_variant_new_strv(values: *const *const c_char, len: isize) -> Ptr;
    fn g_variant_new_tuple(values: *const Ptr, len: usize) -> Ptr;
    fn g_variant_get_child_value(value: Ptr, index: usize) -> Ptr;
    fn g_variant_get_type_string(value: Ptr) -> *const c_char;
    fn g_variant_lookup_value(value: Ptr, key: *const c_char, expected: Ptr) -> Ptr;
    fn g_variant_get_uint32(value: Ptr) -> u32;
    fn g_variant_get_double(value: Ptr) -> f64;
    fn g_variant_get_variant(value: Ptr) -> Ptr;
    fn g_variant_get_string(value: Ptr, len: *mut usize) -> *const c_char;
    fn g_variant_unref(value: Ptr);
}

const SERVICE: &CStr = c"org.freedesktop.portal.Desktop";
const PATH: &CStr = c"/org/freedesktop/portal/desktop";
const SETTINGS: &CStr = c"org.freedesktop.portal.Settings";
const APPEARANCE: &CStr = c"org.freedesktop.appearance";
const KEYS: [&CStr; 3] = [c"color-scheme", c"accent-color", c"contrast"];

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Appearance {
    pub color_scheme: Option<u32>,
    pub accent_color: Option<[f64; 3]>,
    /// None if unavailable, 1 for high contrast, 0 for no preference.
    pub contrast: Option<u32>,
}

// Owns one full reference. Child and lookup APIs return full references.
struct Variant(Ptr);
impl Drop for Variant {
    fn drop(&mut self) {
        unsafe { g_variant_unref(self.0) }
    }
}
impl Variant {
    fn has(value: Ptr, ty: &CStr) -> bool {
        !value.is_null() && unsafe { CStr::from_ptr(g_variant_get_type_string(value)) == ty }
    }
    fn child(&self, index: usize) -> Self {
        Self(unsafe { g_variant_get_child_value(self.0, index) })
    }
    fn lookup(&self, key: &CStr) -> Option<Self> {
        let value = unsafe { g_variant_lookup_value(self.0, key.as_ptr(), null_mut()) };
        (!value.is_null()).then(|| Self(value))
    }
}
impl Appearance {
    fn set(&mut self, key: &CStr, value: &Variant) {
        if key == c"color-scheme" && Variant::has(value.0, c"u") {
            let scheme = unsafe { g_variant_get_uint32(value.0) };
            self.color_scheme = (scheme <= 2).then_some(scheme);
        } else if key == c"accent-color" && Variant::has(value.0, c"(ddd)") {
            let rgb = std::array::from_fn(|i| unsafe { g_variant_get_double(value.child(i).0) });
            self.accent_color = rgb.iter().all(|v| (0.0..=1.0).contains(v)).then_some(rgb);
        } else if key == c"contrast" {
            self.contrast = Variant::has(value.0, c"u")
                .then(|| u32::from(unsafe { g_variant_get_uint32(value.0) } == 1));
        }
    }
}

struct State {
    theme: Appearance,
    callback: Box<dyn Fn(Appearance) + Send>,
    cancel: Ptr,
    delivered: bool,
}
impl State {
    fn publish(&mut self, appearance: Appearance) {
        if unsafe { g_cancellable_is_cancelled(self.cancel) } == 0
            && (!self.delivered || appearance != self.theme)
        {
            self.delivered = true;
            self.theme = appearance;
            (self.callback)(appearance);
        }
    }

    fn read(&mut self, bus: Ptr, destination: &CStr) {
        let mut appearance = Appearance::default();
        unsafe {
            let names = g_variant_new_strv(&APPEARANCE.as_ptr(), 1);
            let args = g_variant_new_tuple(&names, 1);
            let reply = g_dbus_connection_call_sync(
                bus, destination.as_ptr(), PATH.as_ptr(), SETTINGS.as_ptr(),
                c"ReadAll".as_ptr(), args, null_mut(), 0, 2000, self.cancel, null_mut(),
            );
            if !reply.is_null() {
                let reply = Variant(reply);
                if Variant::has(reply.0, c"(a{sa{sv}})") {
                    if let Some(settings) = reply.child(0).lookup(APPEARANCE) {
                        for key in KEYS {
                            if let Some(value) = settings.lookup(key) {
                                appearance.set(key, &value);
                            }
                        }
                    }
                }
            }
        }
        self.publish(appearance);
    }
}

unsafe extern "C" fn owner_changed(
    bus: Ptr, _: *const c_char, _: *const c_char, _: *const c_char, _: *const c_char,
    args: Ptr, data: Ptr,
) {
    if !Variant::has(args, c"(sss)") {
        return;
    }
    unsafe {
        let state = &mut *data.cast::<State>();
        let owner = Variant(g_variant_get_child_value(args, 2));
        let destination = CStr::from_ptr(g_variant_get_string(owner.0, null_mut()));
        if destination.is_empty() {
            state.publish(Appearance::default());
        } else {
            // An owner replacement need not emit SettingChanged for its initial values.
            state.read(bus, destination);
        }
    }
}
unsafe extern "C" fn changed(
    _: Ptr,
    _: *const c_char,
    _: *const c_char,
    _: *const c_char,
    _: *const c_char,
    args: Ptr,
    data: Ptr,
) {
    if !Variant::has(args, c"(ssv)") {
        return;
    }
    // Signal arguments belong to GIO. Take full references to their children.
    unsafe {
        let namespace = Variant(g_variant_get_child_value(args, 0));
        if CStr::from_ptr(g_variant_get_string(namespace.0, null_mut())) != APPEARANCE {
            return;
        }
        let key = Variant(g_variant_get_child_value(args, 1));
        let boxed = Variant(g_variant_get_child_value(args, 2));
        let value = Variant(g_variant_get_variant(boxed.0));
        let state = &mut *data.cast::<State>();
        let mut appearance = state.theme;
        appearance.set(
            CStr::from_ptr(g_variant_get_string(key.0, null_mut())),
            &value,
        );
        state.publish(appearance);
    }
}

struct Control {
    cancel: Ptr,
    context: Ptr,
}
// Both underlying GLib objects support cancellation/wakeup across threads.
// Only the worker dispatches the context.
unsafe impl Send for Control {}
unsafe impl Sync for Control {}
impl Drop for Control {
    fn drop(&mut self) {
        unsafe {
            g_object_unref(self.cancel);
            g_main_context_unref(self.context);
        }
    }
}

pub struct Watcher {
    control: Arc<Control>,
    thread: Option<JoinHandle<()>>,
}
impl Watcher {
    pub fn start(callback: impl Fn(Appearance) + Send + 'static) -> Self {
        let control = Arc::new(Control {
            cancel: unsafe { g_cancellable_new() },
            context: unsafe { g_main_context_new() },
        });
        let worker = control.clone();
        let thread = thread::spawn(move || unsafe {
            g_main_context_push_thread_default(worker.context);
            let bus = g_bus_get_sync(2, worker.cancel, null_mut()); // G_BUS_TYPE_SESSION
            let mut state = State {
                theme: Appearance::default(),
                callback: Box::new(callback),
                cancel: worker.cancel,
                delivered: false,
            };
            if bus.is_null() {
                if g_cancellable_is_cancelled(worker.cancel) == 0 {
                    (state.callback)(state.theme);
                }
            } else {
                let subscription = g_dbus_connection_signal_subscribe(
                    bus,
                    SERVICE.as_ptr(),
                    SETTINGS.as_ptr(),
                    c"SettingChanged".as_ptr(),
                    PATH.as_ptr(),
                    APPEARANCE.as_ptr(),
                    0,
                    changed,
                    (&mut state as *mut State).cast(),
                    None,
                );
                let dbus = c"org.freedesktop.DBus";
                let ownership = g_dbus_connection_signal_subscribe(
                    bus, dbus.as_ptr(), dbus.as_ptr(), c"NameOwnerChanged".as_ptr(),
                    c"/org/freedesktop/DBus".as_ptr(), SERVICE.as_ptr(), 0,
                    owner_changed, (&mut state as *mut State).cast(), None,
                );
                state.read(bus, SERVICE);
                while g_cancellable_is_cancelled(worker.cancel) == 0 {
                    g_main_context_iteration(worker.context, 1);
                }
                // Unsubscribing on the registering thread guarantees no later signal callback.
                g_dbus_connection_signal_unsubscribe(bus, ownership);
                g_dbus_connection_signal_unsubscribe(bus, subscription);
                g_object_unref(bus);
                while g_main_context_iteration(worker.context, 0) != 0 {}
            }
            g_main_context_pop_thread_default(worker.context);
        });
        Self {
            control,
            thread: Some(thread),
        }
    }
}
impl Drop for Watcher {
    fn drop(&mut self) {
        unsafe {
            g_cancellable_cancel(self.control.cancel);
            g_main_context_wakeup(self.control.context);
        }
        if let Some(handle) = self.thread.take() {
            if handle.thread().id() != thread::current().id() {
                let _ = handle.join();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    unsafe extern "C" {
        fn g_variant_parse(
            ty: Ptr,
            text: *const c_char,
            limit: *const c_char,
            end: Ptr,
            error: Ptr,
        ) -> Ptr;
    }

    fn parse(text: &CStr) -> Variant {
        let value = unsafe {
            g_variant_parse(
                null_mut(),
                text.as_ptr(),
                std::ptr::null(),
                null_mut(),
                null_mut(),
            )
        };
        assert!(!value.is_null());
        Variant(value)
    }

    #[test]
    fn portal_dictionary_unwraps_typed_preferences() {
        let reply = parse(c"({'org.freedesktop.appearance': {'color-scheme': <uint32 2>, 'accent-color': <(0.25, 0.5, 1.0)>, 'contrast': <uint32 1>}},)");
        assert!(Variant::has(reply.0, c"(a{sa{sv}})"));
        let settings = reply.child(0).lookup(APPEARANCE).unwrap();
        let mut theme = Appearance::default();
        for key in KEYS {
            theme.set(key, &settings.lookup(key).unwrap());
        }
        assert_eq!(theme.color_scheme, Some(2));
        assert_eq!(theme.accent_color, Some([0.25, 0.5, 1.0]));
        theme.set(c"accent-color", &parse(c"(-1.0, -1.0, -1.0)"));
        assert_eq!(theme.accent_color, None);
        assert_eq!(theme.contrast, Some(1));
        theme.set(c"contrast", &parse(c"uint32 3"));
        assert_eq!(theme.contrast, Some(0));
        theme.set(c"contrast", &parse(c"'unavailable'"));
        assert_eq!(theme.contrast, None);
    }
}
