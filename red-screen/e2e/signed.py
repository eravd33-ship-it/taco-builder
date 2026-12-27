#!/usr/bin/env python3
"""Installs the signed release the way a person gets it, without the test hooks, and opens the red screen once.

Usage: signed.py SIGNED_APK TESTAPPS_DIR OUT_DIR
"""
import glob
import os
import re
import subprocess
import sys
import time

APP, TIKTOK = "com.zombieplay.redscreen", "com.zhiliaoapp.musically"
apk, testapps, out = sys.argv[1:4]
os.makedirs(out, exist_ok=True)
failed = []


def adb(*args):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=90)
    return (r.stdout + r.stderr).decode("utf8", "replace")


def sh(cmd):
    return adb("shell", cmd)


def top():
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[=:].*? u\d+ (\S+)", sh("dumpsys activity activities"))
    return m.group(1).rstrip("}") if m else ""


def wait_top(want, secs):
    end = time.time() + secs
    while time.time() < end:
        if top() == want:
            return True
        time.sleep(0.3)
    return False


def shot(name):
    with open(f"{out}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=90).stdout)


def check(name, ok, note=""):
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {note}", flush=True)
    total.append(name)
    if not ok:
        failed.append(name)


total = []
sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global hide_error_dialogs 1")
sdk = sh("getprop ro.build.version.sdk").strip()
adb("uninstall", APP)
answer = adb("install", apk).strip()
check("the signed app installs", "Success" in answer, answer)
for f in glob.glob(f"{testapps}/**/*.apk", recursive=True):
    adb("install", "-r", f)
sh(f"am start -n {APP}/.MainActivity")
check("it opens", wait_top(f"{APP}/.MainActivity", 15), top())
time.sleep(1)
shot("signed-main")
sh(f"settings put secure enabled_accessibility_services {APP}/{APP}.WatchService; settings put secure accessibility_enabled 1")
time.sleep(4)
sh("input keyevent KEYCODE_HOME")
time.sleep(1.5)
sh(f"am start -n {TIKTOK}/com.zombieplay.fakeapps.FakeActivity --es mode main")
check("the red screen comes up", wait_top(f"{APP}/.RedActivity", 10), top())
time.sleep(1)
shot("signed-red")
crashes = [l for l in sh("logcat -d -b crash,main,system").splitlines() if "FATAL EXCEPTION" in l or f"ANR in {APP}" in l]
sh("input keyevent KEYCODE_HOME")
time.sleep(1.5)
check("home leaves it", APP not in top(), top())
answer = adb("install", "-r", apk).strip()
check("it installs over itself", "Success" in answer, answer)
check("nothing crashed", not crashes, str(crashes[:3]) if crashes else "")
print(f"\n{len(total) - len(failed)} of {len(total)} passed on API {sdk}, part e (signed release)")
sys.exit(bool(failed))
