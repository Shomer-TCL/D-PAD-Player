import pathlib
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

OUT = pathlib.Path("smoke-out")
UI = "/sdcard/shomer-e2e-window.xml"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, timeout=45,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout


def until(message, f, seconds=60):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        result = f()
        if result:
            return result
        time.sleep(0.6)
    # The artifact store is full, so print what is on screen instead of relying on window.xml.
    try:
        print("resumed:", [l.strip() for l in adb("shell", "dumpsys", "activity", "activities").splitlines()
                           if "ResumedActivity" in l][:1], flush=True)
        print("screen:", [(n.get("resource-id", "").rsplit("/", 1)[-1], text(n)[:40] or n.get("content-desc", "")[:40], n.get("focused"))
                          for n in ui().iter("node") if text(n) or n.get("content-desc") or n.get("resource-id")][:40],
              flush=True)
    except Exception as error:
        print("screen not readable:", error, flush=True)
    raise RuntimeError(f"Timed out: {message}")


def ui():
    adb("shell", "rm", "-f", UI)
    status = adb("shell", "uiautomator", "dump", UI, check=False)
    raw = adb("exec-out", "cat", UI, check=False)
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        if status.strip():
            print("uiautomator unavailable:", status.strip()[-220:], flush=True)
        return ET.Element("hierarchy")
    (OUT / "window.xml").write_text(raw, encoding="utf-8")
    return root


def key(*keys):
    for k in keys:
        adb("shell", "input", "keyevent", "KEYCODE_" + k)


def text(node):
    return node.get("text", "")


def text_visible(label):
    return any(text(n) == label for n in ui().iter("node"))


def tap_node(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds", "")))
    if x1 >= x2 or y1 >= y2:
        raise RuntimeError(f"No touch bounds for {n.attrib}")
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def launch(activity):
    key("WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    result = adb("shell", "am", "start", "-W", "-n", activity)
    if not re.search(r"(?m)^Status:\s+ok\s*$", result):
        raise RuntimeError(f"Activity did not start: {result}")


def scan_fixture(path, uri, projection, needle):
    # MediaProvider files rows under the real path; /sdcard is only a link to it.
    real = path.replace("/sdcard/", "/storage/emulated/0/", 1)
    adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
        "-d", "file://" + real)
    seen = {"tries": 0, "rows": ""}
    def media():
        seen["tries"] += 1
        if seen["tries"] % 15 == 0:
            # The scan request is sometimes dropped right after boot; ask again.
            adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                "-d", "file://" + real)
        if seen["tries"] % 40 == 20:
            # Rewriting the file in place makes MediaProvider scan it again when it is closed.
            adb("shell", "cp " + real + " /data/local/tmp/shomer-rescan && cat /data/local/tmp/shomer-rescan > " + real, check=False)
        response = adb("shell", "content", "query", "--uri", uri, "--projection", projection)
        seen["rows"] = [line for line in response.splitlines() if needle in line]
        # A pushed file shows up first as a bare row (is_music=NULL); wait for the scan to fill it.
        return next((line for line in seen["rows"] if "=NULL" not in line), None)
    try:
        return until("synthetic item indexed by MediaStore", media, seconds=120)
    except RuntimeError:
        print("MediaStore rows for the fixture:", seen["rows"], flush=True)
        raise


def check_crash(package):
    result = adb("logcat", "-b", "crash", "-d")
    if re.search(r"Process:\s+" + re.escape(package) + r"(?:[^a-zA-Z0-9_.]|$)", result):
        raise RuntimeError(f"{package} crashed:\n{result}")


import math
import struct
import tempfile
import wave

PACKAGE = "com.shomer.music"
FIXTURE = "shomer-e2e-tone"
FIXTURE_A = FIXTURE + "-a"
FIXTURE_B = FIXTURE + "-b"
STORE = "content://media/external/audio/media"


def music_session(state, fixture=FIXTURE):
    dump = adb("shell", "dumpsys", "media_session")
    # AOSP formats each session record with its own package and PlaybackState.
    blocks = re.split(r"(?m)(?=^\s*package=)", dump)
    return any(re.match(r"\s*package=" + re.escape(PACKAGE) + r"\s*(?:\r?\n|$)", b)
               and re.search(r"\bstate=PlaybackState\s*\{?\s*state=" + str(state) + r"\b", b)
               and fixture.lower() in b.lower() for b in blocks)


