"""Settings portal fixture for a private Linux D-Bus session."""
import sys
from gi.repository import Gio, GLib

NAME = "org.freedesktop.portal.Desktop"
PATH = "/org/freedesktop/portal/desktop"
INTERFACE = "org.freedesktop.portal.Settings"
GROUP = "org.freedesktop.appearance"
INFO = Gio.DBusNodeInfo.new_for_xml("""
<node><interface name="org.freedesktop.portal.Settings">
  <method name="ReadAll">
    <arg type="as" direction="in"/><arg type="a{sa{sv}}" direction="out"/>
  </method>
  <signal name="SettingChanged"><arg type="s"/><arg type="s"/><arg type="v"/></signal>
</interface></node>""")

loop = GLib.MainLoop()
bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
values = {
    "color-scheme": GLib.Variant("u", 1),
    "contrast": GLib.Variant("u", 1 if sys.argv[1] == "initial" else 0),
    "accent-color": GLib.Variant("(ddd)", (0.125, 0.25, 0.5) if sys.argv[1] == "initial" else (0, 1, 0)),
}

pending = []


def read(_bus, _sender, _path, _interface, method, parameters, invocation):
    assert method == "ReadAll" and GROUP in parameters.unpack()[0]
    if sys.argv[1] == "stall":
        pending.append(invocation)
        print("read pending", flush=True)
        return
    invocation.return_value(GLib.Variant("(a{sa{sv}})", ({GROUP: values},)))


def command(_source, _condition):
    entry = sys.stdin.readline().strip()
    if entry != "change":
        loop.quit()
        return False
    updates = [
        ("color-scheme", GLib.Variant("u", 2)),
        ("accent-color", GLib.Variant("(ddd)", (0.75, 0.5, 0.25))),
        ("contrast", GLib.Variant("u", 0)),
        ("contrast", GLib.Variant("u", 1)),
        ("contrast", GLib.Variant("u", 171)),
        ("contrast", GLib.Variant("s", "unavailable")),
    ]
    for key, value in updates:
        values[key] = value
        bus.emit_signal(None, PATH, INTERFACE, "SettingChanged", GLib.Variant("(ssv)", (GROUP, key, value)))
    return True


bus.register_object(PATH, INFO.interfaces[0], read)
reply = bus.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "RequestName",
                      GLib.Variant("(su)", (NAME, 4)), GLib.VariantType.new("(u)"), 0, 3000, None)
assert reply.unpack() == (1,)
GLib.io_add_watch(sys.stdin, GLib.PRIORITY_DEFAULT, GLib.IO_IN | GLib.IO_HUP, command)
print("ready", flush=True)
loop.run()
