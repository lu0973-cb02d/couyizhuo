#!/usr/bin/env python3
"""Exercise the installed release in a new disposable Android user. Requires adb and Pillow."""
import argparse
import hashlib
import json
import re
import runpy
import shlex
import subprocess
import tempfile
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from xml.etree import ElementTree as ET

from PIL import Image, ImageStat

Phone = runpy.run_path(str(Path(__file__).with_name("android-board-audit.py")))["Phone"]
PACKAGE = "com.kc.board.android"
ACTIVITY = PACKAGE + "/com.kc.board.MainActivity"
NICKNAME = "NarrowBoardPlayer"
AVATARS = ["青竹头像", "明月头像", "远山头像", "长川头像", "白鹤头像", "山松头像", "浮云头像", "夜星头像"]
STAMP_COLORS = ["254e40", "3c425e", "6d4539", "345669", "674153", "455735", "586373", "654f2f"]


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def validate_frame(image):
    """Reject corrupt, blank and nearly blank content, including bars around a blank app."""
    image.load()
    require(image.width >= 100 and image.height >= 100, "undersized framebuffer")
    sample = image.convert("RGB").resize((96, 120))
    require(max(ImageStat.Stat(sample).stddev) >= 8, "blank framebuffer: low channel variation")
    colors = sorted(sample.getcolors(sample.width * sample.height), reverse=True)
    require(len(colors) >= 30 and colors[0][0] < sample.width * sample.height * .985,
            "blank framebuffer: insufficient visible content")


def render_failures(log, pids):
    failures = []
    for line in log.splitlines():
        if PACKAGE in line and re.search(r"\bam_(crash|anr)\b|\bANR in\b|\bProcess:\s*" + re.escape(PACKAGE), line):
            failures.append(line)
            continue
        match = re.search(r"\s(\d+)\s+\d+\s+([A-Z])\s+([^:]+?)\s*:\s*(.*)$", line)
        if not match or match[1] not in pids:
            continue
        _, level, tag, message = match.groups()
        if level == "F" or (level == "E" and tag.strip().lower() in {
            "androidruntime", "openglrenderer", "hwui", "renderthread", "skia", "composeruntime",
            "composeinternal", "androidgraphics", "choreographer",
        }) or re.search(r"FATAL EXCEPTION|Fatal signal \d+|Canvas: trying to|"
                        r"RenderFlex overflowed|Exception (?:caught|during) (?:layout|rendering|paint)", message, re.I):
            failures.append(line)
    return failures


@contextmanager
def temporary_user(phone):
    original = phone.shell("am", "get-current-user")
    created = phone.shell("pm", "create-user", "--profileOf", original, "--managed", "KBoardLayout-" + uuid.uuid4().hex[:8])
    match = re.search(r"Success: created user id (\d+)", created)
    require(match, "Android could not create a disposable work profile: " + created)
    user = match[1]
    require(user != original and user != "0", "invalid disposable profile id")
    try:
        phone.shell("cmd", "package", "install-existing", "--user", user, PACKAGE)
        phone.shell("am", "start-user", user)
        deadline = time.monotonic() + 100
        while time.monotonic() < deadline:
            if "RUNNING_UNLOCKED" in phone.shell("am", "get-started-user-state", user):
                break
            time.sleep(1)
        else:
            raise RuntimeError("The disposable work profile did not unlock")
        phone.shell("settings", "--user", user, "put", "secure", "user_setup_complete", "1")
        phone.shell("input", "keyevent", "KEYCODE_WAKEUP")
        phone.shell("wm", "dismiss-keyguard")
        yield user
    finally:
        require(phone.shell("am", "get-current-user") == original, "foreground Android user changed")
        removed = phone.shell("pm", "remove-user", user)
        require("Success" in removed or "UserInfo{" + user + ":" not in phone.shell("pm", "list", "users"),
                "Could not remove the disposable work profile: " + removed)


