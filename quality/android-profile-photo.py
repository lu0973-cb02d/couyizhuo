#!/usr/bin/env python3
"""Check photo cancellation on an installed signed APK using Android's document picker and Back key."""
import argparse
import base64
import hashlib
import json
import re
import runpy
import signal
import subprocess
import tempfile
import time
import uuid
from contextlib import nullcontext
from pathlib import Path
from xml.etree import ElementTree as ET

from PIL import Image, ImageChops, ImageStat

layout = runpy.run_path(str(Path(__file__).with_name("android-narrow-layout.py")))
PACKAGE, ACTIVITY = layout["PACKAGE"], layout["ACTIVITY"]
CROP = "裁切预览，拖动可移动图片"


class PhotoPhone(layout["Phone"]):
    def call(self, *args, timeout=35):
        if args and args[0] == "exec-out" and len(args) > 1 and ".ack" in args[1]:
            timeout = max(timeout, 42)
        return super().call(*args, timeout=timeout)

    def probe_command(self, action="", read_xml=False):
        try:
            data = super().probe_command(action, read_xml)
        except (OSError, subprocess.SubprocessError) as exc:
            if read_xml and self.probe is not None and self.probe.poll() is None:
                raise ValueError("The active accessibility query is still settling") from exc
            raise
        if read_xml and b"</hierarchy>" not in data and self.probe is not None and self.probe.poll() is None:
            raise ValueError("The active window is changing")
        return data


class PhotoUi(layout["Layout"]):
    def update(self):
        # Android 9's UIAutomator can lose an accessibility child while DocumentsUI closes.
        if self.phone.probe is not None and self.phone.probe.poll() is not None:
            self.phone.stop_probe()
        try:
            self.phone.nodes()
        except subprocess.CalledProcessError as exc:
            raise ValueError("Android is changing the active accessibility window") from exc
        self.xml = (self.phone.folder / "current.xml").read_bytes()
        self.root = ET.fromstring(self.xml)
        self.parents = {child: parent for parent in self.root.iter() for child in parent}


