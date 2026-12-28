#!/usr/bin/env python3
"""Goes over the seven rules on an emulator, with stand-ins for TikTok, YouTube, WhatsApp and the store.

Usage: run.py APP_APK TESTAPPS_DIR OUT_DIR PART
PART is a, b, c, d or f (e is signed.py). They do not depend on each other and run on separate emulators.
Prints one line per check and exits with 1 if any failed.
"""
import glob
import html
import os
import re
import subprocess
import sys
import time

APP = "com.zombieplay.redscreen"
RED = f"{APP}/.RedActivity"
TIKTOK, YOUTUBE, WHATSAPP, STORE = "com.zhiliaoapp.musically", "com.google.android.youtube", "com.whatsapp", "com.android.vending"
SERVICE = f"{APP}/{APP}.WatchService"
apk, testapps, out, part = sys.argv[1:5]
os.makedirs(out, exist_ok=True)
results = []


def adb(*args, check=False, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=90)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.stdout!r} {r.stderr!r}")
    return r.stdout if binary else (r.stdout + r.stderr).decode("utf8", "replace")


def sh(cmd):
    return adb("shell", cmd)


def top():
    """The activity in front, as package/.Class."""
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[=:].*? u\d+ (\S+)", sh("dumpsys activity activities"))
    return m.group(1).rstrip("}") if m else ""


def wait(cond, secs, step=0.15):
    """Seconds until cond() is true, or None."""
    start = time.time()
    while time.time() - start < secs:
        if cond():
            return time.time() - start
        time.sleep(step)
    return None


def red():
    return top() == RED


def shot(name):
    with open(f"{out}/{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))


def cmd(name, arg=""):
    """Sets the state through the debug receiver and returns the state afterwards."""
    nonce = str(time.time_ns())
    q = arg.replace("'", "")
    sh(f"am broadcast -n {APP}/.DebugReceiver --es cmd {name} --es arg '{q}' --es nonce {nonce}")
    for _ in range(40):
        for line in sh("logcat -d -s RedState:I").splitlines():
            if nonce in line:
                return line
        time.sleep(0.25)
    return ""


def home():
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1.2)


def launch(pkg, mode="main", channel="Some Channel"):
    return sh(f"am start -n {pkg}/com.zombieplay.fakeapps.FakeActivity --es mode {mode} --es channel '{channel}'")