def paused_session_position(fixture=FIXTURE):
    dump = adb("shell", "dumpsys", "media_session")
    for block in re.split(r"(?m)(?=^\s*package=)", dump):
        if not re.match(r"\s*package=" + re.escape(PACKAGE) + r"\s*(?:\r?\n|$)", block):
            continue
        if fixture.lower() not in block.lower():
            continue
        position = re.search(r"\bstate=PlaybackState\s*\{?\s*state=2\b[^\n]*?\bposition=(\d+)", block)
        if position:
            return int(position.group(1))
    return None


def migrations():
    tests = list(pathlib.Path("app/build/outputs/apk/androidTest/debug").glob("*.apk"))
    if len(tests) != 1:
        raise RuntimeError(f"Expected one instrumentation APK: {tests}")
    adb("install", "-t", str(tests[0]))
    migrations = adb("shell", "am", "instrument", "-w", "-e", "class",
                     "com.example.dpadplayer.db.MigrationTest",
                     PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner")
    (OUT / "room-migrations.txt").write_text(migrations, encoding="utf-8")
    if "OK (3 tests)" not in migrations or "FAILURES" in migrations:
        raise RuntimeError("The three historical Room migration tests did not pass")
    check_crash(PACKAGE)
    print("PASS: all three historical Room migrations.")

def by_id(name, root=None):
    if root is None:
        root = ui()
    return [n for n in root.iter("node") if n.get("resource-id", "").endswith("/" + name)]


def label(name, value):
    return any(text(n) == value for n in by_id(name))


def assert_native_geometry():
    root = ui()
    for name in ("soft_left", "soft_center", "soft_right", "tv_title", "tv_position",
                 "tv_duration", "player_dpad_diamond", "btn_prev", "btn_play", "btn_next",
                 "btn_volume_up", "btn_volume_down", "tv_prev_hint", "tv_next_hint"):
        matches = by_id(name, root)
        assert matches, f"Missing/wrapped out of the player: {name}"
        bounds = list(map(int, re.findall(r"\d+", matches[0].get("bounds", ""))))
        assert len(bounds) == 4 and 0 <= bounds[0] < bounds[2] <= 240 and 0 <= bounds[1] < bounds[3] <= 320, (name, bounds)
        if name in ("btn_prev", "btn_play", "btn_next", "btn_volume_up", "btn_volume_down"):
            assert matches[0].get("focusable") == "false", (name, matches[0].attrib)
    assert any(n.get("focused") == "true" for n in by_id("player_surface", root)), "Diamond must be a single keypad surface"
    assert any("Hold" in text(n) for n in by_id("tv_prev_hint", root))
    assert any("Hold" in text(n) for n in by_id("tv_next_hint", root))


def media_volume():
    # The Android 11 default image may omit the old /system/bin/media wrapper.
    # Read the actual stream using MediaSession's shell command or AudioService dump.
    result = adb("shell", "cmd", "media_session", "volume", "--stream", "3", "--get", check=False)
    match = re.search(r"volume is\s+(\d+)\s+in range\s+\[(\d+)\.\.(\d+)\]", result, re.I)
    if match:
        return tuple(map(int, match.groups()))
    dump = adb("shell", "dumpsys", "audio")
    music = re.search(r"(?ms)^[ \t]*-\s*STREAM_MUSIC\b.*?(?=^[ \t]*-\s*STREAM_|\Z)", dump)
    if music:
        block = music.group(0)
        low = re.search(r"(?m)^\s*Min:\s*(\d+)", block)
        high = re.search(r"(?m)^\s*Max:\s*(\d+)", block)
        current = re.search(r"(?m)^\s*Current:\s*(.+)$", block)
        devices = re.search(r"(?m)^\s*Devices:\s*(.+)$", block)
        if low and high and current:
            indices = {device.strip().lower(): int(index) for device, index in
                       re.findall(r"\(([^)]+)\)\s*:\s*(\d+)", current.group(1))}
            device = devices.group(1).strip().lower() if devices else "speaker"
            for name in (device, "speaker", "default"):
                if name in indices:
                    return indices[name], int(low.group(1)), int(high.group(1))
    raise RuntimeError("Unable to read actual music stream volume: " + result +
                       "\nSTREAM_MUSIC dump:\n" + (music.group(0)[:1600] if music else "not found"))


def player_journey():
    # UIAutomator dump waits for an idle second; prove playing controls with the
    # media session and visual labels/geometry while the real player is paused.
    key("MEDIA_PLAY_PAUSE")
    until("initial A playback paused", lambda: music_session(2, FIXTURE_A), seconds=12)
    key("SOFT_RIGHT")
    until("home Player softkey", lambda: label("soft_right", "Player"))
    key("SOFT_RIGHT")
    until("actual paused player screen", lambda:
          label("soft_right", "Queue") and bool(by_id("player_surface")) and
          any(FIXTURE_A in text(n).lower() for n in by_id("tv_title")))
    until("paused player center displays Play", lambda: label("soft_center", "Play"))
    assert_native_geometry()
    key("DPAD_CENTER")
    until("resume by physical OK", lambda: music_session(3, FIXTURE_A), seconds=12)
    key("DPAD_CENTER")
    until("pause by physical OK", lambda: music_session(2, FIXTURE_A), seconds=12)
    until("center displays Play", lambda: label("soft_center", "Play"))
    adb("shell", "input", "keyevent", "--longpress", "KEYCODE_DPAD_CENTER")
    until("held OK resumes once", lambda: music_session(3, FIXTURE_A), seconds=12)
    key("DPAD_CENTER")
    until("short OK pauses again", lambda: music_session(2, FIXTURE_A), seconds=12)

    def seconds_at_cursor():
        labels = by_id("tv_position")
        if not labels or ":" not in text(labels[0]):
            return -1
        minutes, seconds = map(int, text(labels[0]).split(":"))
        return minutes * 60 + seconds

    def position(fixture):
        return until("paused media position for " + fixture, lambda:
                     ([p] if (p := paused_session_position(fixture)) is not None else []))[0]

    def held_seek(direction, fixture, before, delta):
        adb("shell", "input", "keyevent", "--longpress", "KEYCODE_DPAD_" + direction)
        after = until("held " + direction + " seeks without changing track", lambda:
                      ([p] if (p := paused_session_position(fixture)) is not None and
                        abs(p - max(0, before + delta)) <= 100 else []))[0]
        until("UI timestamp matches held seek", lambda: seconds_at_cursor() == after // 1000)
        assert music_session(2, fixture)
        return after

    before = position(FIXTURE_A)
    until("UI reflects exact paused media position", lambda: seconds_at_cursor() == before // 1000)
    after = held_seek("RIGHT", FIXTURE_A, before, 15000)
    held_seek("LEFT", FIXTURE_A, after, -15000)

    # Short Right must advance to B, not seek. Holding Right on B must seek in
    # B; short Left at a later position restarts B, and a second short Left
    # near zero goes to A. Each transition is verified against the real session.
    key("DPAD_RIGHT")
    until("short Right plays next synthetic B", lambda: music_session(3, FIXTURE_B), seconds=12)
    key("DPAD_CENTER")
    until("B paused", lambda: music_session(2, FIXTURE_B), seconds=12)
    held_seek("RIGHT", FIXTURE_B, position(FIXTURE_B), 15000)
    key("DPAD_LEFT")
    until("short Left restarts current paused B", lambda:
          (p is not None and p <= 100) if (p := paused_session_position(FIXTURE_B)) is not None else False)
    until("restart B displays 0:00", lambda: seconds_at_cursor() == 0)
    key("DPAD_LEFT")
    until("short Left near beginning plays previous A", lambda: music_session(3, FIXTURE_A), seconds=12)
    key("DPAD_CENTER")
    until("previous A paused", lambda: music_session(2, FIXTURE_A), seconds=12)

    volume, low, high = media_volume()
    if volume < high:
        key("DPAD_UP")
        until("Up raises media stream volume", lambda: media_volume()[0] == volume + 1, seconds=12)
        key("DPAD_DOWN")
    else:
        assert volume > low
        key("DPAD_DOWN")
        until("Down lowers media stream volume", lambda: media_volume()[0] == volume - 1, seconds=12)
        key("DPAD_UP")
    until("opposite direction restores original media volume", lambda: media_volume()[0] == volume, seconds=12)
    key("SOFT_LEFT")
    until("actual Options dialog opened", lambda: text_visible("View queue"))
    key("BACK")
    until("Options closed and player remains paused", lambda: label("soft_center", "Play"))
    assert music_session(2, FIXTURE_A)
    key("SOFT_RIGHT")
    until("queue entered", lambda: label("soft_right", "Back") and bool(by_id("recycler_queue")))
    key("SOFT_RIGHT")
    until("queue softkey restored on return", lambda: label("soft_right", "Queue"))
    key("MEDIA_PLAY_PAUSE")
    until("media key resumes", lambda: music_session(3, FIXTURE_A), seconds=12)
    key("MEDIA_PLAY_PAUSE")
    until("the same media session paused by media key", lambda: music_session(2, FIXTURE_A), seconds=12)
    assert_native_geometry()
    print("PASS: 240x320 single diamond, softkeys, OK, held exact seek, short next/restart/previous across two synthetic tracks, volume, options and queue return.", flush=True)


def playback():
    adb("shell", "wm", "size", "240x320")
    adb("shell", "wm", "density", "160")
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "pm", "grant", PACKAGE, "android.permission.READ_EXTERNAL_STORAGE")
    with tempfile.TemporaryDirectory() as directory:
        rate = 16000
        adb("shell", "mkdir", "-p", "/sdcard/Music")
        for name, cycle in ((FIXTURE_A, 40), (FIXTURE_B, 50)):
            local = pathlib.Path(directory, name + ".wav")
            period = b"".join(struct.pack("<h", int(300 * math.sin(2 * math.pi * i / cycle))) for i in range(cycle))
            with wave.open(str(local), "wb") as wav:
                wav.setparams((1, 2, rate, 0, "NONE", "not compressed"))
                wav.writeframes(period * (rate * 120 // cycle))
            phone = "/sdcard/Music/" + local.name
            adb("push", str(local), phone)
            row = scan_fixture(phone, STORE, "_id:_display_name:is_music", local.name)
            if not re.search(r"\bis_music=1\b", row):
                raise RuntimeError(f"MediaStore did not classify the fixture as music: {row}")

    adb("logcat", "-c")
    launch(PACKAGE + "/com.example.dpadplayer.MainActivity")
    # A list, not the bare node: an ElementTree node with no children counts as false.
    until("Songs is focused at cold launch",
          lambda: [n for n in by_id("clickable_item") if
                   n.get("content-desc") == "Songs" and n.get("focused") == "true"])
    # One real physical key pair selects Songs even after a touch-mode startup.
    key("DPAD_CENTER")
    until("both synthetic tracks are in the Songs list",
          lambda: all(any(name in text(n).lower() for n in by_id("tv_item_title", root))
                      for name in (FIXTURE_A, FIXTURE_B)) if (root := ui()) is not None else False)
    # Songs gives the first track focus after its list loads. Activate through a real key pair.
    key("DPAD_CENTER")
    for attempt in range(3):
        try:
            until("the app media session playing synthetic A", lambda: music_session(3, FIXTURE_A), seconds=8 if attempt < 2 else 18)
            break
        except RuntimeError:
            if attempt == 2:
                raise
            # Show where the D-pad focus is, then move it down onto the track and press OK again.
            print("focused:", [(n.get("resource-id", "").rsplit("/", 1)[-1], text(n)[:40], n.get("class", "").rsplit(".", 1)[-1])
                               for n in ui().iter("node") if n.get("focused") == "true"], flush=True)
            key("DPAD_DOWN", "DPAD_CENTER")
    player_journey()
    check_crash(PACKAGE)
    print("PASS: indexed two synthetic WAVs, opened Songs and player entirely via keypad.")


def main():
    part = os.environ.get("SHOMER_E2E_PART", "all")
    if part not in ("all", "migrations", "playback"):
        raise RuntimeError(f"Unknown mandatory E2E part: {part}")
    # Both groups use the exact same debug APK on their own fresh emulator.
    adb("install", "app/build/outputs/apk/debug/dpadmp3.apk")
    if part in ("all", "migrations"):
        migrations()
    if part in ("all", "playback"):
        playback()


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    try:
        main()
    except Exception:
        try:
            (OUT / "logcat.txt").write_text(adb("logcat", "-d", check=False), encoding="utf-8")
        except (OSError, subprocess.TimeoutExpired):
            pass
        raise
