import json
import sys
import threading
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import rgb_studio as rs  # noqa: E402


@pytest.fixture(autouse=True)
def tmp_settings(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))


def test_static_colour_and_brightness():
    s = {"effect": "static", "color": "#ff8000", "speed": 5, "brightness": 50}
    assert rs.frame_colors(s, 3, 0) == [(128, 64, 0)] * 3


def test_off_is_black():
    s = dict(rs.DEFAULT_SETTINGS, effect="off")
    assert rs.frame_colors(s, 4, 1.2) == [(0, 0, 0)] * 4


def test_wave_differs_along_the_strip_and_rainbow_does_not():
    wave = rs.frame_colors(dict(rs.DEFAULT_SETTINGS, effect="wave"), 10, 0)
    rainbow = rs.frame_colors(dict(rs.DEFAULT_SETTINGS, effect="rainbow"), 10, 0)
    assert len(set(wave)) > 5
    assert len(set(rainbow)) == 1


def test_breathing_changes_over_time():
    s = dict(rs.DEFAULT_SETTINGS, effect="breathing")
    values = {rs.frame_colors(s, 1, t / 10)[0] for t in range(30)}
    assert len(values) > 5


def test_bad_input_is_rejected():
    engine = rs.Engine(demo=True, host="", port=0)
    with pytest.raises(ValueError):
        engine.update_settings({"color": "not-a-colour"})
    with pytest.raises(ValueError):
        engine.update_settings({"effect": "explode"})
    engine.update_settings({"brightness": 500, "speed": -3})
    assert engine.settings["brightness"] == 100 and engine.settings["speed"] == 1


class FakeHandle:
    def __init__(self):
        self.sent = []


def fake_devices(handles):
    return [rs.Device(0, "Razer Keyboard", "keyboard", 5, handles[0]),
            rs.Device(1, "Logitech Mouse", "mouse", 2, handles[1])]


def test_openrgb_backend_gets_the_colours(monkeypatch):
    handles = [FakeHandle(), FakeHandle()]

    def fake_send(self, device, colors):
        device.handle.sent.append(list(colors))

    monkeypatch.setattr(rs.OpenRGBBackend, "connect", lambda self: fake_devices(handles))
    monkeypatch.setattr(rs.OpenRGBBackend, "send", fake_send)

    engine = rs.Engine(demo=False, host="127.0.0.1", port=6742)
    assert engine.connected and engine.status == rs.CONNECTED
    engine.update_settings({"effect": "static", "color": "#00ff00", "brightness": 100})
    engine.tick(0)
    assert handles[0].sent[-1] == [(0, 255, 0)] * 5
    assert handles[1].sent[-1] == [(0, 255, 0)] * 2

    # a static colour is not streamed 20 times a second...
    engine.tick(0.1)
    assert len(handles[0].sent) == 1
    # ...but it is repeated now and then, so devices that time out keep the colour
    engine.tick(0.1 + rs.Engine.KEEPALIVE_SECONDS)
    assert len(handles[0].sent) == 2

    # a switched-off device is left alone, and that is remembered
    engine.set_enabled(1, False)
    engine.update_settings({"color": "#ff0000"})
    engine.tick(5)
    assert handles[0].sent[-1] == [(255, 0, 0)] * 5
    assert handles[1].sent[-1] == [(0, 255, 0)] * 2
    again = rs.Engine(demo=False, host="127.0.0.1", port=6742)
    assert [d.enabled for d in again.devices] == [True, False]
    assert again.settings["color"] == "#ff0000"


class FakePC:
    """Stands in for the user's computer: where OpenRGB is and whether it runs."""

    def __init__(self, path=None, running=False):
        self.path, self.running, self.launches, self.stops = path, running, [], 0

    def engine(self):
        return rs.Engine(demo=False, host="127.0.0.1", port=1, finder=lambda saved: self.path,
                         launcher=self.launches.append, is_running=lambda: self.running, stopper=self.stop)

    def stop(self):
        self.stops += 1
        self.running = False


@pytest.fixture
def no_server(monkeypatch):
    def refuse(self):
        raise ConnectionRefusedError

    monkeypatch.setattr(rs.OpenRGBBackend, "connect", refuse)


