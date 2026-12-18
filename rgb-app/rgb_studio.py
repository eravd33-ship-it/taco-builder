"""RGB Studio - one window that colours the PC, keyboard, mouse and LED strips together.

It talks to OpenRGB (free, https://openrgb.org), which knows how to drive almost every
RGB brand. Start OpenRGB, turn on its SDK server, then run this app.
Without OpenRGB the app opens in demo mode, so you can still try the colours on screen.

    python rgb_studio.py            # opens the window in your browser
    python rgb_studio.py --demo     # demo mode, no OpenRGB needed
"""
from __future__ import annotations

import argparse
import colorsys
import json
import math
import os
import sys
import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

APP_NAME = "RGB Studio"
EFFECTS = ("static", "breathing", "rainbow", "wave", "strobe", "off")
DEFAULT_SETTINGS = {"effect": "static", "color": "#00e5ff", "speed": 5, "brightness": 100}


def resource_dir() -> Path:
    # PyInstaller unpacks bundled files into sys._MEIPASS
    return Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))


def settings_path() -> Path:
    base = os.environ.get("APPDATA") or os.path.join(Path.home(), ".config")
    return Path(base) / "RGBStudio" / "settings.json"


# ---------------------------------------------------------------- colours

def hex_to_rgb(value: str) -> tuple[int, int, int]:
    value = value.strip().lstrip("#")
    if len(value) == 3:
        value = "".join(c * 2 for c in value)
    if len(value) != 6 or any(c not in "0123456789abcdefABCDEF" for c in value):
        raise ValueError(f"bad colour: {value!r}")
    return int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16)


def rgb_to_hex(rgb: tuple[int, int, int]) -> str:
    return "#%02x%02x%02x" % rgb


def scale(rgb: tuple[int, int, int], k: float) -> tuple[int, int, int]:
    k = max(0.0, min(1.0, k))
    return tuple(int(round(c * k)) for c in rgb)  # type: ignore[return-value]


def hue(h: float) -> tuple[int, int, int]:
    r, g, b = colorsys.hsv_to_rgb(h % 1.0, 1.0, 1.0)
    return int(r * 255), int(g * 255), int(b * 255)


def frame_colors(settings: dict, n: int, t: float) -> list[tuple[int, int, int]]:
    """Colours for the n LEDs of one device at time t (seconds)."""
    effect = settings["effect"]
    base = hex_to_rgb(settings["color"])
    speed = float(settings["speed"])  # 1..10
    bright = float(settings["brightness"]) / 100.0
    rate = 0.05 + speed * 0.06  # cycles per second
    n = max(1, n)

    if effect == "off":
        return [(0, 0, 0)] * n
    if effect == "static":
        return [scale(base, bright)] * n
    if effect == "breathing":
        k = 0.08 + 0.92 * (0.5 + 0.5 * math.sin(2 * math.pi * rate * t))
        return [scale(base, k * bright)] * n
    if effect == "strobe":
        on = (t * rate * 4) % 1.0 < 0.5
        return [scale(base, bright if on else 0)] * n
    if effect == "rainbow":
        return [scale(hue(t * rate * 0.5), bright)] * n
    if effect == "wave":
        return [scale(hue(t * rate * 0.5 + i / n), bright) for i in range(n)]
    raise ValueError(f"unknown effect: {effect}")


def is_animated(settings: dict) -> bool:
    return settings["effect"] in ("breathing", "strobe", "rainbow", "wave")


# ---------------------------------------------------------------- devices

KIND_BY_TYPE = {
    "KEYBOARD": "keyboard", "KEYPAD": "keyboard",
    "MOUSE": "mouse", "MOUSEMAT": "mouse",
    "LEDSTRIP": "led", "LIGHT": "led",
    "MOTHERBOARD": "pc", "DRAM": "pc", "GPU": "pc", "COOLER": "pc", "CASE": "pc", "STORAGE": "pc",
}


class Device:
    def __init__(self, ident: int, name: str, kind: str, leds: int, handle=None):
        self.id = ident
        self.name = name
        self.kind = kind
        self.leds = max(1, leds)
        self.enabled = True
        self.handle = handle
        self.colors: list[tuple[int, int, int]] = [(0, 0, 0)] * self.leds

    def info(self) -> dict:
        return {"id": self.id, "name": self.name, "kind": self.kind, "leds": self.leds, "enabled": self.enabled}