def put_image(phone, user, scratch, filename, color):
    local = scratch / filename
    image = Image.new("RGB", (300, 190))
    image.putdata([((x + color) % 256, y, (x // 32 * 90 + y // 24 * 60) % 256)
                   for y in range(image.height) for x in range(image.width)])
    image.save(local)
    stage = "/data/local/tmp/" + filename
    folder = f"/data/media/{user}/Download"
    phone.call("push", str(local), stage)
    try:
        phone.shell("su", "0", "mkdir", "-p", folder)
        phone.shell("su", "0", "chown", "media_rw:media_rw", folder)
        phone.shell("su", "0", "cp", stage, folder + "/" + filename)
        phone.shell("su", "0", "chown", "media_rw:media_rw", folder + "/" + filename)
        phone.shell("su", "0", "chmod", "664", folder + "/" + filename)
        phone.shell("am", "broadcast", "--user", user, "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                    "-d", f"file:///storage/emulated/{user}/Download/{filename}")
    finally:
        phone.shell("rm", "-f", stage)


def pick(phone, ui, filename):
    ui.tap("选择图片", scroll=True)
    until = time.monotonic() + 90
    opened_drawer = False
    entered_downloads = False
    tries = 0
    while time.monotonic() < until:
        try:
            nodes = phone.nodes()
        except (ValueError, ET.ParseError, subprocess.TimeoutExpired):
            continue
        documents = [n for n in nodes if "documentsui" in n.get("package", "").lower()]
        def labels(n):
            return [n.get("text", ""), n.get("content-desc", "")]
        def tap_node(n):
            x, y, r, b = phone.bounds(n)
            phone.tap((x+r)//2, (y+b)//2)
        file_node = next((n for n in documents if any(filename in s or s == Path(filename).stem
                                                    for s in labels(n))), None)
        if file_node:
            tap_node(file_node)
            time.sleep(.45)
            ui.wait(["裁切头像", CROP])
            return
        drawer = next((n for n in documents if any(s.lower() in {
            "show roots", "open navigation drawer", "显示根目录", "打开导航抽屉", "显示根位置"
        } for s in labels(n))), None)
        if tries >= 2 and drawer and not opened_drawer:
            tap_node(drawer)
            opened_drawer = True
        elif opened_drawer and not entered_downloads:
            downloads = next((n for n in documents if any(s in {"Downloads", "下载", "下载内容"}
                                                         for s in labels(n))), None)
            if downloads:
                tap_node(downloads)
                entered_downloads = True
        tries += 1
        time.sleep(.35)
    raise AssertionError("Android's document picker did not offer " + filename)


def stored_photo(phone, user):
    root = f"/data/user/{user}/{PACKAGE}"
    raw = phone.call("exec-out", "su", "0", "cat", root + "/shared_prefs/kboard.settings.xml")
    prefs = {entry.get("name"): entry.text for entry in ET.fromstring(raw)}
    version = prefs["image.AVATAR"]
    if not re.fullmatch("[a-f0-9-]{36}", version) or not prefs["avatar"].startswith("j"):
        raise AssertionError("Custom avatar did not persist")
    jpg = base64.b64decode(prefs["avatar"][1:], validate=True)
    digest = phone.shell("su", "0", "sha256sum", root + "/files/board-art/avatar-" + version + "-source.jpg")
    if not re.fullmatch("[a-f0-9]{64}", digest.split()[0]):
        raise AssertionError("Cannot digest the saved source image")
    return {"version": version, "jpeg_sha256": hashlib.sha256(jpg).hexdigest(),
            "source_sha256": digest.split()[0], "recipe": prefs["recipe.AVATAR"]}


def capture(ui, name, labels):
    ui.wait(labels)
    (ui.folder / (name + ".xml")).write_bytes(ui.xml)
    ui.phone.capture(name)
    with Image.open(ui.folder / (name + ".png")) as raw:
        scale = min(raw.width / ui.width, raw.height / ui.height)
        width, height = round(ui.width * scale), round(ui.height * scale)
        x, y = (raw.width-width)//2, (raw.height-height)//2
        view = raw.convert("RGB").crop((x, y, x+width, y+height)).resize((ui.width, ui.height))
        ui.report["frames"][name] = {"pixels": raw.size, "app_area_in_frame": [x, y, x+width, y+height]}
    for label in labels:
        lo, hi = view.crop(ui.bounds(ui.element(label))).convert("L").getextrema()
        if hi - lo < 20:
            raise AssertionError("Blank screenshot region for " + label)
    return view


def crop_pixels(ui, name):
    frame = capture(ui, name, ["裁切头像", CROP])
    x, y, r, b = ui.bounds(ui.element(CROP))
    w, h = (r-x)//4, (b-y)//4
    return frame.crop((x+w, y+h, r-w, b-h)).resize((64, 64))


def difference(a, b):
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3


def wait_for_profile_activity(phone, user):
    deadline = time.monotonic() + 75
    resumed = re.compile(r"(?:mResumedActivity|topResumedActivity)\s*[:=].*\bu" + user
                         + r"\s+" + re.escape(PACKAGE) + r"/")
    while time.monotonic() < deadline:
        if resumed.search(phone.shell("dumpsys", "activity", "activities")):
            return
        time.sleep(.6)
    raise AssertionError("The test profile did not bring its own activity to the foreground")


def check_nickname(phone, ui, user, report):
    field = ui.target(ui.wait(["昵称"], scroll=True)[0])
    x, y, _, b = ui.bounds(field)
    phone.tap(x + round(25 * ui.density), (y+b)//2)
    phone.shell("input", "keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * 24))
    typed = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    phone.shell("input", "text", typed)
    ui.wait([typed[:24]])
    if "mInputShown=true" in phone.shell("dumpsys", "input_method"):
        phone.back()
    ui.tap("保存")
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        raw = phone.call("exec-out", "su", "0", "cat",
                         f"/data/user/{user}/{PACKAGE}/shared_prefs/kboard.settings.xml")
        try:
            saved = ET.fromstring(raw).findtext("string[@name='nickname']")
        except ET.ParseError:
            saved = None
        if saved == typed[:24]:
            report["nickname"] = typed[:24]
            return
        time.sleep(.4)
    raise AssertionError("Saved nickname differs from the editor's 24-unit value")


def check_photo(phone, ui, user, scratch, report):
    token = uuid.uuid4().hex[:8]
    old, new = "kboard-old-" + token + ".png", "kboard-new-" + token + ".png"
    picker = phone.shell("cmd", "package", "resolve-activity", "--brief", "--user", user,
                         "-a", "android.intent.action.OPEN_DOCUMENT", "-c", "android.intent.category.OPENABLE",
                         "-t", "image/png")
    if "documentsui/" not in picker.lower():
        raise AssertionError("The test profile has no active system document picker: " + picker)
    report["picker"] = picker.splitlines()[-1]
    put_image(phone, user, scratch, old, 15)
    put_image(phone, user, scratch, new, 140)
    phone.shell("am", "start", "--user", user, "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n", ACTIVITY)
    wait_for_profile_activity(phone, user)
    ui.tap("个人资料与设置", scroll=True)
    ui.tap("编辑资料", scroll=True)
    print("Saving the reference photo through Android's document picker", flush=True)
    pick(phone, ui, old)
    ui.tap("下一步")
    ui.wait(["调节头像", "调节预览"])
    wait_for_profile_activity(phone, user)
    ui.tap("使用图片")
    ui.wait(["编辑图片"], scroll=True, controls=True)
    report["before"] = stored_photo(phone, user)
    print("Editing a second photo before pressing Back twice", flush=True)
    pick(phone, ui, new)
    initial = crop_pixels(ui, "01-candidate")
    ui.tap("旋转 90°")
    x, y, r, b = phone.wait("缩放")
    phone.tap(x + (r-x)*3//4, (y+b)//2)
    adjusted = crop_pixels(ui, "02-edited-crop")
    report["crop_change_mean_rgb"] = difference(initial, adjusted)
    if report["crop_change_mean_rgb"] <= 6:
        raise AssertionError("Rotation and zoom did not change the crop preview")
    ui.tap("下一步")
    ui.wait(["调节头像", "调节预览"])
    slider = next(n for n in phone.nodes() if n.get("content-desc") == "明度")
    x, y, r, b = phone.bounds(slider)
    phone.tap(x + (r-x)*3//4, (y+b)//2)
    capture(ui, "03-adjustments", ["调节头像", "调节预览"])
    phone.shell("input", "keyevent", "KEYCODE_BACK")
    returned = crop_pixels(ui, "04-system-back")
    report["returned_crop_mean_rgb"] = difference(adjusted, returned)
    if report["returned_crop_mean_rgb"] > 1.5:
        raise AssertionError("The first Back changed the crop pixels")
    phone.shell("input", "keyevent", "KEYCODE_BACK")
    ui.wait(["编辑图片"], scroll=True, controls=True)
    capture(ui, "05-cancelled", ["编辑图片"])
    report["after"] = stored_photo(phone, user)
    if report["before"] != report["after"]:
        raise AssertionError("Cancel modified the original photo, thumbnail, or saved recipe")
    report["photo_passed"] = True
    print("PASS signed APK, system document picker, two Back key presses, retained crop and original photo", flush=True)
    check_nickname(phone, ui, user, report)
    print("PASS 26 typed letters display and save as the original 24-letter prefix", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--probe-jar", type=Path)
    parser.add_argument("--user", type=int, help="an already prepared disposable secondary or work profile ID")
    args = parser.parse_args()
    if args.user is not None and args.user <= 0:
        parser.error("--user must identify a disposable secondary or work profile")
    args.output.mkdir(parents=True, exist_ok=True)
    phone = PhotoPhone(args.serial, args.output, PACKAGE)
    installed = phone.shell("pm", "path", PACKAGE).splitlines()[0].removeprefix("package:")
    sha = phone.shell("sha256sum", installed).split()[0]
    if sha != hashlib.sha256(args.apk.read_bytes()).hexdigest():
        raise AssertionError("Installed APK digest differs from the supplied release")
    report = {"package": PACKAGE, "apk_sha256": sha, "serial": args.serial,
              "api": phone.shell("getprop", "ro.build.version.sdk"), "frames": {}}
    def stop_run(signum, frame):
        raise TimeoutError("Photo QA exceeded the allotted device time")
    signal.signal(signal.SIGTERM, stop_run)
    try:
        users = nullcontext(str(args.user)) if args.user is not None else layout["temporary_user"](phone)
        with tempfile.TemporaryDirectory() as scratch, users as user:
            report["android_user"] = user
            try:
                if args.probe_jar:
                    phone.start_probe(args.probe_jar)
                density = int(re.findall(r": (\d+)", phone.shell("wm", "density"))[-1]) / 160
                ui = PhotoUi(phone, density, args.output, report)
                check_photo(phone, ui, user, Path(scratch), report)
                report["passed"] = True
            except Exception:
                try:
                    phone.capture("failure")
                except (OSError, RuntimeError, subprocess.SubprocessError):
                    pass
                raise
            finally:
                phone.stop_probe()
    except Exception as exc:
        report["failure"] = str(exc)
        raise
    finally:
        (args.output / "photo-result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
