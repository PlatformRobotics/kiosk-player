#!/usr/bin/env python3
"""Emulator smoke test for Kiosk Player.

Usage: smoke_test.py <apk> <output-dir>

Needs adb with one booted device, ffmpeg and Pillow. Generates three
solid-colour test videos (red, green, blue) plus one corrupt file, installs
the app, and drives it with adb input events. Each check is recorded in
<output-dir>/results.md; screenshots and logcat are saved alongside.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from PIL import Image

PKG = "com.platformrobotics.kiosk"
MEDIA = ("red", "green", "blue", "yellow")
APK = sys.argv[1]
OUT = sys.argv[2]
W, H = 1080, 1920
os.makedirs(OUT, exist_ok=True)
results = []


def run(cmd, timeout=180):
    return subprocess.run(cmd, capture_output=True, timeout=timeout)


def adb(*args, timeout=180):
    return run(["adb", *args], timeout=timeout)


def sh(cmd, timeout=180):
    return adb("shell", cmd, timeout=timeout).stdout.decode(errors="replace")


def mark(text):
    """Writes a marker into the device log so test steps can be lined up with app logs."""
    adb("shell", "log", "-t", "KioskTest", text)


def check(name, ok, detail=""):
    mark(("PASS " if ok else "FAIL ") + name)
    results.append((name, bool(ok), str(detail)))
    print(("PASS" if ok else "FAIL"), name, detail, flush=True)


def shot(name):
    path = os.path.join(OUT, name + ".png")
    mark("screenshot " + name)
    try:
        data = run(["adb", "exec-out", "screencap", "-p"], timeout=60).stdout
        with open(path, "wb") as f:
            f.write(data)
        return Image.open(path).convert("RGB")
    except Exception as e:  # noqa: BLE001
        print("screenshot failed", name, e, flush=True)
        return None


def colour(img):
    """Classifies the picture at a point away from the centre icon."""
    if img is None:
        return "none"
    w, h = img.size
    r, g, b = img.getpixel((w // 2, int(h * 0.28)))
    if r > 150 and g > 150 and b < 110:
        return "yellow"
    if r > 140 and g < 110 and b < 110:
        return "red"
    if g > 110 and r < 110 and b < 110:
        return "green"
    if b > 140 and r < 110 and g < 110:
        return "blue"
    return "other(%d,%d,%d)" % (r, g, b)


def swipe_up():
    mark("swipe up")
    sh("input swipe 540 1450 540 450 180")


def swipe_down():
    mark("swipe down")
    sh("input swipe 540 450 540 1450 180")


def alive():
    return sh("pidof " + PKG).strip() != ""


def focused():
    out = sh("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
    return PKG in out


def dump():
    """Returns the UI hierarchy as a list of node attribute dicts ([] if the UI never went idle)."""
    for _ in range(3):
        out = sh("uiautomator dump /sdcard/ui.xml", timeout=60)
        if "dumped" in out.lower():
            xml = adb("exec-out", "cat", "/sdcard/ui.xml").stdout.decode(errors="replace")
            try:
                return [n.attrib for n in ET.fromstring(xml).iter("node")]
            except ET.ParseError:
                pass
        time.sleep(1)
    return []


def centre(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(nodes, text):
    for n in nodes:
        if n.get("text") == text:
            return n
    return None


def has_text(nodes, text):
    return any(text in n.get("text", "") for n in nodes)


def tap_text(nodes, text):
    n = find(nodes, text)
    c = centre(n) if n is not None else None
    if c is None:
        print("no node with text", repr(text), flush=True)
        return False
    sh("input tap %d %d" % c)
    time.sleep(0.4)
    return True


def screen(nodes):
    """Window size in pixels, from the root node of a UI dump."""
    for n in nodes:
        m = re.match(r"\[0,0\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m:
            return int(m.group(1)), int(m.group(2))
    return W, H


def on_screen(node, size):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
    return x2 > x1 and y2 > y1 and 0 < cx < size[0] and 8 < cy < size[1] - 8


def tap_where(match, what):
    """Taps the first visible node accepted by match(); scrolls the settings list to find it."""
    for attempt in range(6):
        nodes = dump()
        size = screen(nodes)
        hits = [n for n in nodes if match(n) and on_screen(n, size)]
        if hits:
            sh("input tap %d %d" % centre(hits[0]))
            time.sleep(0.8)
            return True
        x = size[0] // 2
        if attempt < 3:   # look further down first, then come back up
            sh("input swipe %d %d %d %d 500" % (x, int(size[1] * 0.75), x, int(size[1] * 0.35)))
        else:
            sh("input swipe %d %d %d %d 500" % (x, int(size[1] * 0.30), x, int(size[1] * 0.85)))
        time.sleep(1.2)
    print("could not find on screen:", what, flush=True)
    return False


def tap_label(text):
    return tap_where(lambda n: n.get("text") == text, text)


def tap_switch():
    return tap_where(lambda n: n.get("checkable") == "true", "switch")


def switch_state():
    for n in dump():
        if n.get("checkable") == "true":
            return n.get("checked")
    return None


def hold_corner():
    # Zero-distance swipe = press and hold. Top-right 150 dp square.
    sh("input swipe 1030 50 1030 50 5700", timeout=60)
    time.sleep(1.0)


def enter_pin(pin):
    nodes = dump()
    ok = has_text(nodes, "Enter staff PIN")
    if not ok:
        return False
    for d in pin:
        tap_text(nodes, d)
    tap_text(nodes, "OK")
    time.sleep(1.5)
    return True


def volume():
    """(current index, max index) of the music stream, read from dumpsys audio."""
    out = sh("dumpsys audio")
    m = re.search(r"- STREAM_MUSIC:(.*?)(?:\n- STREAM_|\Z)", out, re.S)
    if not m:
        print("no STREAM_MUSIC section in dumpsys audio", flush=True)
        return None
    sec = m.group(1)
    mx = re.search(r"Max:\s*(\d+)", sec)
    cur = re.search(r"streamVolume:\s*(\d+)", sec) or re.search(r"\(default\):\s*(\d+)", sec) or re.search(r"Current:.*?:\s*(\d+)", sec)
    if not (mx and cur):
        print("could not parse STREAM_MUSIC:", repr(sec[:300]), flush=True)
        return None
    return int(cur.group(1)), int(mx.group(1))


def make_videos():
    os.makedirs("videos", exist_ok=True)
    for name, col, freq in (("1.mp4", "red", 330), ("2.mp4", "green", 440), ("3.mp4", "blue", 550)):
        r = run([
            "ffmpeg", "-y", "-loglevel", "error",
            "-f", "lavfi", "-i", "color=c=%s:s=540x960:r=30" % col,
            "-f", "lavfi", "-i", "sine=frequency=%d:sample_rate=44100" % freq,
            "-t", "4", "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-shortest", "videos/" + name,
        ])
        if r.returncode != 0:
            print(r.stderr.decode(errors="replace"), flush=True)
    # Sorts between 2.mp4 and 3.mp4 and cannot be played.
    with open("videos/2b.mp4", "wb") as f:
        f.write(os.urandom(200_000))
    # A photo (larger than the screen, to exercise downscaling) and a corrupt photo.
    r = run([
        "ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=yellow:s=3000x4000",
        "-frames:v", "1", "videos/4.jpg",
    ])
    if r.returncode != 0:
        print(r.stderr.decode(errors="replace"), flush=True)
    with open("videos/4b.jpg", "wb") as f:
        f.write(os.urandom(50_000))


def main():
    make_videos()
    sh("wm size %dx%d" % (W, H))
    sh("wm density 160")
    time.sleep(2)

    r = adb("install", "-r", APK, timeout=300)
    check("APK installs", r.returncode == 0, (r.stdout + r.stderr).decode(errors="replace").strip()[-200:])
    sh("appops set %s MANAGE_EXTERNAL_STORAGE allow" % PKG)
    sh("mkdir -p /sdcard/KioskVideos")
    for f in sorted(os.listdir("videos")):
        adb("push", "videos/" + f, "/sdcard/KioskVideos/" + f)
    adb("logcat", "-c")

    # --- Launch and playback -------------------------------------------------
    sh("am start -W -n %s/.MainActivity" % PKG)
    time.sleep(8)
    check("App is running after launch", alive())
    c = colour(shot("01-launch"))
    check("Feed starts on the first video (red)", c == "red", c)

    swipe_up()
    time.sleep(3)
    c = colour(shot("02-swipe-up"))
    check("Swipe up shows the next video (green)", c == "green", c)

    # 2b.mp4 is corrupt: the next swipe must land on blue, not on a dead page.
    time.sleep(4)
    swipe_up()
    time.sleep(3)
    c = colour(shot("03-skip-corrupt"))
    check("Corrupt file is skipped (blue)", c == "blue", c)

    swipe_up()
    time.sleep(3)
    c = colour(shot("03b-photo"))
    check("Photo is shown in the feed (yellow)", c == "yellow", c)
    time.sleep(5)
    c = colour(shot("03c-photo-stays"))
    check("Photo stays up while a guest is interacting", c == "yellow", c)

    # 4b.jpg is corrupt: the feed must wrap straight to the first video.
    swipe_up()
    time.sleep(3)
    c = colour(shot("04-wrap-forward"))
    check("Wraps from the last item to the first, skipping a corrupt photo (red)", c == "red", c)

    swipe_down()
    time.sleep(3)
    c = colour(shot("05-wrap-back"))
    check("Wraps backwards from the first to the last (yellow)", c == "yellow", c)
    swipe_down()
    time.sleep(3)
    c = colour(shot("05b-back-to-video"))
    check("Swiping back from a photo to a video plays it (blue)", c == "blue", c)

    sh("input tap 540 1300")
    shot("06-paused")
    time.sleep(1.5)
    sh("input tap 540 1300")
    time.sleep(1)

    # --- Keys ----------------------------------------------------------------
    before = volume()
    sh("input keyevent 24")
    sh("input keyevent 25")
    sh("input keyevent 25")
    time.sleep(1)
    after = volume()
    check("Volume keys do not change the volume", before is not None and before == after, "%s -> %s" % (before, after))
    if before:
        check("Volume setting applied to the media stream (70%)", abs(before[0] / before[1] - 0.7) < 0.08, before)
    sh("input keyevent 4")
    time.sleep(1.5)
    check("Back does nothing in the feed", alive() and focused())

    # --- PIN pad -------------------------------------------------------------
    hold_corner()
    shot("07-pin-pad")
    opened = enter_pin("9999")
    check("Holding the top-right corner opens the PIN pad", opened)
    nodes = dump()
    check("Wrong PIN is rejected", not has_text(nodes, "Kiosk settings") and not has_text(nodes, "Enter staff PIN"))
    c = colour(shot("08-after-wrong-pin"))
    check("Feed is showing after a wrong PIN", c in MEDIA, c)

    hold_corner()
    enter_pin("1234")
    nodes = dump()
    shot("09-settings")
    check("Correct PIN opens settings", has_text(nodes, "Kiosk settings"))
    found = [n.get("text") for n in nodes if re.search(r"\d+ videos?, \d+ photos? found", n.get("text", ""))]
    check("Settings show the video and photo count", found == ["4 videos, 2 photos found"], found)

    check("Shuffle switch is present and off", switch_state() == "false")
    tap_switch()
    check("Shuffle switch turns on", switch_state() == "true")
    tap_label("Fit")
    check("Landscape option can be reached", tap_label("Landscape"))
    time.sleep(3)
    shot("10-settings-landscape")
    ok = False
    for _ in range(4):
        nodes = dump()
        size = screen(nodes)
        # The list may be scrolled, so accept any of the settings headings.
        if any(has_text(nodes, t) for t in ("Kiosk settings", "Shuffle", "Volume", "Orientation", "Admin PIN")):
            ok = size[0] > size[1]
            break
        time.sleep(2)
    check("Settings screen survives a rotation to landscape", ok)
    check("Settings scroll in landscape", tap_label("Portrait"))
    time.sleep(3)
    shot("10b-settings-portrait-again")
    tap_label("Fill")
    tap_label("Back to feed")
    time.sleep(4)
    c = colour(shot("11-back-to-feed"))
    check("Feed plays after leaving settings", c in MEDIA, c)

    # --- Persistence across a force-stop ---------------------------------------
    sh("am force-stop " + PKG)
    time.sleep(1)
    sh("am start -W -n %s/.MainActivity" % PKG)
    time.sleep(8)
    c = colour(shot("12-relaunch"))
    check("Feed plays after force-stop and relaunch", alive() and c in MEDIA, c)
    hold_corner()
    enter_pin("1234")
    shot("12b-settings-after-relaunch")
    check("Shuffle setting persisted across force-stop", switch_state() == "true")
    tap_switch()
    check("Shuffle switch turns off", switch_state() == "false")
    tap_label("Back to feed")
    time.sleep(4)
    c = colour(shot("13-shuffle-off"))
    check("Feed plays after turning shuffle off", c in MEDIA, c)

    # --- Interactive loop, then attract mode -----------------------------------
    seen = set()
    for i in range(5):
        seen.add(colour(shot("14-interactive-%d" % i)))
        time.sleep(2)
    check("Video loops while a guest is interacting", len(seen) == 1 and not any(s.startswith("o") or s == "none" for s in seen), sorted(seen))

    time.sleep(22)  # default idle timeout is 30 s; about 12 s already passed above
    seen = []
    for i in range(9):
        seen.append(colour(shot("15-attract-%d" % i)))
        time.sleep(2)
    check("Attract mode advances by itself after the idle timeout", len(set(seen)) >= 2, seen)

    sh("input tap 540 1300")  # pauses...
    time.sleep(0.5)
    sh("input tap 540 1300")  # ...and resumes; either way the guest is back
    time.sleep(1)
    seen = set()
    for i in range(6):
        seen.add(colour(shot("16-touch-stops-attract-%d" % i)))
        time.sleep(2)
    check("A touch stops attract mode", len(seen) == 1, sorted(seen))

    # --- Background and return ---------------------------------------------------
    sh("input keyevent 3")
    time.sleep(3)
    sh("am start -W -n %s/.MainActivity" % PKG)
    time.sleep(5)
    c = colour(shot("17-return-to-foreground"))
    check("Feed resumes after going to the background and back", alive() and c in MEDIA, c)

    # --- Logs ----------------------------------------------------------------
    log = adb("logcat", "-d", "-v", "time").stdout.decode(errors="replace")
    with open(os.path.join(OUT, "logcat-full.txt"), "w") as f:
        f.write(log)
    ours = [line for line in log.splitlines() if re.search(r"Kiosk|AndroidRuntime|ExoPlayerImplInternal", line)]
    with open(os.path.join(OUT, "logcat-app.txt"), "w") as f:
        f.write("\n".join(ours))
    check("No crash in logcat", "FATAL EXCEPTION" not in log)
    check("Corrupt video was logged as skipped", "Skipping unplayable file" in log and "2b.mp4" in log)
    check("Corrupt photo was logged as skipped", "4b.jpg" in log)
    mem = sh("dumpsys meminfo " + PKG)
    with open(os.path.join(OUT, "meminfo.txt"), "w") as f:
        f.write(mem)

    failed = [r for r in results if not r[1]]
    with open(os.path.join(OUT, "results.md"), "w") as f:
        f.write("# Smoke test: %d of %d checks passed\n\n" % (len(results) - len(failed), len(results)))
        for name, ok, detail in results:
            f.write("- %s %s%s\n" % ("PASS" if ok else "FAIL", name, (" (" + detail + ")") if detail else ""))
    return 1 if failed else 0


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    except Exception as e:  # noqa: BLE001
        import traceback
        traceback.print_exc()
        with open(os.path.join(OUT, "results.md"), "a") as f:
            f.write("\nScript error: %r\n" % (e,))
    sys.exit(code)