def check_foreground(phone, user):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        focus = phone.shell("dumpsys window windows | grep -m1 mCurrentFocus || true")
        if re.search(r"\bu" + user + r"\s+" + re.escape(PACKAGE) + "/", focus):
            return focus
        time.sleep(.5)
    raise RuntimeError("The release UI did not reach the disposable profile: " + focus)


def logical_view(raw, width, height):
    # Some Android versions return the physical framebuffer with a centered logical display.
    scale = min(raw.width / width, raw.height / height)
    w, h = round(width * scale), round(height * scale)
    x, y = (raw.width - w) // 2, (raw.height - h) // 2
    viewport = (x, y, x+w, y+h)
    return raw.convert("RGB").crop(viewport).resize((width, height)), viewport


class LayoutPhone(Phone):
    def start_probe(self, jar):
        self.probe_jar = jar
        super().start_probe(jar)
        # Android injects coordinates through its real input service even if accessibility stalls.
        self.probe_input = False

    def call(self, *args, timeout=35):
        if len(args) == 2 and args[0] == "exec-out" and ".ack" in args[1]:
            # Bound the remote poll as well as the client so a stalled dump cannot keep pipes open.
            args = ("exec-out", "timeout 40 sh -c " + shlex.quote(args[1]))
            timeout = 46
        return super().call(*args, timeout=timeout)