class DemoBackend:
    name = "demo"

    def connect(self) -> list[Device]:
        return [
            Device(0, "מחשב (הדגמה)", "pc", 24),
            Device(1, "מקלדת (הדגמה)", "keyboard", 60),
            Device(2, "עכבר (הדגמה)", "mouse", 6),
            Device(3, "פס לד (הדגמה)", "led", 40),
        ]

    def send(self, device: Device, colors) -> None:
        pass

    def close(self) -> None:
        pass


class OpenRGBBackend:
    name = "openrgb"

    def __init__(self, host: str = "127.0.0.1", port: int = 6742):
        self.host, self.port = host, port
        self.client = None

    def connect(self) -> list[Device]:
        from openrgb import OpenRGBClient  # imported here so demo mode needs nothing extra

        self.client = OpenRGBClient(self.host, self.port, name=APP_NAME)
        devices = []
        for i, d in enumerate(self.client.devices):
            if not d.leds:  # nothing to light
                continue
            try:
                d.set_custom_mode()  # "direct" mode, so we can change colours fast
            except Exception:
                pass
            kind = KIND_BY_TYPE.get(getattr(d.type, "name", ""), "other")
            devices.append(Device(i, d.name, kind, len(d.leds), handle=d))
        return devices

    def send(self, device: Device, colors) -> None:
        from openrgb.utils import RGBColor

        device.handle.set_colors([RGBColor(*c) for c in colors], fast=True)

    def close(self) -> None:
        if self.client is not None:
            try:
                self.client.disconnect()
            except Exception:
                pass
            self.client = None


# ---------------------------------------------------------------- engine

