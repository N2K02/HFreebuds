#!/usr/bin/env python3
"""Drives the installed release APK on an emulator and fails when a page is missing or the app dies.

Usage: ui_tour.py PACKAGE STEPS_FILE. One step per line:
  tap TEXT | tap_to LABEL|SOURCE|DESTINATION | try TEXT | expect TEXT | absent TEXT | type TEXT | back | shell COMMAND | launch | wait SECONDS | wait_log TEXT | shot NAME
TEXT matches the start of a visible text or description. Screenshots go to ui-tour/.
"""
import pathlib
import collections
import json
import struct
import shlex
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args, check=True, binary=False):
    done = subprocess.run(["adb", *args], capture_output=True, timeout=60)
    if check and done.returncode:
        raise SystemExit(f"::error::adb {' '.join(args)}: {done.stderr.decode(errors='replace')[:400]}")
    return done.stdout if binary else done.stdout.decode(errors="replace")


def nodes():
    for _ in range(4):
        adb("shell", "rm", "-f", "/sdcard/tour.xml", check=False)
        adb("shell", "uiautomator", "dump", "/sdcard/tour.xml", check=False)
        raw = adb("exec-out", "cat", "/sdcard/tour.xml", check=False)
        try:
            found = list(ET.fromstring(raw[raw.index("<?xml"):]).iter("node"))
            # A slow emulator can stall its own launcher. The app under test gets no such pass.
            stalled = ("Pixel Launcher isn't", "System UI isn't", "Process system isn't")
            if any(n.get("text", "").startswith(stalled) for n in found):
                tap(next(n for n in found if n.get("text") == "Wait"))
                continue
            return found
        except (ValueError, ET.ParseError):
            time.sleep(1)
    return []


def find(text):
    # The last match wins: menus and bottom bars come after page content.
    hits = [n for n in nodes() if any(n.get(k, "").startswith(text) for k in ("text", "content-desc"))]
    exact = [n for n in hits if text in (n.get("text"), n.get("content-desc"))]
    return (exact or hits or [None])[-1]


def wait_for(text, seconds=12):
    end = time.time() + seconds
    while True:
        node = find(text)
        if node is not None or time.time() > end:
            return node
        time.sleep(0.5)


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1)


UPDATER_SUCCESS_TITLES = {"You're up to date", "New update available"}


def wait_updater_result(seconds=60):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        labels = [n.get("text", "") for n in nodes()]
        for title in UPDATER_SUCCESS_TITLES:
            if title in labels:
                return title
        outage = explicit_github_outage(labels)
        if outage is not None:
            return outage
        time.sleep(2)
    return None


def wait_log(marker, seconds=45):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        logs = adb("logcat", "-d", "-s", "N2K02Updater:I", "*:S", check=False)
        if marker in logs:
            return True
        time.sleep(3)
    return False


def tap_to(label, source, destination):
    # A UIAutomator dump can succeed before a preceding Compose transition is
    # ready for touch. Require the actual new page, and retry only while the
    # original page and intended tile are still visible; never tap another page.
    if wait_for(source, 5) is None or wait_for(destination, 0) is not None:
        return False
    for _ in range(3):
        if wait_for(source, 3) is None:
            return False
        target = wait_for(label, 3)
        if target is None:
            return False
        tap(target)
        if wait_for(destination, 8) is not None:
            return True
    return False


def back_to(source, destination):
    # Use the real system Back action. Don't accidentally leave the destination
    # on a slow emulator: only retry while the previous page is still visible.
    if wait_for(source, 5) is None:
        return False
    for _ in range(3):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        if wait_for(destination, 8) is not None:
            return True
        if wait_for(source, 3) is None:
            return False
    return False