def test_not_installed_keeps_the_preview(no_server):
    pc = FakePC()
    engine = pc.engine()
    engine.ensure_connected()
    assert engine.status == rs.NOT_INSTALLED
    assert engine.backend.name == "demo" and len(engine.devices) == 4
    assert pc.launches == []


def test_found_openrgb_is_started_once_by_itself(no_server, tmp_path):
    exe = tmp_path / "OpenRGB.exe"
    pc = FakePC(path=exe)
    engine = pc.engine()
    engine.ensure_connected()
    assert pc.launches == [exe] and engine.status == rs.STARTING
    engine.ensure_connected()  # still starting: no second launch
    assert pc.launches == [exe] and engine.status == rs.STARTING
    engine.launched_at -= rs.Engine.START_GRACE_SECONDS + 1  # it never came up (user said no)
    engine.ensure_connected()
    assert engine.status == rs.STOPPED and len(pc.launches) == 1
    engine.start_openrgb()  # the "start OpenRGB" button
    assert len(pc.launches) == 2
    assert json.loads(rs.settings_path().read_text())["openrgb_path"] == str(exe)


def test_running_without_server_can_be_restarted(no_server, tmp_path):
    pc = FakePC(path=tmp_path / "OpenRGB.exe", running=True)
    engine = pc.engine()
    engine.ensure_connected()
    assert engine.status == rs.NO_SERVER and pc.launches == []
    engine.start_openrgb(restart=True)
    assert pc.stops == 1 and len(pc.launches) == 1 and engine.status == rs.STARTING


def test_openrgb_without_devices(monkeypatch):
    monkeypatch.setattr(rs.OpenRGBBackend, "connect", lambda self: [])
    engine = FakePC().engine()
    engine.ensure_connected()
    assert engine.status == rs.NO_DEVICES and not engine.connected


def test_lost_connection_goes_back_to_searching(monkeypatch):
    handles = [FakeHandle(), FakeHandle()]
    monkeypatch.setattr(rs.OpenRGBBackend, "connect", lambda self: fake_devices(handles))

    def broken(self, device, colors):
        raise ConnectionResetError

    monkeypatch.setattr(rs.OpenRGBBackend, "send", broken)
    engine = FakePC().engine()
    assert engine.connected
    engine.tick(0)
    assert not engine.connected and engine.status == rs.SEARCHING


@pytest.fixture
def fake_home(tmp_path, monkeypatch):
    home = tmp_path / "home"
    (home / "Downloads").mkdir(parents=True)
    monkeypatch.setenv("HOME", str(home))
    monkeypatch.setenv("USERPROFILE", str(home))
    monkeypatch.setenv("LOCALAPPDATA", str(tmp_path / "local"))
    for var in ("ProgramFiles", "ProgramFiles(x86)", "ProgramW6432", "OneDrive"):
        monkeypatch.delenv(var, raising=False)
    monkeypatch.setattr("shutil.which", lambda name: None)
    return home


def test_finds_openrgb_extracted_in_downloads(fake_home):
    assert rs.find_openrgb() is None
    exe = fake_home / "Downloads" / "OpenRGB Windows 64-bit" / "OpenRGB.exe"
    exe.parent.mkdir()
    exe.write_bytes(b"MZ")
    assert rs.find_openrgb() == exe


def test_unpacks_openrgb_zip_from_downloads(fake_home, tmp_path):
    import zipfile

    with zipfile.ZipFile(fake_home / "Downloads" / "OpenRGB_0.9_Windows_64_b5f46e3.zip", "w") as z:
        z.writestr("OpenRGB Windows 64-bit/OpenRGB.exe", b"MZ")
        z.writestr("../evil.txt", b"x")
    found = rs.find_openrgb()
    assert found is not None and found.name == "OpenRGB.exe"
    assert str(found).startswith(str(tmp_path / "local"))
    assert not (tmp_path / "local" / "RGBStudio" / "evil.txt").exists()
    assert rs.find_openrgb() == found  # second time: no unpacking again


@pytest.fixture
def server():
    engine = rs.Engine(demo=True, host="", port=0)
    httpd = ThreadingHTTPServer(("127.0.0.1", 0), rs.make_handler(engine, 0))
    port = httpd.server_address[1]
    httpd.RequestHandlerClass = rs.make_handler(engine, port)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{port}", engine
    httpd.shutdown()


