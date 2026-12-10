//! Settings portal fixture for the private Linux D-Bus session.
use std::{ffi::{c_char, c_int, c_uint, c_void, CStr}, io::{self, Write}, ptr::{null, null_mut}};
type Ptr = *mut c_void;
type Method = unsafe extern "C" fn(Ptr, *const c_char, *const c_char, *const c_char, *const c_char, Ptr, Ptr, Ptr);
const NAME: &CStr = c"org.freedesktop.portal.Desktop";
const PATH: &CStr = c"/org/freedesktop/portal/desktop";
const IFACE: &CStr = c"org.freedesktop.portal.Settings";
const GROUP: &CStr = c"org.freedesktop.appearance";
const XML: &CStr = c"
<node><interface name='org.freedesktop.portal.Settings'>
  <method name='ReadAll'><arg type='as' direction='in'/><arg type='a{sa{sv}}' direction='out'/></method>
  <signal name='SettingChanged'><arg type='s'/><arg type='s'/><arg type='v'/></signal>
</interface></node>";
#[repr(C)]
struct VTable {
    method: Option<Method>,
    get: Ptr,
    set: Ptr,
    padding: [Ptr; 8],
}
#[repr(C)]
struct Error { domain: c_uint, code: c_int, message: *const c_char }

#[link(name = "gio-2.0")]
extern "C" {
    fn g_bus_get_sync(kind: c_int, cancel: Ptr, error: *mut *mut Error) -> Ptr;
    fn g_dbus_node_info_new_for_xml(xml: *const c_char, error: *mut *mut Error) -> Ptr;
    fn g_dbus_node_info_lookup_interface(node: Ptr, name: *const c_char) -> Ptr;
    fn g_dbus_node_info_unref(node: Ptr);
    fn g_dbus_connection_register_object(bus: Ptr, path: *const c_char, iface: Ptr, table: *const VTable, data: Ptr, free: Option<extern "C" fn(Ptr)>, error: *mut *mut Error) -> c_uint;
    fn g_dbus_connection_unregister_object(bus: Ptr, id: c_uint) -> c_int;
    fn g_dbus_connection_call_sync(bus: Ptr, destination: *const c_char, path: *const c_char, iface: *const c_char, method: *const c_char, args: Ptr, result_type: *const c_char, flags: c_int, timeout: c_int, cancel: Ptr, error: *mut *mut Error) -> Ptr;
    fn g_dbus_connection_emit_signal(bus: Ptr, destination: *const c_char, path: *const c_char, iface: *const c_char, signal: *const c_char, args: Ptr, error: *mut *mut Error) -> c_int;
    fn g_dbus_method_invocation_return_value(inv: Ptr, result: Ptr);
    fn g_dbus_method_invocation_return_dbus_error(inv: Ptr, name: *const c_char, message: *const c_char);
}
#[link(name = "gobject-2.0")]
extern "C" { fn g_object_unref(object: Ptr); }
#[link(name = "glib-2.0")]
extern "C" {
    fn g_error_free(error: *mut Error);
    fn g_main_loop_new(context: Ptr, running: c_int) -> Ptr;
    fn g_main_loop_run(main_loop: Ptr);
    fn g_main_loop_quit(main_loop: Ptr);
    fn g_main_loop_unref(main_loop: Ptr);
    fn g_unix_fd_add(fd: c_int, conditions: c_int, callback: unsafe extern "C" fn(c_int, c_int, Ptr) -> c_int, data: Ptr) -> c_uint;
    fn g_source_remove(id: c_uint) -> c_int;
    fn g_variant_new_uint32(value: c_uint) -> Ptr;
    fn g_variant_new_double(value: f64) -> Ptr;
    fn g_variant_new_string(value: *const c_char) -> Ptr;
    fn g_variant_new_variant(value: Ptr) -> Ptr;
    fn g_variant_new_dict_entry(key: Ptr, value: Ptr) -> Ptr;
    fn g_variant_new_array(ty: *const c_void, entries: *const Ptr, count: usize) -> Ptr;
    fn g_variant_new_tuple(fields: *const Ptr, count: usize) -> Ptr;
    fn g_variant_get_child_value(value: Ptr, index: usize) -> Ptr;
    fn g_variant_n_children(value: Ptr) -> usize;
    fn g_variant_get_string(value: Ptr, len: *mut usize) -> *const c_char;
    fn g_variant_get_uint32(value: Ptr) -> c_uint;
    fn g_variant_unref(value: Ptr);
}

