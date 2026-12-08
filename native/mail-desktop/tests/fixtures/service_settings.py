"""Exercise the packaged GTK controls on the test's private display and bus."""
from contextlib import contextmanager
import os
from pathlib import Path
import subprocess
import sys
import time

import gi
gi.require_version("Atspi", "2.0")
from gi.repository import Atspi, GLib

home = Path.home()
manager = home / "bin"
profile = home / "fixture 100%.db"
unit = Path(os.environ["XDG_CONFIG_HOME"]) / "systemd/user/app.smallthings.email.service"
toggle = "Run Email in the background"
if (not __debug__ or Path(os.environ["MAIL_SERVICE_TEST_HOME"]) != home
        or manager.joinpath("systemctl").resolve() != Path(__file__).with_name("test-systemctl").resolve()
        or Path(os.environ["XDG_CONFIG_HOME"]) != home / "config"):
    raise RuntimeError("Run through linux-service-settings.sh with a private service manager")


def find(pid, name):
    def walk(node):
        if node.get_name() == name and node.get_state_set().contains(Atspi.StateType.SHOWING):
            return node
        for i in range(node.get_child_count()):
            child = node.get_child_at_index(i)
            if child and (result := walk(child)):
                return result

    desktop = Atspi.get_desktop(0)
    for i in range(desktop.get_child_count()):
        app = desktop.get_child_at_index(i)
        if app and app.get_process_id() == pid:
            return walk(app)


def wait_for(observe, description):
    end = time.monotonic() + 5
    while time.monotonic() < end:
        while GLib.MainContext.default().iteration(False):
            pass
        if result := observe():
            return result
        time.sleep(.025)
    raise AssertionError(description)


def shown(pid, name):
    return wait_for(lambda: find(pid, name), f"Control not shown: {name!r}")


def press(pid, name):
    control = shown(pid, name)
    assert control.get_state_set().contains(Atspi.StateType.SENSITIVE), name
    assert control.do_action(0), name


@contextmanager
def settings():
    # Even if the double is missing, never fall through to the real systemctl.
    env = dict(os.environ, PATH=str(manager), MAIL_TEST_MANAGER=str(manager))
    with subprocess.Popen([sys.argv[1], "--profile", profile], env=env) as process:
        try:
            press(process.pid, "Settings")
            yield process.pid
        finally:
            process.terminate()
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                process.kill()


def status(pid, label, checked):
    shown(pid, label)
    states = shown(pid, toggle).get_state_set()
    assert states.contains(Atspi.StateType.CHECKED) == checked, label
    assert states.contains(Atspi.StateType.SENSITIVE), label


def commands():
    return [line.split()[0] for line in (manager / "commands").read_text().splitlines()]


def disabled():
    assert not any(p.exists() for p in (unit, manager / "enabled", manager / "running"))


def reopen_while_reading():
    before = commands()
    hold = manager / "hold-show"
    sampled = manager / "sampled-show"
    running = manager / "running"
    hold.touch()
    running.touch()
    try:
        with settings() as pid:
            wait_for(sampled.exists, "Manager did not sample the first visit")
            press(pid, "Settings")
            wait_for(lambda: find(pid, toggle) is None, "Settings did not close")
            running.unlink()
            press(pid, "Settings")
            shown(pid, toggle)
            hold.unlink()
            status(pid, "Off", False)
            assert commands() == before + ["show", "show"], "Reopening requires one fresh read"
    finally:
        hold.unlink(missing_ok=True)
        sampled.unlink(missing_ok=True)
        running.unlink(missing_ok=True)


Atspi.init()
try:
    with settings() as pid:
        status(pid, "Off", False)
        assert commands() == ["show"]
        disabled()
        (manager / "fail-start").touch()
        press(pid, toggle)
        status(pid, "Off\nCould not change the service.", False)
        disabled()
        assert "start" in commands() and not (manager / "fail-start").exists()

        before = commands()
        press(pid, "Retry")
        status(pid, "Off", False)
        assert commands() == before + ["show"], "Retry replayed the failed write"
        press(pid, toggle)
        status(pid, "Running", True)
        command = unit.read_text()
        assert r' --background --profile "' in command and r'fixture\x20100%%.db"' in command

    before = commands()
    with settings() as pid:
        status(pid, "Running", True)
        assert commands() == before + ["show"], "Relaunch changed registration"
        press(pid, toggle)
        status(pid, "Off", False)
        disabled()

    reopen_while_reading()
finally:
    Atspi.exit()