class Engine:
    FPS = 30

    def __init__(self, demo: bool, host: str, port: int):
        self.lock = threading.RLock()
        self.demo_only = demo
        self.host, self.port = host, port
        self.backend = DemoBackend()
        self.devices: list[Device] = []
        self.error = ""
        self.settings = dict(DEFAULT_SETTINGS)
        self.disabled_names: set[str] = set()
        self._load()
        self._dirty = True
        self._stop = threading.Event()
        self.connect()

    # -- persistence
    def _load(self) -> None:
        try:
            data = json.loads(settings_path().read_text(encoding="utf-8"))
            self.update_settings(data.get("settings", {}), save=False)
            self.disabled_names = set(data.get("disabled", []))
        except Exception:
            pass

    def _save(self) -> None:
        try:
            p = settings_path()
            p.parent.mkdir(parents=True, exist_ok=True)
            disabled = sorted({d.name for d in self.devices if not d.enabled} | (self.disabled_names - {d.name for d in self.devices}))
            p.write_text(json.dumps({"settings": self.settings, "disabled": disabled}, ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

    # -- connection
    def connect(self) -> None:
        with self.lock:
            self.backend.close()
            self.error = ""
            if not self.demo_only:
                backend = OpenRGBBackend(self.host, self.port)
                try:
                    self.devices = backend.connect()
                    self.backend = backend
                    if not self.devices:
                        self.error = "OpenRGB מחובר, אבל לא מצא ציוד. פתח את OpenRGB ובדוק שהוא רואה את המקלדת והעכבר."
                except Exception as exc:  # OpenRGB not running / SDK server off
                    backend.close()
                    self.error = f"לא הצלחתי להתחבר ל-OpenRGB ({exc.__class__.__name__}). עברתי למצב הדגמה."
                    self.backend = DemoBackend()
                    self.devices = self.backend.connect()
            else:
                self.backend = DemoBackend()
                self.devices = self.backend.connect()
            for d in self.devices:
                d.enabled = d.name not in self.disabled_names
            self._dirty = True

    # -- changes from the window
    def update_settings(self, data: dict, save: bool = True) -> None:
        with self.lock:
            new = dict(self.settings)
            if "effect" in data:
                if data["effect"] not in EFFECTS:
                    raise ValueError("unknown effect")
                new["effect"] = data["effect"]
            if "color" in data:
                new["color"] = rgb_to_hex(hex_to_rgb(str(data["color"])))
            if "speed" in data:
                new["speed"] = max(1, min(10, int(data["speed"])))
            if "brightness" in data:
                new["brightness"] = max(0, min(100, int(data["brightness"])))
            self.settings = new
            self._dirty = True
            if save:
                self._save()

    def set_enabled(self, ident: int, enabled: bool) -> None:
        with self.lock:
            for d in self.devices:
                if d.id == ident:
                    d.enabled = bool(enabled)
                    if enabled:
                        self.disabled_names.discard(d.name)
                    else:
                        self.disabled_names.add(d.name)
            self._dirty = True
            self._save()

    # -- what the window shows
    def state(self) -> dict:
        with self.lock:
            return {
                "backend": self.backend.name,
                "error": self.error,
                "settings": self.settings,
                "devices": [d.info() for d in self.devices],
            }

    def frame(self) -> dict:
        with self.lock:
            return {str(d.id): [rgb_to_hex(c) for c in d.colors] if d.enabled else None for d in self.devices}

    # -- the loop that paints the LEDs
    def tick(self, t: float) -> None:
        with self.lock:
            if not (self._dirty or is_animated(self.settings)):
                return
            self._dirty = False
            for d in self.devices:
                if not d.enabled:
                    continue
                colors = frame_colors(self.settings, d.leds, t)
                d.colors = colors
                try:
                    self.backend.send(d, colors)
                except Exception as exc:
                    self.error = f"הקשר עם OpenRGB נותק ({exc.__class__.__name__}). לחץ 'התחבר מחדש'."

    def run(self) -> None:
        start = time.monotonic()
        while not self._stop.is_set():
            self.tick(time.monotonic() - start)
            self._stop.wait(1 / self.FPS)

    def stop(self) -> None:
        self._stop.set()
        with self.lock:
            self.backend.close()


# ---------------------------------------------------------------- web window

def make_handler(engine: Engine, port: int):
    ui_file = resource_dir() / "ui" / "index.html"
    allowed_hosts = {f"127.0.0.1:{port}", f"localhost:{port}"}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):  # keep the console quiet
            pass

        def _send(self, code: int, body: bytes, ctype: str) -> None:
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _json(self, data, code: int = 200) -> None:
            self._send(code, json.dumps(data, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

        def _host_ok(self) -> bool:
            # blocks other web pages from reaching the app through a fake domain name
            if self.headers.get("Host", "") in allowed_hosts:
                return True
            self._json({"error": "forbidden"}, 403)
            return False

        def do_GET(self):
            if not self._host_ok():
                return
            if self.path in ("/", "/index.html"):
                self._send(200, ui_file.read_bytes(), "text/html; charset=utf-8")
            elif self.path == "/api/state":
                self._json(engine.state())
            elif self.path == "/api/frame":
                self._json(engine.frame())
            else:
                self._json({"error": "not found"}, 404)

        def do_POST(self):
            if not self._host_ok():
                return
            # only the app's own page may change the lights
            if self.headers.get("Content-Type", "").split(";")[0] != "application/json":
                return self._json({"error": "json only"}, 415)
            try:
                length = int(self.headers.get("Content-Length", "0"))
                data = json.loads(self.rfile.read(length) or b"{}")
                if self.path == "/api/settings":
                    engine.update_settings(data)
                elif self.path == "/api/device":
                    engine.set_enabled(int(data["id"]), bool(data["enabled"]))
                elif self.path == "/api/connect":
                    engine.connect()
                else:
                    return self._json({"error": "not found"}, 404)
            except (ValueError, KeyError, TypeError) as exc:
                return self._json({"error": str(exc)}, 400)
            self._json(engine.state())

    return Handler


def main(argv=None) -> None:
    ap = argparse.ArgumentParser(description=APP_NAME)
    ap.add_argument("--demo", action="store_true", help="demo mode, no OpenRGB needed")
    ap.add_argument("--openrgb-host", default="127.0.0.1")
    ap.add_argument("--openrgb-port", type=int, default=6742)
    ap.add_argument("--port", type=int, default=6789, help="port of the app's window")
    ap.add_argument("--no-browser", action="store_true")
    args = ap.parse_args(argv)

    # Windows consoles often can't print Hebrew in their default code page
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass

    engine = Engine(args.demo, args.openrgb_host, args.openrgb_port)
    threading.Thread(target=engine.run, daemon=True).start()

    server = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(engine, args.port))
    url = f"http://127.0.0.1:{args.port}/"
    print(f"{APP_NAME} פועל: {url}")
    print("מצב:", "OpenRGB" if engine.backend.name == "openrgb" else "הדגמה (OpenRGB לא מחובר)")
    print("לסגירה: סגור את החלון הזה או לחץ Ctrl+C")
    if not args.no_browser:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        engine.stop()
        server.server_close()


if __name__ == "__main__":
    main()