#[derive(Clone, Copy)]
enum Value { UInt(u32), Rgb([f64; 3]), Text(&'static CStr) }

impl Value {
    unsafe fn variant(self) -> Ptr {
        match self {
            Self::UInt(value) => g_variant_new_uint32(value),
            Self::Rgb(rgb) => tuple(rgb.map(|channel| g_variant_new_double(channel))),
            Self::Text(value) => string(value),
        }
    }
}

const KEYS: [&CStr; 3] = [c"color-scheme", c"contrast", c"accent-color"];
struct Service {
    bus: Ptr,
    main_loop: Ptr,
    values: [Value; 3],
    stall: bool,
    pending: Vec<Ptr>,
    input: Vec<u8>,
    error: Option<String>,
}

unsafe fn string(value: &CStr) -> Ptr { g_variant_new_string(value.as_ptr()) }
unsafe fn tuple<const N: usize>(fields: [Ptr; N]) -> Ptr { g_variant_new_tuple(fields.as_ptr(), N) }
unsafe fn array<const N: usize>(entries: [Ptr; N]) -> Ptr { g_variant_new_array(null(), entries.as_ptr(), N) }

unsafe fn read_error(error: *mut Error, context: &str) -> String {
    if error.is_null() { return context.to_owned(); }
    let detail = CStr::from_ptr((*error).message).to_string_lossy();
    let message = format!("{context}: {detail}");
    g_error_free(error);
    message
}

fn event(text: &str) -> io::Result<()> {
    let mut out = io::stdout().lock();
    writeln!(out, "{text}")?;
    out.flush()
}

unsafe extern "C" fn read(
    _bus: Ptr, _sender: *const c_char, _path: *const c_char, _iface: *const c_char,
    method: *const c_char, params: Ptr, invocation: Ptr, data: Ptr,
) {
    let state = &mut *data.cast::<Service>();
    let groups = g_variant_get_child_value(params, 0);
    let valid_group = (0..g_variant_n_children(groups)).any(|index| {
        let value = g_variant_get_child_value(groups, index);
        let matches = CStr::from_ptr(g_variant_get_string(value, null_mut())) == GROUP;
        g_variant_unref(value);
        matches
    });
    g_variant_unref(groups);
    if CStr::from_ptr(method) != c"ReadAll" || !valid_group {
        g_dbus_method_invocation_return_dbus_error(invocation,
            c"org.freedesktop.DBus.Error.InvalidArgs".as_ptr(), c"Expected appearance group".as_ptr());
        return;
    }
    if state.stall {
        // The method callback transfers the invocation reference to the service.
        state.pending.push(invocation);
        if let Err(error) = event("read pending") {
            state.error = Some(error.to_string());
            g_main_loop_quit(state.main_loop);
        }
        return;
    }
    let entries: [Ptr; 3] = std::array::from_fn(|index| {
        g_variant_new_dict_entry(string(KEYS[index]), g_variant_new_variant(state.values[index].variant()))
    });
    let group = g_variant_new_dict_entry(string(GROUP), array(entries));
    g_dbus_method_invocation_return_value(invocation, tuple([array([group])]));
}

impl Service {
    unsafe fn command(&mut self, line: &[u8]) -> Result<bool, String> {
        if !std::str::from_utf8(line).is_ok_and(|line| line.trim() == "change") {
            return Ok(false);
        }
        for (index, value) in [
            (0, Value::UInt(2)),
            (2, Value::Rgb([0.75, 0.5, 0.25])),
            (1, Value::UInt(0)),
            (1, Value::UInt(1)),
            (1, Value::UInt(171)),
            (1, Value::Text(c"unavailable")),
        ] {
            self.values[index] = value;
            let args = tuple([string(GROUP), string(KEYS[index]), g_variant_new_variant(value.variant())]);
            let mut error = null_mut();
            if g_dbus_connection_emit_signal(self.bus, null(), PATH.as_ptr(), IFACE.as_ptr(),
                c"SettingChanged".as_ptr(), args, &mut error) == 0 {
                return Err(read_error(error, "emit SettingChanged"));
            }
        }
        Ok(true)
    }

    unsafe fn read_commands(&mut self, fd: c_int) -> Result<bool, String> {
        let mut bytes = [0u8; 4096];
        let count = loop {
            let count = libc::read(fd, bytes.as_mut_ptr().cast(), bytes.len());
            if count >= 0 { break count as usize; }
            let error = io::Error::last_os_error();
            if error.kind() != io::ErrorKind::Interrupted { return Err(error.to_string()); }
        };
        let mut input = std::mem::take(&mut self.input);
        input.extend_from_slice(&bytes[..count]);
        for line in input.split_inclusive(|&byte| byte == b'\n') {
            if count != 0 && !line.ends_with(b"\n") {
                self.input.extend_from_slice(line);
            } else if !self.command(line)? {
                return Ok(false);
            }
        }
        Ok(count != 0)
    }
}

unsafe extern "C" fn stdin_ready(fd: c_int, _conditions: c_int, data: Ptr) -> c_int {
    let state = &mut *data.cast::<Service>();
    match state.read_commands(fd) {
        Ok(true) => return 1,
        Ok(false) => {}
        Err(error) => state.error = Some(error),
    }
    g_main_loop_quit(state.main_loop);
    // Teardown removes the source after leaving the loop.
    1
}

pub fn run(mode: &str) -> crate::Result<()> {
    if std::env::var_os("MAIL_TEST_PRIVATE_PORTAL_BUS").as_deref() != Some(std::ffi::OsStr::new("1"))
        || !std::env::var_os("DBUS_SESSION_BUS_ADDRESS").is_some_and(|address| !address.is_empty())
    {
        return Err("portal fixture requires MAIL_TEST_PRIVATE_PORTAL_BUS=1 and a private D-Bus session address".into());
    }
    let (initial, stall) = match mode {
        "initial" => (true, false),
        "replacement" => (false, false),
        "stall" => (false, true),
        _ => return Err(format!("unknown portal fixture mode: {mode}").into()),
    };
    unsafe {
        let mut error = null_mut();
        let bus = g_bus_get_sync(2, null_mut(), &mut error); // G_BUS_TYPE_SESSION
        if bus.is_null() { return Err(read_error(error, "connect to private session bus").into()); }
        let result = serve(bus, initial, stall);
        g_object_unref(bus);
        Ok(result?)
    }
}

unsafe fn serve(bus: Ptr, initial: bool, stall: bool) -> Result<(), String> {
    let mut error = null_mut();
    let node = g_dbus_node_info_new_for_xml(XML.as_ptr(), &mut error);
    if node.is_null() { return Err(read_error(error, "parse Settings portal introspection")); }
    let main_loop = g_main_loop_new(null_mut(), 0);
    let state = Box::into_raw(Box::new(Service {
        bus, main_loop, stall,
        values: [
            Value::UInt(1),
            Value::UInt(u32::from(initial)),
            Value::Rgb(if initial { [0.125, 0.25, 0.5] } else { [0.0, 1.0, 0.0] }),
        ],
        pending: Vec::new(),
        input: Vec::new(),
        error: None,
    }));
    let table = VTable {
        method: Some(read),
        get: null_mut(),
        set: null_mut(),
        padding: [null_mut(); 8],
    };
    // Both callbacks run on this main context, while state and the vtable live.
    let data = state.cast();
    let registration = g_dbus_connection_register_object(
        bus, PATH.as_ptr(), g_dbus_node_info_lookup_interface(node, IFACE.as_ptr()),
        &table, data, None, &mut error,
    );
    let result = if registration == 0 {
        Err(read_error(error, "register Settings portal"))
    } else {
        let result = request_name(bus).and_then(|()| {
            let watch = g_unix_fd_add(libc::STDIN_FILENO, 1 | 16, stdin_ready, data); // IN | HUP
            let result = event("ready").map_err(|error| error.to_string()).and_then(|()| {
                g_main_loop_run(main_loop);
                (*state).error.take().map_or(Ok(()), Err)
            });
            g_source_remove(watch);
            result
        });
        g_dbus_connection_unregister_object(bus, registration);
        result
    };
    let state = Box::from_raw(state);
    for pending in state.pending {
        g_object_unref(pending);
    }
    g_main_loop_unref(main_loop);
    g_dbus_node_info_unref(node);
    result
}

unsafe fn request_name(bus: Ptr) -> Result<(), String> {
    let mut error = null_mut();
    let reply = g_dbus_connection_call_sync(
        bus, c"org.freedesktop.DBus".as_ptr(), c"/org/freedesktop/DBus".as_ptr(),
        c"org.freedesktop.DBus".as_ptr(), c"RequestName".as_ptr(),
        tuple([string(NAME), g_variant_new_uint32(4)]),
        c"(u)".as_ptr(), 0, 3000, null_mut(), &mut error,
    );
    if reply.is_null() { return Err(read_error(error, "request Settings portal name")); }
    let code = g_variant_get_child_value(reply, 0);
    let code_value = g_variant_get_uint32(code);
    g_variant_unref(code);
    g_variant_unref(reply);
    if code_value == 1 { Ok(()) } else { Err(format!("Settings portal name was not granted: {code_value}")) }
}
