#!/usr/bin/env python3
"""Exercise Home → Nearby → rapid Android Back on an installed release. Requires Pillow and adb.

Run on an idle test device with the app's page animations enabled. The temporary system
animator scale makes the 75 ms outgoing screen observable. No app data is cleared.
"""
import argparse
from collections import Counter
import importlib.util
import json
from pathlib import Path
import shutil
import tempfile
import time
import uuid

from PIL import Image


def fit_departing_home(reference, midway, tap_y):
    """Estimate a global fade and upward translation using unchanged Home landmarks."""
    if reference.size != midway.size:
        raise AssertionError("Screen size changed during input")
    w, h = reference.size
    ref, mid = reference.load(), midway.load()
    step = max(3, w // 80)
    points = [(x, y) for y in range(h // 10, h * 9 // 10, step)
              if abs(y - tap_y) > h // 12 for x in range(w // 20, w * 19 // 20, step)]
    ground = Counter(ref[x, y] for x, y in points).most_common(1)[0][0]
    samples = [(x, y, tuple(c - b for c, b in zip(ref[x, y], ground))) for x, y in points
               if sum(abs(c - b) for c, b in zip(ref[x, y], ground)) > 90]
    if len(samples) < 100:
        raise AssertionError("Too few visible Home landmarks to identify the outgoing frame")
    energy = sum(sum(v * v for v in rgb) for _, _, rgb in samples)
    best = None
    for dy in range(-min(h // 12, max(12, w // 36)), 1):
        product = observed = 0
        for x, y, rgb in samples:
            pixel = mid[x, y + dy]
            for a, b, base in zip(rgb, pixel, ground):
                delta = b - base
                product += a * delta
                observed += delta * delta
        alpha = product / energy
        error = max(0., observed / energy - alpha * alpha) ** .5
        if best is None or error < best[0]:
            best = error, alpha, dy
    return dict(residual=round(best[0], 4), opacity=round(best[1], 4), shift_px=best[2], samples=len(samples))


def new_phone(args):
    spec = importlib.util.spec_from_file_location("board_audit", Path(__file__).with_name("android-board-audit.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    phone = module.Phone(args.serial, args.output, "com.kc.board.android")
    phone.adb = [args.adb, "-s", args.serial]
    return phone


def run(args):
    phone = new_phone(args)
    out = phone.folder
    tag = "/data/local/tmp/kboard-nav-" + uuid.uuid4().hex
    scale = phone.shell("settings", "get", "global", "animator_duration_scale")
    stretched = 20
    changed = False
    with tempfile.TemporaryDirectory() as tmp:
        files = Path(tmp)
        try:
            if args.probe_jar:
                phone.start_probe(args.probe_jar)
            phone.shell("am", "start", "-W", "-n", phone.package + "/com.kc.board.MainActivity")
            phone.click("联机对局", scroll=True)
            phone.wait("蓝牙")
            phone.back()
            phone.wait("聚会记分", scroll=True)
            phone.shell("settings", "put", "global", "animator_duration_scale", stretched)
            changed = True
            if float(phone.shell("settings", "get", "global", "animator_duration_scale")) != stretched:
                raise AssertionError("System animator scale was not applied")
            # Let a prior normal navigation finish before saving the reference frame.
            time.sleep(3)
            capture = files / "capture.sh"
            capture.write_text(
                'read stamp rest < /proc/uptime\n'
                'echo "$1 $stamp" >> ' + tag + '.time\n'
                'if [ "$1" = mid ]; then screencap -p ' + tag + '.png; fi\n',
                encoding="ascii")
            phone.call("push", str(capture), tag + ".sh")
            for attempt, pause in enumerate((350, 550, 200), 1):
                left, top, right, bottom = phone.wait("联机对局", scroll=True)
                x, y = (left + right) // 2, (top + bottom) // 2
                phone.capture("home-reference")
                shutil.copyfile(out / "current.xml", out / "home-reference.xml")
                script = files / "gesture.monkey"
                script.write_text(
                    "type= raw events\ncount= 1\nspeed= 1.0\nstart data >>\n"
                    f"RunCmd(sh {tag}.sh begin)\nTap({x},{y},25)\nUserWait({pause})\n"
                    f"RunCmd(sh {tag}.sh mid)\nDispatchPress(KEYCODE_BACK)\nRunCmd(sh {tag}.sh end)\n",
                    encoding="ascii")
                phone.call("push", str(script), tag + ".monkey")
                phone.shell("rm", "-f", tag + ".time", tag + ".png")
                raw = phone.call("shell", "monkey", "-f", tag + ".monkey", "1", timeout=60)
                (out / f"attempt-{attempt}-monkey.txt").write_bytes(raw)
                stamps = dict(line.split() for line in phone.shell("cat", tag + ".time").splitlines())
                elapsed = round((float(stamps["end"]) - float(stamps["begin"])) * 1000)
                middle = out / f"attempt-{attempt}-before-back.png"
                phone.call("pull", tag + ".png", str(middle))
                # Back must have preserved the live app screen even if the optical sample was too early.
                try:
                    phone.wait("聚会记分", seconds=22)
                except AssertionError:
                    phone.capture(f"attempt-{attempt}-wrong-destination")
                    if (out / "current.xml").is_file():
                        shutil.copyfile(out / "current.xml", out / f"attempt-{attempt}-wrong-destination.xml")
                    raise
                time.sleep(3)
                phone.capture(f"attempt-{attempt}-after-back")
                shutil.copyfile(out / "current.xml", out / f"attempt-{attempt}-after-back.xml")
                with Image.open(out / "home-reference.png") as first, Image.open(middle) as second:
                    fit = fit_departing_home(first.convert("RGB"), second.convert("RGB"), y)
                result = dict(gesture_duration_ms=elapsed, animator_scale=stretched, input_elapsed=stamps, **fit)
                (out / f"attempt-{attempt}.json").write_text(json.dumps(result, indent=2) + "\n", encoding="ascii")
                if elapsed < 75 * stretched and .12 <= fit["opacity"] <= .9 and fit["residual"] < .13:
                    print("PASS system Back during the visibly fading Home screen returned to Home", result, flush=True)
                    # Repeat at normal animation speed, without a screenshot delaying the Back injection.
                    phone.shell("settings", "put", "global", "animator_duration_scale", 1)
                    time.sleep(.5)
                    script.write_text(
                        "type= raw events\ncount= 1\nspeed= 1.0\nstart data >>\n"
                        f"RunCmd(sh {tag}.sh begin)\nTap({x},{y},16)\nUserWait(16)\n"
                        f"DispatchPress(KEYCODE_BACK)\nRunCmd(sh {tag}.sh end)\n", encoding="ascii")
                    phone.call("push", str(script), tag + ".monkey")
                    phone.shell("rm", "-f", tag + ".time")
                    normal = phone.call("shell", "monkey", "-f", tag + ".monkey", "1", timeout=60)
                    (out / "normal-speed-monkey.txt").write_bytes(normal)
                    (out / "normal-speed-device-time.txt").write_text(phone.shell("cat", tag + ".time") + "\n")
                    phone.wait("聚会记分", seconds=22)
                    phone.capture("normal-speed-after-back")
                    shutil.copyfile(out / "current.xml", out / "normal-speed-after-back.xml")
                    print("PASS Home is foreground after the rapid tap and Back at normal animation speed", flush=True)
                    return
                print("Timing sample did not establish the outgoing screen:", result, flush=True)
            raise AssertionError("No input pair proved Back landed during Home's outgoing frame")
        finally:
            try:
                if changed:
                    if scale == "null":
                        phone.shell("settings", "delete", "global", "animator_duration_scale")
                    else:
                        phone.shell("settings", "put", "global", "animator_duration_scale", scale)
            finally:
                phone.stop_probe()
                phone.shell("rm", "-f", *(tag + suffix for suffix in (".sh", ".monkey", ".png", ".time")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--probe-jar", type=Path, help="Optional existing UI hierarchy probe")
    run(parser.parse_args())
