"""RGB Studio - one window that colours the PC, keyboard, mouse and LED strips together.

It talks to OpenRGB (free, https://openrgb.org), which knows how to drive almost every
RGB brand. The app finds OpenRGB by itself (installed, or just downloaded as a zip),
starts it with its SDK server on, and keeps retrying until the devices are connected.
Until then the window shows a preview, so you can already pick colours.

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
VERSION = "1.4"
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
        self.extra: dict = {}  # what OpenRGB tells about it, for the support report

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
            dev = Device(i, d.name, kind, len(d.leds), handle=d)
            try:
                dev.extra = {
                    "type": getattr(d.type, "name", "?"),
                    "vendor": d.metadata.vendor, "description": d.metadata.description,
                    "location": d.metadata.location,
                    "modes": [m.name for m in d.modes],
                    "zones": [f"{z.name} ({len(z.leds)})" for z in d.zones],
                }
            except Exception:
                pass
            devices.append(dev)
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


# ---------------------------------------------------------------- finding and starting OpenRGB

OPENRGB_EXE = "openrgb.exe"
SKIP_DIRS = {"node_modules", "$recycle.bin", "windows", "appdata", "system volume information"}


def app_dir() -> Path:
    # the folder RGB-Studio.exe (or this script) sits in
    return Path(sys.executable).parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent


def unpack_dir() -> Path:
    base = os.environ.get("LOCALAPPDATA") or os.environ.get("APPDATA") or os.path.join(Path.home(), ".local", "share")
    return Path(base) / "RGBStudio" / "OpenRGB"


def user_dirs() -> list[Path]:
    home = Path.home()
    names = ("Downloads", "Desktop", "Documents")
    dirs = [home / n for n in names]
    for onedrive in (os.environ.get("OneDrive"), home / "OneDrive"):
        if onedrive:
            dirs += [Path(onedrive) / n for n in names]
    return dirs


def walk_limited(root: Path, depth: int):
    """Files under root, at most `depth` folders down, skipping big system folders."""
    stack = [(Path(root), 0)]
    while stack:
        folder, level = stack.pop()
        try:
            entries = list(os.scandir(folder))
        except OSError:
            continue
        for e in entries:
            try:
                if e.is_file():
                    yield Path(e.path)
                elif (e.is_dir(follow_symlinks=False) and level < depth
                      and not e.name.startswith(".") and e.name.lower() not in SKIP_DIRS):
                    stack.append((Path(e.path), level + 1))
            except OSError:
                continue


def unpack_downloaded_zip() -> Path | None:
    """If OpenRGB was only downloaded as a zip, unpack it for the user."""
    zips = [f for d in user_dirs() for f in walk_limited(d, 1)
            if f.suffix.lower() == ".zip" and "openrgb" in f.name.lower()]
    if not zips:
        return None
    newest = max(zips, key=lambda f: f.stat().st_mtime)
    target = unpack_dir() / newest.stem
    if not any(f.name.lower() == OPENRGB_EXE for f in walk_limited(target, 3)):
        import zipfile

        log(f"unpacking {newest} to {target}")
        try:
            with zipfile.ZipFile(newest) as z:
                z.extractall(target)  # zipfile drops '..' and absolute paths
        except (OSError, zipfile.BadZipFile) as exc:
            log(f"unpack failed: {exc!r}")
            return None
    return next((f for f in walk_limited(target, 3) if f.name.lower() == OPENRGB_EXE), None)


def find_openrgb(saved: str | None = None) -> Path | None:
    """Where OpenRGB is on this computer, or None."""
    if saved and Path(saved).is_file():
        return Path(saved)
    fixed = []
    for var in ("ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"):
        if os.environ.get(var):
            fixed.append(Path(os.environ[var]) / "OpenRGB" / "OpenRGB.exe")
    if os.environ.get("LOCALAPPDATA"):
        fixed.append(Path(os.environ["LOCALAPPDATA"]) / "Programs" / "OpenRGB" / "OpenRGB.exe")
    for f in fixed:
        if f.is_file():
            return f
    for root, depth in [(unpack_dir(), 3), (app_dir(), 2)] + [(d, 3) for d in user_dirs()]:
        for f in walk_limited(root, depth):
            if f.name.lower() == OPENRGB_EXE:
                return f
    if os.name != "nt":
        import shutil

        found = shutil.which("openrgb")
        if found:
            return Path(found)
    return unpack_downloaded_zip()


OPENRGB_RELEASES_API = "https://codeberg.org/api/v1/repos/OpenRGB/OpenRGB/releases/latest"  # official releases


def download_openrgb(progress=lambda pct: None) -> Path:
    """Download the official OpenRGB for Windows, unpack it, and return OpenRGB.exe."""
    import urllib.request
    import zipfile

    headers = {"User-Agent": APP_NAME}
    with urllib.request.urlopen(urllib.request.Request(OPENRGB_RELEASES_API, headers=headers), timeout=30) as r:
        release = json.load(r)
    assets = [a for a in release.get("assets", [])
              if a["name"].lower().endswith(".zip") and "windows_64" in a["name"].lower()]
    if not assets:
        raise RuntimeError("no Windows 64-bit zip in the latest OpenRGB release")
    asset = assets[0]
    folder = unpack_dir()
    folder.mkdir(parents=True, exist_ok=True)
    zip_path = folder / asset["name"]
    log(f"downloading {asset['browser_download_url']}")
    with urllib.request.urlopen(urllib.request.Request(asset["browser_download_url"], headers=headers), timeout=60) as r, \
            zip_path.open("wb") as out:
        total = int(r.headers.get("Content-Length") or asset.get("size") or 0)
        done = 0
        while chunk := r.read(256 * 1024):
            out.write(chunk)
            done += len(chunk)
            if total:
                progress(min(99, done * 100 // total))
    target = folder / zip_path.stem
    with zipfile.ZipFile(zip_path) as z:
        z.extractall(target)
    zip_path.unlink(missing_ok=True)
    exe = next((f for f in walk_limited(target, 3) if f.name.lower() == OPENRGB_EXE), None)
    if exe is None:
        raise RuntimeError("OpenRGB.exe not found in the download")
    progress(100)
    return exe


def _no_window() -> dict:
    return {"creationflags": 0x08000000} if os.name == "nt" else {}  # CREATE_NO_WINDOW


def openrgb_running() -> bool:
    import subprocess

    try:
        if os.name == "nt":
            out = subprocess.run(["tasklist", "/FI", "IMAGENAME eq OpenRGB.exe", "/NH"],
                                 capture_output=True, text=True, timeout=5, **_no_window()).stdout
            return "openrgb.exe" in out.lower()
        return subprocess.run(["pgrep", "-ix", "openrgb"], capture_output=True, timeout=5).returncode == 0
    except Exception:
        return False


def stop_openrgb() -> None:
    import subprocess

    try:
        if os.name == "nt":
            subprocess.run(["taskkill", "/IM", "OpenRGB.exe", "/F"], capture_output=True, timeout=10, **_no_window())
        else:
            subprocess.run(["pkill", "-ix", "openrgb"], capture_output=True, timeout=10)
    except Exception:
        pass


def launch_openrgb(path: Path) -> bool:
    """Start OpenRGB minimised, with its SDK server on, as administrator if the user allows.

    Returns True when it runs as administrator (needed for motherboard and RAM lights)."""
    import subprocess

    args = ["--startminimized", "--server"]
    log(f"starting {path} {' '.join(args)}")
    if os.name == "nt":
        import ctypes

        # "runas" shows the Windows "allow changes?" prompt; admin rights let OpenRGB reach RAM and motherboard lights
        rc = ctypes.windll.shell32.ShellExecuteW(None, "runas", str(path), " ".join(args), str(path.parent), 7)
        if rc > 32:
            return True
        log(f"admin start refused ({rc}), starting normally")
        # started through a hidden cmd, so OpenRGB writes its log into that hidden window and not into ours
        subprocess.Popen(["cmd", "/c", "start", "", "/min", str(path), *args], cwd=str(path.parent),
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         creationflags=0x08000000)  # CREATE_NO_WINDOW
        return False
    subprocess.Popen([str(path), *args], cwd=str(path.parent), start_new_session=True,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return True


def log(message: str) -> None:
    try:
        p = settings_path().with_name("rgb-studio.log")
        p.parent.mkdir(parents=True, exist_ok=True)
        if p.exists() and p.stat().st_size > 200_000:
            p.unlink()
        with p.open("a", encoding="utf-8") as fh:
            fh.write(time.strftime("%Y-%m-%d %H:%M:%S ") + message + "\n")
    except Exception:
        pass


# ---------------------------------------------------------------- support report

RGB_APPS = {  # other RGB programs that grab the devices before OpenRGB can
    "razer synapse": ("razer synapse", "razerappengine", "rzsdkservice"),
    "logitech g hub": ("lghub",),
    "corsair icue": ("icue",),
    "steelseries gg": ("steelseriesgg", "steelseriesengine"),
    "armoury crate": ("armourycrate", "armoury crate", "asus_framework", "lightingservice"),
    "msi center / mystic light": ("msi.centralserver", "mystiklight", "msi center"),
    "gigabyte rgb fusion": ("rgbfusion", "gcc"),
    "nzxt cam": ("nzxt cam",),
    "hyperx ngenuity": ("ngenuity",),
    "signalrgb": ("signalrgb",),
    "redragon / generic keyboard driver": ("redragon", "oemdrv"),
}


def _powershell_json(script: str):
    import subprocess

    out = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command",
                          script + " | ConvertTo-Json -Depth 3 -Compress"],
                         capture_output=True, text=True, timeout=40, **_no_window()).stdout.strip()
    if not out:
        return []
    data = json.loads(out)
    return data if isinstance(data, list) else [data]


def system_report() -> list[str]:
    """What is plugged in, found from Windows itself (so it works even when OpenRGB sees nothing)."""
    import re
    import subprocess

    lines: list[str] = []
    if os.name != "nt":
        return ["(not Windows)"]
    try:
        for b in _powershell_json("Get-CimInstance Win32_BaseBoard | Select-Object Manufacturer,Product"):
            lines.append(f"motherboard: {b.get('Manufacturer')} {b.get('Product')}")
        ram = _powershell_json("Get-CimInstance Win32_PhysicalMemory | Select-Object Manufacturer,PartNumber")
        lines.append("ram: " + ", ".join(f"{r.get('Manufacturer')} {str(r.get('PartNumber') or '').strip()}" for r in ram))
    except Exception as exc:
        lines.append(f"board/ram: failed {exc!r}")
    try:
        drivers = _powershell_json("Get-CimInstance Win32_SystemDriver | Where-Object { $_.Name -match 'pawn' } | Select-Object Name,State")
        lines.append("pawnio: " + (", ".join(f"{d.get('Name')}={d.get('State')}" for d in drivers) or "NOT INSTALLED"))
    except Exception as exc:
        lines.append(f"pawnio: check failed {exc!r}")
    try:
        devs = _powershell_json("Get-PnpDevice -PresentOnly | Where-Object { $_.InstanceId -match 'VID_[0-9A-F]{4}&PID_[0-9A-F]{4}' -and "
                                "$_.Class -in @('Keyboard','Mouse','HIDClass','USB') } | Select-Object FriendlyName,Class,InstanceId")
        seen: dict[str, set] = {}
        for d in devs:
            m = re.search(r"VID_([0-9A-F]{4})&PID_([0-9A-F]{4})", str(d.get("InstanceId", "")), re.I)
            if not m:
                continue
            key = f"{m.group(1)}:{m.group(2)}".lower()
            seen.setdefault(key, set()).add(f"{d.get('Class')}/{d.get('FriendlyName')}")
        lines.append("usb devices (vid:pid):")
        for key in sorted(seen):
            lines.append(f"  {key}  " + "; ".join(sorted(seen[key]))[:200])
    except Exception as exc:
        lines.append(f"usb: failed {exc!r}")
    try:
        procs = subprocess.run(["tasklist", "/FO", "CSV", "/NH"], capture_output=True, text=True, timeout=10,
                               **_no_window()).stdout.lower()
        running = [app for app, needles in RGB_APPS.items() if any(n in procs for n in needles)]
        lines.append("other rgb programs running: " + (", ".join(running) or "none"))
    except Exception as exc:
        lines.append(f"processes: failed {exc!r}")
    return lines


# ---------------------------------------------------------------- engine

# status codes the window explains in Hebrew
CONNECTED, NO_DEVICES, STARTING, NO_SERVER, STOPPED, NOT_INSTALLED, DOWNLOADING, SEARCHING, DEMO = (
    "connected", "no_devices", "starting", "no_server", "stopped", "not_installed", "downloading", "searching", "demo")


class Engine:
    FPS = 20
    KEEPALIVE_SECONDS = 1.5  # some mice and keyboards fall back to their own colours unless reminded
    RETRY_SECONDS = 3
    START_GRACE_SECONDS = 40  # OpenRGB needs a while to find every device

    def __init__(self, demo: bool, host: str, port: int,
                 finder=find_openrgb, launcher=launch_openrgb, is_running=openrgb_running, stopper=stop_openrgb,
                 downloader=download_openrgb):
        self.lock = threading.RLock()
        self.demo_only = demo
        self.host, self.port = host, port
        self.finder, self.launcher, self.is_running, self.stopper = finder, launcher, is_running, stopper
        self.downloader = downloader
        self.progress = 0
        self.admin = True  # False once we know OpenRGB runs without administrator rights
        self.backend = DemoBackend()
        self.devices: list[Device] = self.backend.connect()
        self.status = DEMO if demo else SEARCHING
        self.detail = ""
        self.openrgb_path = ""
        self.launched_at: float | None = None
        self.auto_launched = False
        self.settings = dict(DEFAULT_SETTINGS)
        self.disabled_names: set[str] = set()
        self._load()
        self._dirty = True
        self._last_send = -1e9
        self._stop = threading.Event()
        self._wake = threading.Event()
        if not demo:
            self.connect()

    # -- persistence
    def _load(self) -> None:
        try:
            data = json.loads(settings_path().read_text(encoding="utf-8"))
            self.update_settings(data.get("settings", {}), save=False)
            self.disabled_names = set(data.get("disabled", []))
            self.openrgb_path = data.get("openrgb_path", "")
        except Exception:
            pass

    def _save(self) -> None:
        try:
            p = settings_path()
            p.parent.mkdir(parents=True, exist_ok=True)
            names = {d.name for d in self.devices}
            disabled = sorted({d.name for d in self.devices if not d.enabled} | (self.disabled_names - names))
            p.write_text(json.dumps({"settings": self.settings, "disabled": disabled, "openrgb_path": self.openrgb_path},
                                    ensure_ascii=False, indent=2), encoding="utf-8")
        except Exception:
            pass

    @property
    def connected(self) -> bool:
        return self.backend.name == "openrgb"

    # -- connection
    def _use(self, backend, devices) -> None:
        with self.lock:
            if backend is not self.backend:
                self.backend.close()
            self.backend = backend
            self.devices = devices
            for d in self.devices:
                d.enabled = d.name not in self.disabled_names
            self._dirty = True

    def connect(self) -> bool:
        """One attempt to reach OpenRGB's SDK server. True when real devices are connected."""
        if self.demo_only:
            return False
        backend = OpenRGBBackend(self.host, self.port)
        try:
            devices = backend.connect()
        except Exception as exc:  # OpenRGB not running, or its SDK server is off
            backend.close()
            if self.connected:
                log(f"lost OpenRGB: {exc!r}")
                demo = DemoBackend()
                self._use(demo, demo.connect())
            return False
        if devices:
            self._use(backend, devices)
            self.status, self.detail = CONNECTED, ""
            log(f"connected, {len(devices)} devices: {', '.join(d.name for d in devices)}")
            return True
        # OpenRGB answers but has found nothing (yet): keep the demo preview and ask again later
        backend.close()
        self.status, self.detail = NO_DEVICES, ""
        return False

    def ensure_connected(self, auto_launch: bool = True) -> None:
        """Called every few seconds until the real devices are connected."""
        if self.demo_only or self.connected or self.status == DOWNLOADING:
            return
        if self.connect():
            return
        if self.status == NO_DEVICES:
            return
        if self.launched_at and time.monotonic() - self.launched_at < self.START_GRACE_SECONDS:
            self.status = STARTING
            return
        if self.is_running():
            self.status = NO_SERVER
            return
        path = self.finder(self.openrgb_path)
        if path is None:
            self.status = NOT_INSTALLED
            return
        if str(path) != self.openrgb_path:
            self.openrgb_path = str(path)
            self._save()
        if auto_launch and not self.auto_launched:
            self.auto_launched = True
            self.start_openrgb()
        else:
            self.status = STOPPED  # found, but not running: the window offers a start button

    def start_openrgb(self, restart: bool = False) -> None:
        """Start (or restart) OpenRGB with its SDK server on. Used automatically once, then by the button."""
        if self.demo_only:
            return
        if restart and self.is_running():
            self.stopper()
            time.sleep(1.5)
        path = self.finder(self.openrgb_path)
        if path is None:
            self.status = NOT_INSTALLED
            return
        self.openrgb_path = str(path)
        self._save()
        self.status = STARTING
        self.launched_at = time.monotonic()
        try:
            self.admin = self.launcher(path) is not False
        except Exception as exc:
            log(f"could not start OpenRGB: {exc!r}")
            self.status, self.detail, self.launched_at = NO_SERVER, exc.__class__.__name__, None

    def install_openrgb(self) -> None:
        """The "install OpenRGB for me" button: download the official build, then start it."""
        if self.demo_only or self.status == DOWNLOADING:
            return
        self.status, self.detail, self.progress = DOWNLOADING, "", 0

        def progress(pct: int) -> None:
            self.progress = pct

        try:
            path = self.downloader(progress)
        except Exception as exc:
            log(f"download failed: {exc!r}")
            self.status, self.detail = NOT_INSTALLED, "download_failed"
            return
        self.openrgb_path = str(path)
        self._save()
        self.auto_launched = True
        self.start_openrgb()

    def watch(self) -> None:
        """Background loop: keeps trying until connected, and notices if OpenRGB goes away."""
        while not self._stop.is_set():
            try:
                self.ensure_connected()
            except Exception as exc:
                log(f"watch error: {exc!r}")
            self._wake.wait(self.RETRY_SECONDS)
            self._wake.clear()

    def poke(self) -> None:
        self._wake.set()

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
                "status": self.status,
                "detail": self.detail,
                "progress": self.progress,
                "admin": self.admin,
                "openrgb_path": self.openrgb_path,
                "settings": self.settings,
                "devices": [d.info() for d in self.devices],
            }

    def frame(self) -> dict:
        with self.lock:
            return {str(d.id): [rgb_to_hex(c) for c in d.colors] if d.enabled else None for d in self.devices}

    # -- the loop that paints the LEDs
    def tick(self, t: float) -> None:
        lost = False
        with self.lock:
            keepalive = self.connected and t - self._last_send >= self.KEEPALIVE_SECONDS
            if not (self._dirty or is_animated(self.settings) or keepalive):
                return
            self._dirty = False
            self._last_send = t
            for d in self.devices:
                if not d.enabled:
                    continue
                colors = frame_colors(self.settings, d.leds, t)
                d.colors = colors
                try:
                    self.backend.send(d, colors)
                except Exception as exc:
                    log(f"send failed: {exc!r}")
                    lost = True
                    break
            if lost:
                demo = DemoBackend()
                self._use(demo, demo.connect())
                self.status = SEARCHING
        if lost:
            self.poke()

    def report(self) -> str:
        """Everything needed to tell why a device does not light, as text the user can paste."""
        with self.lock:
            st = self.state()
            devices = [(d.name, d.kind, d.leds, d.enabled, dict(d.extra)) for d in self.devices]
        lines = [f"{APP_NAME} {VERSION} report", f"status: {st['status']}  backend: {st['backend']}  admin: {st['admin']}",
                 f"openrgb: {st['openrgb_path'] or '-'}", f"settings: {json.dumps(st['settings'])}", "openrgb devices:"]
        if st["backend"] != "openrgb":
            lines.append("  (not connected)")
        else:
            for name, kind, leds, enabled, extra in devices:
                lines.append(f"  {name} [{kind}/{extra.get('type', '?')}] leds={leds} on={enabled} "
                             f"vendor={extra.get('vendor')} modes={extra.get('modes')} zones={extra.get('zones')}")
        lines += system_report()
        try:
            log_lines = settings_path().with_name("rgb-studio.log").read_text(encoding="utf-8").splitlines()[-25:]
            lines += ["log:"] + ["  " + x for x in log_lines]
        except OSError:
            pass
        return "\n".join(lines)

    def run(self) -> None:
        if not self.demo_only:
            threading.Thread(target=self.watch, daemon=True).start()
        start = time.monotonic()
        while not self._stop.is_set():
            self.tick(time.monotonic() - start)
            self._stop.wait(1 / self.FPS)

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()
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
            elif self.path == "/api/report":
                self._json({"report": engine.report()})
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
                    engine.ensure_connected(auto_launch=False)
                elif self.path == "/api/install-openrgb":
                    threading.Thread(target=engine.install_openrgb, daemon=True).start()
                    time.sleep(0.3)
                elif self.path == "/api/start-openrgb":
                    threading.Thread(target=engine.start_openrgb, kwargs={"restart": bool(data.get("restart"))},
                                     daemon=True).start()
                    time.sleep(0.3)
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

    url = f"http://127.0.0.1:{args.port}/"
    log(f"{APP_NAME} starting (demo={args.demo})")
    engine = Engine(args.demo, args.openrgb_host, args.openrgb_port)
    try:
        server = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(engine, args.port))
    except OSError:
        # the app is already open: just show its window again
        print(f"{APP_NAME} is already open: {url}")
        if not args.no_browser:
            webbrowser.open(url)
        return
    threading.Thread(target=engine.run, daemon=True).start()

    # English on purpose: the Windows console shows Hebrew backwards. The window itself is in Hebrew.
    print(f"{APP_NAME} is running. Its window is open in your browser: {url}")
    print("Status:", "connected to OpenRGB" if engine.connected else "looking for OpenRGB and connecting by itself...")
    print("Keep this window open while you use the lights (you can minimise it). Close it to quit.")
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