def scroll():
    width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    x = str(width // 2)
    adb("shell", "input", "swipe", x, str(height * 2 // 3), x, str(height * 3 // 8), "300")
    time.sleep(1)


def assert_neutral_updater_panel():
    titles={"Check for updates","Checking for updates","You're up to date","New update available",
            "Downloading update","Ready to install","Installation permission needed","Update needs attention"}
    def visible_titles():
        return [n for n in nodes() if n.get("text","") in titles]
    candidates=visible_titles()
    # The Experimental switch may have scrolled the status card out of view.
    # Bring the original card back into the viewport, never accept a global fill.
    for _ in range(3):
        if candidates: break
        frame=adb("exec-out","screencap",binary=True)
        width,height=struct.unpack_from("<II",frame)
        adb("shell","input","swipe",str(width//2),str(height//3),
            str(width//2),str(height*3//4),"300")
        time.sleep(1)
        candidates=visible_titles()
    data=adb("exec-out","screencap",binary=True);w,h=struct.unpack_from("<II",data);raw=data[-w*h*4:]
    for node in candidates:
        a,b,c,d=map(int,re.findall(r"\d+",node.get("bounds","")))
        if not (0<=a<c<=w and 0<=b<d<=h): continue
        count=sum(raw[(y*w+x)*4:(y*w+x)*4+3]==bytes((37,37,37))
                  for y in range(b,d) for x in range(a,c))
        if count >= (c-a)*(d-b)*.20:
            print(f"Actual updater panel neutral #252525: {node.get('text')} {count} pixels")
            return
    raise SystemExit("Actual dark updater status panel is not the neutral host raised surface")


def system_palettes(out):
    """Check actual painted Android primary roles with both wallpaper seeds;
    Home keeps its tile navigation so there is no synthetic selected nav."""
    original = adb("shell", "settings get secure theme_customization_overlay_packages").strip()
    def capture(mode, seed, previous, name):
        payload = json.dumps({"android.theme.customization.system_palette": seed,
                              "android.theme.customization.theme_style": "TONAL_SPOT"})
        adb("shell", "settings put secure theme_customization_overlay_packages " + shlex.quote(payload))
        end = time.monotonic()+45
        while time.monotonic()<end:
            value = adb("shell", f"cmd overlay lookup android android:color/system_primary_{mode}")
            match = re.fullmatch(r"(?:@[0-9]{1,10} -> )?(?:#|0x)([0-9a-fA-F]{6}|[0-9a-fA-F]{8})", value.strip())
            if not match:
                raise SystemExit(f"Android system primary role unavailable: {value}")
            rgb = match.group(1)
            assert len(rgb)==6 or rgb[:2].lower()=="ff", value
            color = tuple(bytes.fromhex(rgb[-6:]))
            if color != previous:
                data = adb("exec-out", "screencap", binary=True)
                w,h = struct.unpack_from("<II",data)
                raw = data[-w*h*4:]
                colors = collections.Counter(zip(raw[0::4],raw[1::4],raw[2::4]))
                if colors[color]>=20 and (mode!="dark" or colors[(16,16,16)]>=w*h*.02):
                    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
                    print(f"Actual HFreebuds {mode} primary {color}, painted pixels={colors[color]}", flush=True)
                    return color
            time.sleep(1)
        raise SystemExit(f"Signed UI failed to paint changed {mode} primary {color}")
    try:
        adb("shell", "cmd uimode night yes")
        a = capture("dark","006E3C",None,"system-dark-a")
        assert_neutral_updater_panel()
        capture("dark","B3261E",a,"system-dark-b")
        assert_neutral_updater_panel()
        adb("shell", "cmd uimode night no")
        b = capture("light","B3261E",None,"system-light-b")
        capture("light","006E3C",b,"system-light-a")
        assert wait_for("Experimental updates",8) is not None
    finally:
        if original=="null":
            adb("shell","settings delete secure theme_customization_overlay_packages")
        else:
            adb("shell","settings put secure theme_customization_overlay_packages "+shlex.quote(original))
        adb("shell","cmd uimode night no")
        time.sleep(2)


def explicit_github_outage(labels):
    return next((label for label in labels if
        re.fullmatch(r"GitHub is limiting update checks from this network \(HTTP (?:403|429)\)\. Try again in about an hour\.", label)
        or label == "Failed to connect to api.github.com/127.0.0.2:443"), None)


def main():
    package, steps = sys.argv[1], pathlib.Path(sys.argv[2]).read_text().splitlines()
    out = pathlib.Path("ui-tour")
    out.mkdir(exist_ok=True)
    adb("logcat", "-c", check=False)

    def shot(name):
        (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))

    def fail(reason):
        shot("failure")
        seen = [n.get("text") or n.get("content-desc") for n in nodes()]
        (out / "crash.txt").write_text(adb("logcat", "-d", "-b", "crash", check=False))
        raise SystemExit(f"::error::UI tour: {reason}. On screen: {[s for s in seen if s][:40]}")

    for line in (s.strip() for s in steps):
        if not line or line.startswith("#"):
            continue
        action, _, value = line.partition(" ")
        print(line, flush=True)
        if action in ("tap", "expect"):
            node = wait_for(value, 5)
            for _ in range(5):
                if node is not None:
                    break
                # It may be further down the page.
                scroll()
                node = find(value)
            if node is None:
                fail(f"'{value}' not found")
            if action == "tap":
                tap(node)
        elif action == "tap_to":
            label, source, destination = value.split("|", 2)
            if not tap_to(label, source, destination):
                fail(f"'{label}' did not open '{destination}' from '{source}'")
        elif action == "try":
            node = wait_for(value, 3)
            if node is not None:
                tap(node)
        elif action == "absent":
            if find(value) is not None:
                fail(f"'{value}' should not be shown")
        elif action == "type":
            adb("shell", "input", "text", value.replace(" ", "%s"))
            time.sleep(1)
        elif action == "back_to":
            source, destination = value.split("|", 1)
            if not back_to(source, destination):
                fail(f"Back did not return from '{source}' to '{destination}'")
        elif action == "back":
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            time.sleep(1)
        elif action == "launch":
            adb("shell", "am", "start", "-W", "-n", f"{package}/.MainActivity")
            time.sleep(4)
        elif action == "shell":
            adb("shell", value, check=False)
        elif action == "wait_log":
            if not wait_log(value):
                fail(f"log marker missing: {value}")
        elif action == "updater_result":
            result = wait_updater_result()
            if result is None:
                fail("Manual update check did not complete successfully")
            if result not in UPDATER_SUCCESS_TITLES:
                native = out / "native-signed.txt"
                if not native.is_file() or "MANUAL_UPDATER_CORE_ASSERTIONS_PASSED" not in native.read_text():
                    fail("external metadata outage without actual signed native core proof")
                (out / "updater-external-unavailable.txt").write_text(result + "\n")
                shot("updater-external-unavailable")
            print("  verified update result:", result, flush=True)
        elif action == "wait":
            time.sleep(float(value))
        elif action == "system_palettes":
            system_palettes(out)
        elif action == "shot":
            shot(value)
            print("  shows:", " | ".join(t for n in nodes() if (t := n.get("text") or n.get("content-desc"))), flush=True)
        else:
            raise SystemExit(f"Unknown step: {line}")
        if action != "shell" and not adb("shell", "pidof", package, check=False).strip():
            fail(f"the app is not running after '{line}'")
    crashes = adb("logcat", "-d", "-b", "crash", check=False)
    if f"Process: {package}" in crashes:
        fail("the app crashed")
    print(f"PASS: {package} UI tour")


if __name__ == "__main__":
    main()