class Layout:
    def __init__(self, phone, density, folder, report, *, dimensions=None):
        self.phone = phone
        self.density = density
        self.folder = folder
        self.report = report
        self.width, self.height = dimensions or phone.screen()
        self.root = None
        self.parents = {}
        self.probe_restarts = 0

    def update(self):
        if self.phone.probe:
            data = self.phone.probe_command(read_xml=True)
        else:
            data = self.phone.call("exec-out", "uiautomator", "dump", "/dev/tty", timeout=35)
        begin = data.find(b"<?xml")
        end = data.rfind(b"</hierarchy>")
        if begin < 0 or end < begin:
            raise ValueError("Android returned no complete hierarchy: " + repr(data[-180:]))
        current = data[begin:end + len(b"</hierarchy>")]
        root = ET.fromstring(current)
        if next(root.iter("node"), None) is None:
            raise ValueError("Android returned a hierarchy without a window root")
        if current != getattr(self, "xml", None):
            (self.folder / "current.xml").write_bytes(current)
        self.set_tree(current, root=root)

    def set_tree(self, xml, root=None):
        self.xml = xml
        self.root = root if root is not None else ET.fromstring(xml)
        self.parents = {child: parent for parent in self.root.iter() for child in parent}

    def element(self, label):
        for node in self.root.iter("node"):
            if node.get("package") != PACKAGE:
                continue
            if label in (node.get("text"), node.get("content-desc")):
                return node
        return None

    def target(self, node):
        while node is not None and node.get("clickable") != "true" and node.get("checkable") != "true":
            node = self.parents.get(node)
        return node

    @staticmethod
    def bounds(node):
        return Phone.bounds(node.attrib)

    def visible(self, node):
        left, top, right, bottom = self.bounds(node)
        return 0 <= left < right <= self.width and 0 <= top < bottom <= self.height

    def wait(self, labels, *, scroll=False, controls=False):
        deadline = time.monotonic() + 68
        attempt = 0
        missing = 0
        last_error = None
        while time.monotonic() < deadline:
            try:
                self.update()
            except (ValueError, ET.ParseError, subprocess.SubprocessError) as error:
                last_error = str(error)
                missing += 1
                phone = self.phone
                if (getattr(phone, "probe_jar", None) and phone.probe is not None and
                        (missing >= 2 or isinstance(error, subprocess.SubprocessError) or
                         phone.probe.poll() is not None)):
                    phone.stop_probe()
                    if self.probe_restarts == 0:
                        self.probe_restarts += 1
                        self.report["probe_restart"] = last_error
                        log = self.folder / "tree-probe.log"
                        if log.is_file():
                            log.rename(self.folder / "tree-probe-before-restart.log")
                        phone.start_probe(phone.probe_jar)
                    else:
                        # Some Android 9 windows are available only through a new shell dump session.
                        self.report["shell_hierarchy_fallback"] = last_error
                    missing = 0
                time.sleep(.4)
                continue
            missing = 0
            messages = [n.get("text", "") for n in self.root.iter("node")]
            system_messages = ("System UI isn't responding", "Process system isn't responding", "系统界面无响应", "系统进程无响应")
            system_busy = next((msg for msg in messages if any(marker in msg.replace("’", "'") for marker in system_messages)), None)
            if system_busy:
                wait_button = next((n for n in self.root.iter("node") if n.get("text") in ("Wait", "等待")), None)
                if wait_button is not None:
                    x, y, r, b = self.bounds(wait_button)
                    self.phone.tap((x+r)//2, (y+b)//2)
                    self.report.setdefault("system_wait_dialogs", []).append(system_busy)
                    continue
            found = [self.element(label) for label in labels]
            if controls:
                found = [self.target(n) if n is not None else None for n in found]
            valid = all(n is not None and self.visible(n) for n in found)
            # A ScrollView can report a sliver of an offscreen button. Move it fully into view.
            if valid and (not scroll or all(self.bounds(n)[3] - self.bounds(n)[1] >=
                                            (46 if controls else 12) * self.density for n in found)):
                return found
            if scroll and attempt in (1, 3, 5, 8, 10, 12):
                x, y1, y2 = self.width // 2, int(self.height * .78), int(self.height * .45)
                if attempt >= 8:
                    y1, y2 = y2, y1
                self.phone.swipe(x, y1, x, y2, 350)
            attempt += 1
            time.sleep(.35)
        names = [n.get("text") or n.get("content-desc") for n in self.root.iter("node")] if self.root is not None else []
        if last_error:
            self.report.setdefault("hierarchy_errors", []).append(last_error)
        raise AssertionError(f"Missing or clipped {labels}; visible: {list(filter(None, names))}; last query: {last_error}")

    def tap(self, label, scroll=False):
        node = self.wait([label], scroll=scroll, controls=True)[0]
        x1, y1, x2, y2 = self.bounds(node)
        self.phone.tap((x1 + x2) // 2, (y1 + y2) // 2)

    def group(self, name, labels, *, scroll=False, nodes=None):
        if nodes is None:
            nodes = self.wait(labels, scroll=scroll, controls=True)
        rects = [self.bounds(n) for n in nodes]
        self.report["groups"][name] = dict(zip(labels, rects))
        for i, ((x, y, r, b), node) in enumerate(zip(rects, nodes)):
            require(node.get("checkable") == "true" and node.get("enabled") == "true",
                    f"inaccessible {name}/{labels[i]}")
            for other in rects[:i]:
                ox, oy, ex, ey = other
                if max(x, ox) < min(r, ex) and max(y, oy) < min(b, ey):
                    failure = f"{name}/{labels[i]} overlaps {other}"
                    if failure not in self.report["failures"]:
                        self.report["failures"].append(failure)
            if min(r - x, b - y) < int(48 * self.density + .5):
                failure = f"{name}/{labels[i]} touch target {(r-x)/self.density:.1f}×{(b-y)/self.density:.1f} dp"
                if failure not in self.report["failures"]:
                    self.report["failures"].append(failure)
        return rects

    def switch(self, name, labels, order):
        print(f"Checking {name}", flush=True)
        def selected(items):
            return [labels[i] for i, node in enumerate(items) if
                    node.get("checked") == "true" or node.get("selected") == "true"]
        for step, index in enumerate(order):
            nodes = self.wait(labels, scroll=True, controls=True)
            rects = self.group(name, labels, nodes=nodes)
            # Center horizontally, two dp inside the upper/lower edge. This lies outside the text.
            x1, y1, x2, y2 = rects[index]
            inset = max(2, round(2 * self.density))
            point = ((x1 + x2) // 2, (y1 + inset if step % 2 == 0 else y2 - inset - 1))
            tap = {"group": name, "target": labels[index], "point": point, "bounds_before": rects[index],
                   "selected_before": selected(nodes)}
            self.report["taps"].append(tap)
            self.phone.tap(*point)
            deadline = time.monotonic() + 12
            while True:
                nodes = self.wait(labels, controls=True)
                tap.update(selected_after=selected(nodes), bounds_after=self.bounds(nodes[index]))
                if tap["selected_after"] == [labels[index]]:
                    break
                require(time.monotonic() < deadline, f"{name}/{labels[index]} did not switch on tap {point}; "
                                                     f"selected {tap['selected_after']}")
            if name == "对局方式" and labels[index] == "人机练习":
                self.frame("setup-practice", [*labels, "对手难度"])

    def frame(self, name, labels):
        self.wait(labels)
        (self.folder / (name + ".xml")).write_bytes(self.xml)
        self.phone.capture(name)
        raw = Image.open(self.folder / (name + ".png"))
        raw.load()
        view, viewport = logical_view(raw, self.width, self.height)
        app = next((n for n in self.root.iter("node") if n.get("resource-id") == "android:id/content"), None)
        require(app is not None, "missing app-content viewport")
        validate_frame(view.crop(self.bounds(app)))
        # A healthy background or the content behind a broken dialog can still look nonblank.
        for label in labels:
            area = view.crop(self.bounds(self.element(label))).convert("L")
            lo, hi = area.getextrema()
            require(hi - lo >= 20, f"{name}: blank rendered region for {label}")
        self.report["frames"][name] = {"pixels": raw.size, "app_area_in_frame": viewport}
        return view

    def avatar_pixels(self, frame, rects):
        measurements = {}
        for label, color, rect in zip(AVATARS, STAMP_COLORS, rects):
            crop = frame.crop(rect)
            rgb = tuple(bytes.fromhex(color))
            points = [(i % crop.width, i // crop.width) for i, pixel in enumerate(crop.get_flattened_data() if hasattr(crop, "get_flattened_data") else crop.getdata()) if pixel == rgb]
            require(len(points) > 50, f"{label} stamp absent in framebuffer")
            xs, ys = zip(*points)
            stamp = (max(xs) - min(xs) + 1, max(ys) - min(ys) + 1)
            measurements[label] = stamp
            if min(stamp) < 36 * self.density - 1 or max(stamp) - min(stamp) > 3:
                self.report["failures"].append(f"{label} circular stamp in framebuffer is {stamp} px")
        self.report["stamp_pixels"] = measurements

    def text_contrast(self, frame, labels):
        def light(color):
            channels = [v / 255 for v in color]
            r, g, b = [v / 12.92 if v <= .04045 else ((v+.055)/1.055)**2.4 for v in channels]
            return .2126*r + .7152*g + .0722*b

        for label in labels:
            area = frame.crop(self.bounds(self.element(label)))
            colors = sorted(area.getcolors(area.width*area.height), reverse=True)
            background = colors[0][1]
            # Use a frequently repeated glyph color, excluding isolated antialiasing pixels.
            bg = light(background)
            candidates = [c for count,c in colors[1:] if count >= max(5, int(area.width*area.height*.003))]
            require(candidates, f"no visible glyphs for {label}")
            def contrast(c):
                other = light(c)
                return (max(other, bg)+.05)/(min(other, bg)+.05)
            foreground = max(candidates, key=contrast)
            ratio = contrast(foreground)
            self.report.setdefault("text_contrast", {})[label] = {
                "ink": foreground, "background": background, "ratio": round(ratio, 3)
            }
            if ratio < 4.5:
                self.report["failures"].append(f"{label} rendered text contrast {ratio:.2f}:1")

    def check_turn(self, name, count, own):
        print(f"Checking {name}", flush=True)
        heading = "黑方落子" if own else "白方落子"
        subtitle = "请" + NICKNAME + "执黑落子" if own else "请将手机交给白方棋手"
        meta = f"本地同桌  ·  {count} 手"
        board = f"五子棋棋盘，{count} 手；可点击交叉点或使用下方的坐标落子"
        labels = [meta, heading, subtitle, board]
        frame = self.frame(name, labels)
        rectangles = {label: self.bounds(self.element(label)) for label in labels}
        _, top, right, bottom = rectangles[meta]
        h = rectangles[heading]
        s = rectangles[subtitle]
        b = rectangles[board]
        y0 = max(0, top - round(12*self.density))
        band = frame.crop((0, y0, self.width, h[1]))
        stamp_color = tuple(bytes.fromhex(STAMP_COLORS[-1]))
        pixels = band.get_flattened_data() if hasattr(band, "get_flattened_data") else band.getdata()
        dots = [(i % band.width, y0 + i // band.width) for i, pixel in enumerate(pixels) if pixel == stamp_color]
        require(len(dots) > 25, "selected profile stamp missing from the turn banner")
        xs, ys = zip(*dots)
        avatar = [min(xs), min(ys), max(xs)+1, max(ys)+1]
        require(abs((avatar[2]-avatar[0])-(avatar[3]-avatar[1])) <= 3 and
                min(avatar[2]-avatar[0], avatar[3]-avatar[1]) >= int(21*self.density),
                f"turn avatar is clipped: {avatar}")
        require(right <= avatar[0] + 1 and max(avatar[3], bottom) <= h[1] + 1 and
                h[3] <= s[1] + 1 and s[3] <= b[1], f"turn header overlaps avatar, text or board: {rectangles}")
        self.report.setdefault("turn_avatar_pixels", {})[name] = avatar
        for label in labels[:-1]:
            region = frame.crop(rectangles[label]).convert("L")
            lo, hi = region.getextrema()
            require(hi - lo >= 45, f"{label} missing from pixels inside its reported bounds")
        self.report["turns"].append(rectangles)
        return b


def exercise(layout):
    ui, phone = layout, layout.phone
    ui.tap("个人资料与设置")
    ui.switch("主题", ["墨玉", "宣纸", "雾蓝", "松绿"], [1, 2, 3, 0])
    ui.switch("默认人机难度", ["入门", "标准", "进阶"], [2, 0, 1])
    ui.switch("头像", AVATARS, [1, 2, 3, 4, 5, 6, 0, 7])
    view = ui.frame("profile", AVATARS)
    rects = ui.group("头像", AVATARS, nodes=[ui.target(ui.element(label)) for label in AVATARS])
    ui.avatar_pixels(view, rects)
    title = ui.element("棋友档案")
    if title is not None and ui.bounds(title)[3] - ui.bounds(title)[1] >= 18 * ui.density:
        ui.text_contrast(view, ["棋友档案"])
    ui.wait(["自定义背景", "棋盘背景"], scroll=True)
    backgrounds = ui.frame("profile-labels", ["自定义背景", "棋盘背景"])
    ui.text_contrast(backgrounds, ["自定义背景", "棋盘背景"])
    if "棋友档案" not in ui.report.get("text_contrast", {}):
        ui.wait(["棋友档案"], scroll=True)
        title_frame = ui.frame("profile-title", ["棋友档案"])
        ui.text_contrast(title_frame, ["棋友档案"])
    ui.wait(["昵称"], scroll=True)

    print("Checking nickname entry and saved home avatar", flush=True)
    field = ui.target(ui.wait(["昵称"])[0])
    x, y, r, b = ui.bounds(field)
    phone.tap(x + round(26 * ui.density), (y+b)//2)
    phone.shell("input", "keyevent", "KEYCODE_MOVE_END", "KEYCODE_DEL", "KEYCODE_DEL")
    phone.shell("input", "text", NICKNAME)
    ui.wait([NICKNAME])
    if re.search(r"mInputShown=true", phone.shell("dumpsys", "input_method")):
        phone.back()
    ui.tap("保存")
    ui.wait([NICKNAME])
    # The local game later reads this saved nickname for the active player’s turn.
    ui.tap("返回")
    home = ui.frame("home-avatar", ["凑一桌", "个人资料与设置"])
    avatar = home.crop(ui.bounds(ui.element("个人资料与设置")))
    stamp_color = tuple(bytes.fromhex(STAMP_COLORS[-1]))
    counts = avatar.getcolors(avatar.width*avatar.height) or []
    require(any(color == stamp_color and count > 80 for count, color in counts),
            "the selected star stamp did not appear on the home screen")
    ui.tap("联机对局", scroll=True)
    ui.switch("联机方式", ["Wi-Fi / 热点", "蓝牙"], [1, 0])
    ui.frame("room-transport", ["联机对局", "Wi-Fi / 热点", "蓝牙"])
    ui.tap("返回")
    print("Opening the local Gomoku setup", flush=True)
    ui.tap("五子棋", scroll=True)
    ui.wait(["五子棋开局"])
    ui.switch("对局方式", ["同机双人", "人机练习"], [1, 0])
    ui.switch("我的棋色", ["黑棋 · 先手", "白棋 · 后手"], [1, 0])
    ui.frame("setup", ["黑棋 · 先手", "白棋 · 后手"])
    ui.tap("开始对局", scroll=True)
    board = ui.check_turn("turn-own", 0, True)
    phone.board_point(board, 7, 7, "gomoku")
    ui.check_turn("turn-handoff", 1, False)


def display_override(output):
    match = re.search(r"Override (?:size|density):\s*(\S+)", output)
    return match[1] if match else "reset"


def run(args):
    args.output.mkdir(parents=True, exist_ok=True)
    report = {"package": PACKAGE, "widths": {}, "render_errors": []}
    with tempfile.TemporaryDirectory(prefix="kboard-layout-") as temp:
        p = LayoutPhone(args.serial, Path(temp), PACKAGE)
        expected = hashlib.sha256(args.apk.read_bytes()).hexdigest()
        base = p.shell("pm", "path", PACKAGE).splitlines()[0].removeprefix("package:")
        actual = p.shell("sha256sum", base).split()[0]
        require(actual == expected, f"installed APK differs from {args.apk}")
        size_before = p.shell("wm", "size")
        density_before = p.shell("wm", "density")
        native_w, native_h = p.screen()
        report.update(apk_sha256=actual, api=p.shell("getprop","ro.build.version.sdk"), size_before=size_before,
                      density_before=density_before, serial=args.serial)
        pids = set()
        raw_logs = Path(temp) / "device.log"
        with raw_logs.open("wb") as log_file:
            logger = subprocess.Popen([*p.adb, "logcat", "-b", "main", "-b", "system", "-b", "events", "-b", "crash",
                                       "-v", "threadtime", "-T", "1"], stdout=log_file, stderr=subprocess.STDOUT)
            try:
                with temporary_user(p) as test_user:
                    density = int(re.findall(r": (\d+)", p.shell("wm", "density"))[-1]) / 160
                    for width_arg in args.widths:
                        w = native_w if width_arg == "native" else round(int(width_arg) * density)
                        width_name = width_arg + ("dp" if width_arg != "native" else "")
                        print(f"Testing {width_name}: {w}px, density {density:g}", flush=True)
                        record = {"effective_dp": w / density, "pixels": [w, native_h], "groups": {}, "taps": [],
                                  "frames": {}, "turns": [], "failures": []}
                        report["widths"][width_name] = record
                        folder = args.output / width_name
                        folder.mkdir(exist_ok=True)
                        p.folder = folder
                        try:
                            cleared = p.shell("pm", "clear", "--user", test_user, PACKAGE)
                            require("Success" in cleared, "Could not reset the disposable test user")
                            p.shell("wm", "size", f"{w}x{native_h}")
                            p.shell("wm", "dismiss-keyguard")
                            p.shell("input", "keyevent", "KEYCODE_WAKEUP")
                            launch = p.call("shell", "am", "start", "--user", test_user,
                                            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                                            "-n", ACTIVITY, timeout=25).decode()
                            require("Starting: Intent" in launch and "Error" not in launch, "Activity did not launch: " + launch)
                            record["foreground"] = check_foreground(p, test_user)
                            pids.update(p.shell("pidof", PACKAGE).split())
                            if args.probe_jar:
                                p.start_probe(args.probe_jar)
                            layout = Layout(p, density, folder, record)
                            layout.wait(["凑一桌"])
                            exercise(layout)
                            (folder / "current.xml").unlink(missing_ok=True)
                        except Exception as exc:
                            record["failures"].append(str(exc))
                            print("FAILED", width_name, repr(exc), flush=True)
                            try:
                                p.capture("failure")
                                if "layout" in locals() and layout.folder == folder and layout.root is not None:
                                    (folder / "failure.xml").write_bytes(layout.xml)
                            except (OSError, subprocess.SubprocessError, RuntimeError):
                                pass
                        finally:
                            p.stop_probe()
                            (args.output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
                require(logger.poll() is None, "device log capture stopped before verification")
            finally:
                logger.terminate()
                logger.wait(timeout=10)
                p.shell("wm", "size", display_override(size_before))
                size_after = p.shell("wm", "size")
                density_after = p.shell("wm", "density")
                report.update(size_after=size_after, density_after=density_after)
                require(size_after == size_before and density_after == density_before, "display was not restored")
                lines = raw_logs.read_text(errors="replace")
                pids.update(re.findall(r"am_proc_start\s*:\s*\[\d+,(\d+),\d+," + re.escape(PACKAGE) + r",", lines))
                known_pids = "|".join(re.escape(pid) for pid in pids)
                app_lines = len(re.findall(r"(?m)^\S+\s+\S+\s+(?:" + known_pids + r")\s+\d+\s+[A-Z]\s", lines)) if pids else 0
                report.update(app_pids=sorted(pids), captured_log_lines=len(lines.splitlines()),
                              app_log_lines=app_lines, render_errors=render_failures(lines, pids))
                (args.output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
    require(report["app_log_lines"] > 0, "no device log records attributable to the app process")
    errors = [f"{k}: {err}" for k,v in report["widths"].items() for err in v["failures"]] + report["render_errors"]
    require(len(report["widths"]) == len(args.widths) and not errors, "\n".join(errors) or "missing width")
    print("PASS APK, framebuffer, app log, avatar, nickname, turn banner and segmented hit targets", flush=True)

def recheck_profile(frame_path, tree_path, dpi):
    xml = tree_path.read_bytes()
    window = next(ET.fromstring(xml).iter("node"))
    _, _, w, h = Layout.bounds(window)
    report = {"density_dpi": dpi, "window_px": [w,h], "groups": {}, "failures": []}
    layout = Layout(None, dpi/160, None, report, dimensions=(w,h))
    layout.set_tree(xml)
    raw = Image.open(frame_path)
    frame, viewport = logical_view(raw, w, h)
    validate_frame(frame)
    nodes = [layout.target(layout.element(label)) for label in AVATARS]
    require(all(n is not None for n in nodes), "the saved tree does not show all eight avatar controls")
    rects = layout.group("头像", AVATARS, nodes=nodes)
    layout.avatar_pixels(frame, rects)
    visible = [label for label in ("棋友档案", "自定义背景", "棋盘背景") if layout.element(label) is not None
               and layout.bounds(layout.element(label))[3] - layout.bounds(layout.element(label))[1] >= 18*dpi/160]
    layout.text_contrast(frame, visible)
    report["app_area_in_frame"] = viewport
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return int(bool(report["failures"]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial")
    parser.add_argument("--apk", type=Path, help="expected signed APK, already installed")
    parser.add_argument("--recheck-profile", nargs=2, metavar=("PNG", "XML"), type=Path,
                        help="verify an existing raw profile capture without a device")
    parser.add_argument("--dpi", type=int, help="Android wm density at the time of the saved capture")
    parser.add_argument("--probe-jar", type=Path, help="optional jar from build-tree-probe.sh")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--widths", nargs="+", default=["220", "240", "280", "native"],
                        help="portrait window widths in dp, or native for the original width")
    args = parser.parse_args()
    if args.recheck_profile:
        if not args.dpi or args.dpi <= 0:
            parser.error("--recheck-profile requires --dpi")
        raise SystemExit(recheck_profile(*args.recheck_profile, args.dpi))
    if not args.serial or not args.apk or not args.output:
        parser.error("live verification requires --serial, --apk and --output")
    run(args)