def views(component):
    """Centre of every view with an id, from the activity's own view dump."""
    found, stack = {}, []
    for line in sh(f"dumpsys activity {component}").splitlines():
        m = re.match(r"(\s*)\S+\{\S+ (\S)\S* \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(?: #\S+ (\S+?))?(?: .*)?\}", line)
        if not m:
            continue
        depth, x0, y0, x1, y1 = len(m[1]), *map(int, m.groups()[2:6])
        while stack and stack[-1][0] >= depth:
            stack.pop()
        px, py = stack[-1][1:] if stack else (0, 0)
        stack.append((depth, px + x0, py + y0))
        name = (m[7] or "").split("/")[-1]
        if name:
            found.setdefault(name, []).append((px + (x0 + x1) // 2, py + (y0 + y1) // 2))
    return found


def tap(component, view, nth=0):
    at = views(component).get(view)
    if not at:
        return False
    x, y = at[nth]
    sh(f"input tap {x} {y}")
    return True


def check(name, ok, note=""):
    results.append((name, bool(ok)))
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {note}", flush=True)
    if not ok:
        print(f"      front: {top()}")
        shot("fail-" + re.sub(r"\W+", "-", name)[:40])


def open_red(pkg=TIKTOK, mode="main"):
    """From the home screen into a target app, until the red screen is up."""
    home()
    launch(pkg, mode)
    t = wait(red, 12)
    time.sleep(0.8)
    return t


def rotate(to):
    """Turns the screen (1 = lying down) and tells whether it turned."""
    def turned():
        w, h = map(int, re.search(r"cur=(\d+)x(\d+)", sh("dumpsys window displays")).groups())
        return (w > h) == bool(to)
    sh("settings put system accelerometer_rotation 0")
    time.sleep(1)
    for how in [f"settings put system user_rotation {to}", f"wm user-rotation lock {to}", f"cmd window set-user-rotation lock {to}"]:
        sh(how)
        if wait(turned, 5, 0.5) is not None:
            return True
    return False


def find(text):
    """Where a text is on the screen, or None. Also what uiautomator said."""
    said = sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml").strip()
    xml = sh("cat /sdcard/ui.xml")
    stuck = re.search(r"text=\"([^\"]*) (?:isn't|keeps) (?:responding|stopping)", html.unescape(xml))
    if stuck and stuck[1] != "מסך אדום" and text != "Wait":
        # A part of the slow emulator itself, such as its launcher. If it were the app, the checks must fail.
        print(f"      the emulator's {stuck[1]} is stuck, pressing Wait")
        press("Wait", tries=3, scroll=False)
        return None, f"{stuck[1]} was stuck"
    for node in re.findall(r"<node [^>]*>", xml):
        label = re.search(r' text="([^"]*)"', node)
        if label and html.unescape(label[1]) == text:
            x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            if x1 > x0 and y1 > y0:  # something scrolled away can be listed with no size, at 0,0
                return ((x0 + x1) // 2, (y0 + y1) // 2), said
    return None, said


def press(text, tries=8, scroll=True):
    """Taps something by its text, like a person would, scrolling down to it if needed."""
    height = int(re.findall(r"\d+x(\d+)", sh("wm size"))[-1])
    last = None
    for _ in range(tries):
        at, said = find(text)
        # Only once it stopped moving, and not where the Home button is: below 94% of the screen.
        if at and at == last:
            sh(f"input tap {at[0]} {at[1]}")
            print(f"      tapped {text!r} at {at}")
            time.sleep(1)
            return True
        last = at if at and (not scroll or at[1] < height * 0.92) else None
        if scroll and not last:
            sh("input swipe 24 1500 24 900 300")  # in the margin, where a slow emulator cannot take it for a tap
        time.sleep(1)
    print(f"      not on the screen: {text} ({said[:160]})")
    return False


def sms_arrives(text):
    """Sends an SMS and waits for its notification."""
    adb("emu", "sms", "send", "5557777", text)
    return wait(lambda: text in sh("dumpsys notification --noredact"), 15, 0.7) is not None


def settle():
    adb("emu", "gsm", "cancel", "5551234")
    sh(f"am broadcast -n {WHATSAPP}/com.zombieplay.fakeapps.FakeNotifier --es kind clear")


def only_targets():
    """1: only Shorts, TikTok and the chosen channels"""
    check("1 TikTok opens the red screen", (t := open_red(TIKTOK)) is not None, f"{t}")
    shot("red-no-task")
    check("1 Shorts open the red screen", (t := open_red(YOUTUBE, "shorts")) is not None, f"{t}")
    check("1 Shorts under a new view name", open_red(YOUTUBE, "shorts_renamed") is not None)
    check("1 TikTok's store page opens the red screen", open_red(STORE, "store_tiktok") is not None)
    for pkg, mode, name in [
        (YOUTUBE, "video", "an ordinary YouTube video"),
        (YOUTUBE, "shorts_editor", "making a Short"),
        (STORE, "store_other", "another app's store page"),
        (WHATSAPP, "chat", "WhatsApp"),
    ]:
        home()
        launch(pkg, mode)
        appeared = wait(red, 6, 0.4)
        check(f"1 {name} stays open", appeared is None and top().startswith(pkg), top())
    for action, name in [
        ("-a android.intent.action.SENDTO -d sms:5551234", "SMS"),
        ("-a android.media.action.STILL_IMAGE_CAMERA", "camera"),
        ("-a android.intent.action.DIAL", "dialer"),
        ("-a android.settings.SETTINGS", "settings"),
    ]:
        home()
        said = sh(f"am start {action}")
        if "unable to resolve" in said.lower() or "Error" in said:
            print(f"SKIP  1 {name}: not on this emulator")
            continue
        appeared = wait(red, 4, 0.4)
        check(f"1 {name} stays open", appeared is None, top())
    home()
    launch(YOUTUBE, "video")
    time.sleep(3)
    launch(YOUTUBE, "shorts")
    check("1 moving from a video to Shorts", wait(red, 8) is not None)

    cmd("channels", "blocked one|ערוץ אחר")
    for mode, channel, name in [
        ("video", "Some Channel", "another channel's video, with a blocked one suggested below"),
        ("video", "Blocked One 2", "a channel with a similar name"),
        ("subscriptions", "", "a list that mentions a blocked channel"),
    ]:
        home()
        launch(YOUTUBE, mode, channel)
        check(f"1 {name} stays open", wait(red, 6, 0.4) is None and top().startswith(YOUTUBE), top())
    launch(YOUTUBE, "video", "Blocked One")
    check("1 a blocked channel's video opens the red screen", wait(red, 8) is not None)
    time.sleep(1)
    shot("red-channel")
    home()
    launch(YOUTUBE, "video", "ערוץ אחר")
    check("1 a blocked channel with a Hebrew name", wait(red, 8) is not None)
    cmd("reset")


def shorts_seconds():
    """What is left of the hour of Shorts, in seconds, and the length of the break in minutes."""
    m = re.search(r"shorts=(\d+)s break=(-?\d+)", s := cmd("state"))
    return (int(m[1]), int(m[2])) if m else (-1, s)


def shorts_hour():
    """an hour of Shorts, then a break of six hours"""
    cmd("shorts_left", "3600")
    home()
    launch(YOUTUBE, "shorts")
    check("8 Shorts are open during the hour", wait(red, 20, 0.4) is None and top().startswith(YOUTUBE), top())
    home()
    time.sleep(6)
    left, _ = shorts_seconds()
    check("8 the time watched is counted", 3570 <= left <= 3592, f"{left}s left")
    launch(YOUTUBE, "video")
    time.sleep(12)
    home()
    time.sleep(2)
    check("8 an ordinary video is not counted", shorts_seconds()[0] == left, f"{shorts_seconds()[0]}s left")
    check("8 TikTok has no hour", open_red(TIKTOK) is not None)
    cmd("channels", "Blocked One")
    home()
    launch(YOUTUBE, "shorts", "Blocked One")
    check("8 a blocked channel's Shorts have no hour", wait(red, 10) is not None)
    cmd("channels")
    cmd("task", "Edit the video")
    cmd("shorts_left", "15")
    home()
    launch(YOUTUBE, "shorts")
    took = wait(red, 40, 0.3)
    check("8 the red screen comes when the hour is over", took is not None and 9 <= took <= 27, f"{took}s, 15 were left")
    time.sleep(1)
    shot("red-break")
    left, minutes = shorts_seconds()
    check("8 the break is six hours", left == 0 and minutes in (359, 360), f"{left}s left, break {minutes} minutes")
    check("8 finishing the task goes home", tap(RED, "done") and wait(lambda: not red(), 5) is not None and not top().startswith(YOUTUBE), top())
    launch(YOUTUBE, "shorts")
    check("8 the break goes on after the task", wait(red, 8) is not None)
    home()
    launch(TIKTOK)
    check("8 the task opened TikTok", wait(red, 6, 0.4) is None)
    home()
    cmd("shorts_break_ends")
    time.sleep(1.5)
    launch(YOUTUBE, "shorts")
    check("8 Shorts are open again after the break", wait(red, 8, 0.4) is None and top().startswith(YOUTUBE), top())
    check("8 with a full hour", shorts_seconds()[0] > 3580)
    home()
    cmd("test_mode")
    check("8 the checklist's test mode stops them at once", open_red(YOUTUBE, "shorts") is not None)


def switched_off():
    """the button that switches the app off"""
    home()
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(2)
    shot("main-on")
    check("9 the button switches it off", tap(f"{APP}/.MainActivity", "power") and wait(lambda: "off=SWITCHED_OFF" in cmd("state"), 6) is not None)
    time.sleep(0.5)
    shot("main-off")
    home()
    launch(YOUTUBE, "shorts")
    check("9 nothing is stopped while it is off", wait(red, 6, 0.4) is None)
    launch(TIKTOK)
    check("9 nothing is stopped while it is off, TikTok", wait(red, 6, 0.4) is None)
    home()
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(2)
    check("9 the button switches it on", tap(f"{APP}/.MainActivity", "power") and wait(lambda: "off=null" in cmd("state"), 6) is not None)
    check("9 works again", open_red(TIKTOK) is not None)


def calls():
    """2: an incoming call"""
    for permission in ["grant", "revoke"]:
        label = "" if permission == "grant" else " (without the calls permission)"
        if permission == "revoke":
            # Revoking restarts the app; give the service time to come back.
            sh(f"pm revoke {APP} android.permission.READ_PHONE_STATE")
            time.sleep(6)
            cmd("reset")
        assert open_red(YOUTUBE, "shorts") is not None, "no red screen before the call"
        start = time.time()
        adb("emu", "gsm", "call", "5551234")
        gone = wait(lambda: not red(), 10, 0.05)
        took = time.time() - start
        time.sleep(1.5)
        shot(f"call{'' if permission == 'grant' else '-no-permission'}")
        ringing = re.search(r"mCallState=1", sh("dumpsys telephony.registry"))
        check(f"2 call closes the red screen{label}", gone is not None, f"{took:.1f}s")
        check(f"2 the phone is still ringing{label}", ringing)
        check(f"2 no red screen while it rings{label}", wait(red, 5, 0.4) is None)
        adb("emu", "gsm", "accept", "5551234")
        time.sleep(1)
        launch(YOUTUBE, "shorts")
        check(f"2 no red screen during the call{label}", wait(red, 5, 0.4) is None)
        adb("emu", "gsm", "cancel", "5551234")
        launch(YOUTUBE, "shorts")
        check(f"2 back after the call{label}", wait(red, 15) is not None)
    sh(f"pm grant {APP} android.permission.READ_PHONE_STATE")
    cmd("reset")
    assert open_red(YOUTUBE, "shorts") is not None
    sh(f"am broadcast -n {WHATSAPP}/com.zombieplay.fakeapps.FakeNotifier --es kind call")
    check("2 WhatsApp call closes the red screen", wait(lambda: not red(), 8, 0.05) is not None)
    time.sleep(0.8)
    shot("whatsapp-call")
    check("2 WhatsApp call notification is still there", "Incoming WhatsApp call" in sh("dumpsys notification --noredact"))
    settle()


def notifications():
    """3: notifications"""
    # First without the red screen, to know what this emulator's messaging app does by itself.
    sh("pm grant com.android.messaging android.permission.POST_NOTIFICATIONS")
    sh("am start -a android.intent.action.SENDTO -d sms:5551234")
    time.sleep(3)
    home()
    sms_works = sms_arrives("first sms")
    launch(WHATSAPP)
    time.sleep(1)
    cmd("task", "Edit the video|Cut the intro|Add sound")
    assert open_red(YOUTUBE, "shorts") is not None
    sh(f"am broadcast -n {WHATSAPP}/com.zombieplay.fakeapps.FakeNotifier --es kind message")
    time.sleep(1.5)
    shot("whatsapp-message")
    dump = sh("dumpsys notification --noredact")
    check("3 WhatsApp message arrives over the red screen", "WhatsApp message" in dump and red())
    if sms_works:
        check("3 SMS arrives too", sms_arrives("second sms") and red())
        shot("sms")
    else:
        print("SKIP  3 SMS notification: this emulator's messaging app shows none, with or without the red screen")
    dump = sh("dumpsys notification --noredact")
    check("3 the WhatsApp message was not removed", "WhatsApp message" in dump)
    check("3 Do Not Disturb untouched", sh("settings get global zen_mode").strip() == zen_before, zen_before)
    check("3 sound mode untouched", sh("settings get global mode_ringer").strip() == sound_before, sound_before)
    asked = re.search(r"requested permissions:\n((?:\s+[\w.]+\n)+)", sh(f"dumpsys package {APP}").replace("\r", ""))
    asked = re.findall(r"android\.permission\.\w+", asked.group(1)) if asked else ["?"]
    check("3 no permission that could mute or hide", set(asked) == {"android.permission.READ_PHONE_STATE"}, str(asked))
    launch(WHATSAPP, "chat")
    check("3 WhatsApp opens over the red screen", wait(lambda: top().startswith(WHATSAPP), 5) is not None and wait(red, 4, 0.4) is None)


def leaving():
    """6: leaving in the middle"""
    cmd("task", "Edit the video|Cut the intro|Add sound")
    assert open_red(YOUTUBE, "shorts") is not None
    x, y = views(RED)["steps"][0]
    sh(f"input tap {x} {y - 40}")  # the box holds two rows; this is inside the upper one
    time.sleep(0.8)
    shot("red-task")
    state = cmd("state")
    check("6 ticking a step is saved at once", "false:x-" in state, state)
    check("6 'exit' leaves", tap(RED, "exit") and wait(lambda: not red(), 5) is not None)
    time.sleep(1)
    check("6 'exit' goes to the home screen", not top().startswith((YOUTUBE, APP)), top())
    assert open_red(YOUTUBE, "shorts") is not None
    check("6 the task is where it was", "false:x-" in cmd("state"))
    shot("red-task-resumed")
    sh("input keyevent KEYCODE_BACK")
    check("6 the back key leaves too", wait(lambda: not red(), 5) is not None and wait(red, 4, 0.4) is None, top())
    assert open_red(YOUTUBE, "shorts") is not None
    sh("input keyevent KEYCODE_HOME")
    check("6 the home key leaves too", wait(lambda: not red(), 5) is not None and wait(red, 4, 0.4) is None, top())
    check("6 no penalty", "off=null" in (s := cmd("state")) and "false:x-" in s, s)


def important():
    """4: something important"""
    assert open_red(YOUTUBE, "shorts") is not None
    size = tuple(map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1]))
    for name, setting in [
        ("normal", "true"),
        ("largest text", "settings put system font_scale 2.0"),
        ("lying down", "settings put system font_scale 1.0"),
    ]:
        sh(setting)
        time.sleep(1.5)
        if name == "lying down":  # turned while the red screen is up
            if not rotate(1):
                print("SKIP  4 lying down: this emulator did not turn")
                continue
            time.sleep(1)
        else:  # the size of the text is taken when the screen opens
            open_red(YOUTUBE, "shorts")
        w, h = size if name != "lying down" else size[::-1]
        at = views(RED).get("important", [(-1, -1)])[0]
        check(f"4 'something important' in view, {name}", 0 < at[0] < w and 0 < at[1] < h, f"{at} in {w}x{h}")
        shot("red-" + name.replace(" ", "-"))
    sh("settings put system font_scale 1.0")
    rotate(0)
    time.sleep(1)
    if not red():
        open_red(YOUTUBE, "shorts")
    check("4 one tap closes it", tap(RED, "important") and wait(lambda: not red(), 5) is not None)
    time.sleep(1)
    check("4 straight back to Shorts, no questions", top().startswith(YOUTUBE), top())
    state = cmd("state")
    check("4 paused for an hour", "off=IMPORTANT" in state and "important=60" in state, state)
    home()
    launch(TIKTOK)
    check("4 everything is paused", wait(red, 6, 0.4) is None)
    cmd("important_ends")
    check("4 back when the hour is over", wait(red, 12) is not None)


def army():
    """5: army mode and regular hours"""
    cmd("reset")
    home()
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(2)
    shot("main")
    check("5 the army button switches it off", tap(f"{APP}/.MainActivity", "army") and wait(lambda: "off=ARMY" in cmd("state"), 6) is not None)
    time.sleep(0.5)
    shot("main-army")
    home()
    launch(TIKTOK)
    check("5 off in army mode", wait(red, 6, 0.4) is None)
    home()
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(2)
    check("5 the army button switches it back on", tap(f"{APP}/.MainActivity", "army") and wait(lambda: "off=null" in cmd("state"), 6) is not None)
    check("5 works again", open_red(TIKTOK) is not None)
    cmd("hours_now")
    home()
    launch(TIKTOK)
    check("5 off during regular hours", wait(red, 6, 0.4) is None)
    cmd("hours_other")
    check("5 on outside those hours", open_red(TIKTOK) is not None)


def trouble():
    """7: crash and hang"""
    for how in ["crash", "hang"]:
        cmd("reset")
        cmd("self_test", how)
        assert open_red(TIKTOK) is not None, f"no red screen before the {how}"
        gone = wait(lambda: not red(), 15)
        check(f"7 {how}: the red screen goes away by itself", gone is not None, f"{gone}")
        time.sleep(2)
        shot(how)
        sh("input keyevent KEYCODE_BACK")
        home()
        launch(WHATSAPP, "chat")
        check(f"7 {how}: the phone is usable", wait(lambda: top().startswith(WHATSAPP), 6) is not None)
        launch(TIKTOK)
        check(f"7 {how}: the red screen stays away", wait(red, 8, 0.4) is None)
        back = wait(lambda: "off=TROUBLE" in cmd("state"), 5)
        check(f"7 {how}: switched itself off for now", back is not None)
        ok = wait(lambda: "running=true" in cmd("resume"), 60, 2)
        check(f"7 {how}: comes back when asked to", ok is not None and open_red(TIKTOK) is not None)

    adb("root")  # this screen is not open to other apps, so only root can start it from here
    adb("wait-for-device")
    time.sleep(2)
    sh(f"am start -n {APP}/.ChecklistActivity")
    time.sleep(2)
    shot("checklist")


def typing_window(name):
    """Waits for the window to type in, as a person would. Typing before it is there presses the buttons behind it."""
    def ready():
        find("")  # also gets rid of the emulator's own dialogs
        nodes = re.findall(r"<node [^>]*>", sh("cat /sdcard/ui.xml"))
        return any('class="android.widget.EditText"' in n and 'focused="true"' in n for n in nodes)
    shot(f"{name}-1s")
    took = wait(ready, 20, 0.3)
    check(f"the window opens: {name}", took is not None, f"{took}s" if took is not None else top())


def editing():
    """the app's own screens, used by hand"""
    main = f"am start -n {APP}/.MainActivity"
    sh(main)
    time.sleep(2)
    print("      with the service on:", sh("uiautomator dump /sdcard/ui.xml").strip()[:200])
    # uiautomator and accessibility services do not get along, and this part does not need the service.
    sh("settings delete secure enabled_accessibility_services")
    time.sleep(2)
    press("חסום ערוץ")
    typing_window("new-channel")
    sh("input text MrBeast")
    shot("add-channel")
    press("שמור", scroll=False)
    check("a blocked channel is added", "channels=[MrBeast]" in (s := cmd("state")), s)
    press("הוסף משימה")
    typing_window("new-task")
    sh("input text Film")
    sh("input keyevent KEYCODE_ENTER")
    sh("input text Intro")
    press("שמור", scroll=False)
    check("a task with a step is added", "tasks=false:-" in (s := cmd("state")), s)
    shot("main-filled")
    home()
    sh(f"am force-stop {APP}")  # also shows that everything was saved
    sh(main)
    time.sleep(2)
    press("הוסף שעות")
    press("יום א׳", scroll=False)
    press("יום שבת", scroll=False)
    shot("add-hours")
    press("המשך", scroll=False)
    for _ in range(2):
        sh("uiautomator dump /sdcard/ui.xml")
        ok = re.search(r'resource-id="android:id/button1"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', sh("cat /sdcard/ui.xml"))
        if ok:
            x0, y0, x1, y1 = map(int, ok.groups())
            sh(f"input tap {(x0 + x1) // 2} {(y0 + y1) // 2}")
        time.sleep(1.5)
    check("regular hours are added", "hours=[2d 480-1020]" in (s := cmd("state")), s)
    check("the channel and the task were kept", "MrBeast" in s and "tasks=false:-" in s, s)
    shot("main-hours")
    press("ימים א׳, שבת\n08:00 עד 17:00")
    press("מחק", scroll=False)
    check("regular hours are deleted", "hours=[]" in (s := cmd("state")), s)
    press("בדוק את האפליקציה בטלפון")
    press("✓ עבד", scroll=False)
    press("העתק דוח", scroll=False)
    time.sleep(1)
    shot("checklist-used")
    check("the checklist works", top() == f"{APP}/.ChecklistActivity", top())


# --- setup ---
sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global heads_up_notifications_enabled 1")
# A slow emulator may stop its own launcher and cover the screen with a dialog about it.
sh("settings put global hide_error_dialogs 1; logcat -G 8M")
for f in [apk, *glob.glob(f"{testapps}/**/*.apk", recursive=True)]:
    print(os.path.basename(f), adb("install", "-r", "-g", f).strip().splitlines()[-1])
sdk = int(sh("getprop ro.build.version.sdk"))
print("Android API", sdk)
sh(f"settings put secure enabled_accessibility_services {SERVICE}; settings put secure accessibility_enabled 1")
launch(WHATSAPP)
time.sleep(3)
state = cmd("reset")
if "running=true" not in state:  # happened once, on a slow emulator just after it started: say what Android knows about it
    print("\n".join(l[:300] for l in sh("dumpsys accessibility").splitlines() if re.search(r"ervices|redscreen", l))[:3000])
    print("\n".join(sh(f"logcat -d | grep -iE 'AccessibilityManager|{APP}'").splitlines()[-40:]))
check("service is running", "running=true" in state, state)
zen_before = sh("settings get global zen_mode").strip()
sound_before = sh("settings get global mode_ringer").strip()

# "calls" is last in its part: it ends with a WhatsApp call, which keeps the red screen away for 45 seconds.
PARTS = {"a": [only_targets], "f": [shorts_hour, switched_off], "b": [trouble, calls], "c": [notifications, leaving, important, army], "d": [editing]}
for section in PARTS[part]:
    cmd("reset")
    try:
        section()
    except Exception as e:  # one broken section must not hide the others
        check(f"{section.__doc__}: ran to the end", False, repr(e))

stuck = [l for l in sh("logcat -d -b system,main,crash").splitlines() if f"ANR in {APP}" in l]
check("the app itself never stopped responding", not stuck, str(stuck[:2]) if stuck else "")
failed = [n for n, ok in results if not ok]
print(f"\n{len(results) - len(failed)} of {len(results)} passed on API {sdk}, part {part}")
for n in failed:
    print("  failed:", n)
sys.exit(bool(failed))
