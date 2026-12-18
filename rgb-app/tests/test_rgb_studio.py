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


def test_openrgb_backend_gets_the_colours(monkeypatch):
    handles = [FakeHandle(), FakeHandle()]

    def fake_connect(self):
        return [rs.Device(0, "Razer Keyboard", "keyboard", 5, handles[0]),
                rs.Device(1, "Logitech Mouse", "mouse", 2, handles[1])]

    def fake_send(self, device, colors):
        device.handle.sent.append(list(colors))

    monkeypatch.setattr(rs.OpenRGBBackend, "connect", fake_connect)
    monkeypatch.setattr(rs.OpenRGBBackend, "send", fake_send)

    engine = rs.Engine(demo=False, host="127.0.0.1", port=6742)
    assert engine.backend.name == "openrgb" and engine.error == ""
    engine.update_settings({"effect": "static", "color": "#00ff00", "brightness": 100})
    engine.tick(0)
    assert handles[0].sent[-1] == [(0, 255, 0)] * 5
    assert handles[1].sent[-1] == [(0, 255, 0)] * 2

    # a static colour is sent once, not 30 times a second
    engine.tick(0.1)
    assert len(handles[0].sent) == 1

    # a switched-off device is left alone, and that is remembered
    engine.set_enabled(1, False)
    engine.update_settings({"color": "#ff0000"})
    engine.tick(0.2)
    assert handles[0].sent[-1] == [(255, 0, 0)] * 5
    assert handles[1].sent[-1] == [(0, 255, 0)] * 2
    again = rs.Engine(demo=False, host="127.0.0.1", port=6742)
    assert [d.enabled for d in again.devices] == [True, False]
    assert again.settings["color"] == "#ff0000"


def test_falls_back_to_demo_when_openrgb_is_missing(monkeypatch):
    def refuse(self):
        raise ConnectionRefusedError

    monkeypatch.setattr(rs.OpenRGBBackend, "connect", refuse)
    engine = rs.Engine(demo=False, host="127.0.0.1", port=1)
    assert engine.backend.name == "demo"
    assert "OpenRGB" in engine.error
    assert len(engine.devices) == 4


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
