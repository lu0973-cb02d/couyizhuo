#!/usr/bin/env python3
"""Record and verify public Android photo-editor interactions from the observed framebuffer."""
import argparse
import hashlib
import json
from pathlib import Path
from xml.etree import ElementTree as ET
import re
import runpy
import subprocess
import tempfile
import time

from PIL import Image

regression = runpy.run_path(str(Path(__file__).with_name("android-profile-photo.py")))
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", required=True)
parser.add_argument("--user", required=True, type=int, help="already prepared disposable work profile")
parser.add_argument("--output", required=True, type=Path)
actions = parser.add_subparsers(dest="action", required=True)
prepare = actions.add_parser("prepare")
prepare.add_argument("apk", type=Path)
for name, coordinates in (("frame", 0), ("tap", 2), ("swipe", 4), ("back", 0)):
    action = actions.add_parser(name)
    action.add_argument("frame", help="name for the actual screenshot after the action")
    if coordinates:
        action.add_argument("coordinates", type=int, nargs=coordinates)
store = actions.add_parser("stored")
store.add_argument("when", choices=["before", "after"])
nickname = actions.add_parser("nickname")
nickname.add_argument("coordinates", type=int, nargs=4, help="observed nickname field and Save button centers")
verify = actions.add_parser("verify")
verify.add_argument("region", type=int, nargs=4, help="central interior rectangle of the observed crop preview")
a = parser.parse_args()
if a.user <= 0:
    parser.error("specify a disposable work profile")
a.output.mkdir(parents=True, exist_ok=True)
phone = regression["PhotoPhone"](a.serial, a.output, regression["PACKAGE"])
package = regression["PACKAGE"]
summary = a.output / "photo-result.json"


def installed():
    path = phone.shell("pm", "path", package).splitlines()[0].removeprefix("package:")
    return phone.shell("sha256sum", path).split()[0]


def frame(name):
    if not re.fullmatch(r"[\w-]+", name):
        raise ValueError("invalid frame name")
    path = a.output / (name + ".png")
    path.unlink(missing_ok=True)
    if a.serial.startswith("emulator-"):
        try:
            phone.call("emu", "screenrecord", "screenshot", str(path.resolve()), timeout=12)
        except (OSError, subprocess.SubprocessError):
            pass
    if not path.is_file():
        phone.capture(name)
    with Image.open(path) as image:
        report["frames"][name] = {"pixels": image.size}


if a.action == "prepare":
    checksum = installed()
    if checksum != hashlib.sha256(a.apk.read_bytes()).hexdigest():
        raise AssertionError("installed production APK differs from the provided release")
    picker = phone.shell("cmd", "package", "resolve-activity", "--brief", "--user", a.user,
                         "-a", "android.intent.action.OPEN_DOCUMENT", "-c", "android.intent.category.OPENABLE",
                         "-t", "image/png").splitlines()[-1]
    if "documentsui/" not in picker.lower():
        raise AssertionError(picker)
    report = {"package": package, "apk": a.apk.name, "apk_sha256": checksum, "serial": a.serial,
              "android_user": a.user, "api": phone.shell("getprop", "ro.build.version.sdk"),
              "screen": phone.screen(), "picker": picker, "frames": {}, "events": [], "photo_passed": False}
    with tempfile.TemporaryDirectory() as temp:
        for filename, color in (("a-reference.png", 15), ("b-candidate.png", 140)):
            regression["put_image"](phone, str(a.user), Path(temp), filename, color)
    phone.shell("am", "start", "--user", a.user, "-n", regression["ACTIVITY"])
    regression["wait_for_profile_activity"](phone, str(a.user))
    time.sleep(.8)
    frame("00-home")
else:
    report = json.loads(summary.read_text())
    if (report["serial"], report["android_user"]) != (a.serial, a.user):
        raise AssertionError("the supplied test profile differs from the original session")
    if a.action in ("frame", "tap", "swipe", "back"):
        if a.action == "tap":
            phone.tap(*a.coordinates)
        if a.action == "swipe":
            phone.swipe(*a.coordinates, 420)
        if a.action == "back":
            phone.shell("input", "keyevent", "KEYCODE_BACK")
        time.sleep(.8)
        frame(a.frame)
        report["events"].append({"action": a.action, "frame": a.frame, "coordinates": getattr(a, "coordinates", [])})
    elif a.action == "stored":
        report[a.when] = regression["stored_photo"](phone, str(a.user))
    elif a.action == "nickname":
        if not report.get("photo_passed"):
            raise AssertionError("finish the two photo Back checks first")
        x, y, save_x, save_y = a.coordinates
        phone.tap(x, y)
        phone.shell("input", "keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * 24))
        letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        phone.shell("input", "text", letters)
        if "mInputShown=true" in phone.shell("dumpsys", "input_method"):
            phone.back()
        time.sleep(.6)
        frame("06-nickname-input")
        phone.tap(save_x, save_y)
        until = time.monotonic() + 12
        saved = ""
        while time.monotonic() < until:
            raw = phone.call("exec-out", "su", "0", "cat",
                             f"/data/user/{a.user}/{package}/shared_prefs/kboard.settings.xml")
            saved = ET.fromstring(raw).findtext("string[@name='nickname']")
            if saved == letters[:24]:
                break
            time.sleep(.35)
        if saved != letters[:24]:
            raise AssertionError("the stored value must equal the 24-unit editor prefix")
        report["nickname"] = {"typed": letters, "saved": saved, "coordinates": a.coordinates}
        frame("07-nickname-saved")
        print("PASS real profile saved the first 24 of 26 entered ASCII letters")
    else:
        expected = [("back", "04-system-back"), ("back", "05-cancelled")]
        recorded = [(e["action"], e["frame"]) for e in report["events"] if e["action"] == "back"]
        if recorded[-2:] != expected or installed() != report["apk_sha256"]:
            raise AssertionError("two system Back events and the installed signed APK must match")
        read = lambda name: Image.open(a.output / (name + ".png")).convert("RGB")
        if not (0 <= a.region[0] < a.region[2] <= report["screen"][0]
                and 0 <= a.region[1] < a.region[3] <= report["screen"][1]):
            raise ValueError("crop rectangle must be inside the framebuffer")
        preview = lambda name: read(name).crop(tuple(a.region)).resize((64, 64))
        if "before" not in report or report.get("after") != report["before"]:
            raise AssertionError("previous photo, encoded avatar, or saved adjustments changed")
        report["preview_sample"] = a.region
        report["candidate_vs_reference_mean_rgb"] = regression["difference"](preview("reference-crop"), preview("01-candidate"))
        report["crop_change_mean_rgb"] = regression["difference"](preview("01-candidate"), preview("02-edited-crop"))
        report["returned_crop_mean_rgb"] = regression["difference"](preview("02-edited-crop"), preview("04-system-back"))
        report["adjust_to_crop_mean_rgb"] = regression["difference"](read("03-adjustments"), read("04-system-back"))
        report["crop_to_profile_mean_rgb"] = regression["difference"](read("04-system-back"), read("05-cancelled"))
        if (report["candidate_vs_reference_mean_rgb"] <= 15 or report["crop_change_mean_rgb"] <= 6
                or report["returned_crop_mean_rgb"] > 1.5
                or min(report["adjust_to_crop_mean_rgb"], report["crop_to_profile_mean_rgb"]) <= 8):
            raise AssertionError("crop change or recorded screen transitions did not match")
        report["passed"] = report["photo_passed"] = True
        print("PASS signed APK, system Back twice, crop pixels and saved photo, original and recipe")
summary.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