def call(url, body=None, headers=None):
    data = None if body is None else json.dumps(body).encode()
    h = {"Content-Type": "application/json"} if body is not None else {}
    h.update(headers or {})
    req = urllib.request.Request(url, data=data, headers=h)
    with urllib.request.urlopen(req) as r:
        return r.status, r.read()


def test_http_api(server):
    base, engine = server
    status, page = call(base + "/")
    assert status == 200 and "סטודיו" in page.decode()
    state = json.loads(call(base + "/api/settings", {"effect": "wave", "color": "#123456"})[1])
    assert state["settings"]["effect"] == "wave"
    engine.tick(0)
    frame = json.loads(call(base + "/api/frame")[1])
    assert len(frame["1"]) == 60


def test_http_refuses_foreign_host_and_non_json(server):
    base, _ = server
    with pytest.raises(urllib.error.HTTPError) as e:
        call(base + "/api/state", headers={"Host": "evil.example:80"})
    assert e.value.code == 403
    req = urllib.request.Request(base + "/api/settings", data=b"effect=off",
                                 headers={"Content-Type": "application/x-www-form-urlencoded"})
    with pytest.raises(urllib.error.HTTPError) as e:
        urllib.request.urlopen(req)
    assert e.value.code == 415


def test_install_button_downloads_then_starts(no_server, tmp_path):
    exe = tmp_path / "OpenRGB.exe"
    pc = FakePC()
    seen = []

    def downloader(progress):
        progress(50)
        seen.append(engine.status)
        pc.path = exe
        return exe

    engine = rs.Engine(demo=False, host="127.0.0.1", port=1, finder=lambda saved: pc.path,
                       launcher=pc.launches.append, is_running=lambda: False, stopper=pc.stop, downloader=downloader)
    engine.ensure_connected()
    assert engine.status == rs.NOT_INSTALLED
    engine.install_openrgb()
    assert seen == [rs.DOWNLOADING] and engine.progress == 50
    assert pc.launches == [exe] and engine.status == rs.STARTING


def test_failed_download_says_so(no_server):
    def downloader(progress):
        raise OSError("no internet")

    engine = rs.Engine(demo=False, host="127.0.0.1", port=1, finder=lambda saved: None,
                       launcher=lambda p: None, is_running=lambda: False, stopper=lambda: None, downloader=downloader)
    engine.install_openrgb()
    assert engine.status == rs.NOT_INSTALLED and engine.detail == "download_failed"


def test_download_failure_message_survives_the_retry_loop(no_server):
    def downloader(progress):
        raise OSError("no internet")

    engine = rs.Engine(demo=False, host="127.0.0.1", port=1, finder=lambda saved: None,
                       launcher=lambda p: None, is_running=lambda: False, stopper=lambda: None, downloader=downloader)
    engine.install_openrgb()
    engine.ensure_connected()
    engine.ensure_connected()
    assert engine.status == rs.NOT_INSTALLED and engine.detail == "download_failed"


def test_knows_when_openrgb_runs_without_admin(no_server, tmp_path):
    exe = tmp_path / "OpenRGB.exe"
    engine = rs.Engine(demo=False, host="127.0.0.1", port=1, finder=lambda saved: exe,
                       launcher=lambda p: False, is_running=lambda: False, stopper=lambda: None)
    engine.ensure_connected()
    assert engine.status == rs.STARTING and engine.state()["admin"] is False


def test_report_lists_devices_and_status(monkeypatch):
    handles = [FakeHandle(), FakeHandle()]

    def devices(self):
        devs = fake_devices(handles)
        devs[1].extra = {"type": "MOUSE", "vendor": "Logitech", "modes": ["Direct", "Static"], "zones": ["Logo (1)"]}
        return devs

    monkeypatch.setattr(rs.OpenRGBBackend, "connect", devices)
    monkeypatch.setattr(rs, "system_report", lambda: ["usb devices (vid:pid):", "  046d:c08b  Mouse/G502"])
    engine = FakePC().engine()
    text = engine.report()
    assert "status: connected" in text and "Logitech Mouse" in text and "'Static'" in text and "046d:c08b" in text
