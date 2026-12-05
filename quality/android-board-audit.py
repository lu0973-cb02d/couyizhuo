#!/usr/bin/env python3
"""Exercise the installed production Compose screens on a disposable Android emulator."""
import argparse
import json
import re
import subprocess
import time
import uuid
from pathlib import Path
from xml.etree import ElementTree as ET


class Phone:
    def __init__(self, serial, folder, package):
        self.serial = serial
        self.adb = ["adb", "-s", serial]
        self.folder = folder
        self.package = package
        self.folder.mkdir(parents=True, exist_ok=True)
        self.events = []
        self.last = []
        self.probe = None
        self.probe_input = False
        self.sequence = 0

    def start_probe(self, jar):
        self.tag = "kboard-" + uuid.uuid4().hex[:12]
        self.remote = "/data/local/tmp/" + self.tag
        self.call("push", str(jar), self.remote + ".jar")
        self.probe_log = (self.folder / "tree-probe.log").open("wb")
        # Recent Android images keep the legacy runner's JUnit annotations in optional framework jars.
        framework = self.shell(
            'for jar in /system/framework/android.test.base.jar /system/framework/android.test.runner.jar; '
            'do if [ -r "$jar" ]; then echo "$jar"; fi; done'
        ).splitlines()
        self.probe = subprocess.Popen([*self.adb, "shell", "uiautomator", "runtest", *framework, self.remote + ".jar",
                                      "-c", "board.audit.TreeProbe#testCaptureHierarchy", "-e", "tag", self.tag],
                                      stdout=self.probe_log, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 55
        while time.monotonic() < deadline and self.probe.poll() is None:
            if self.shell("test", "-e", self.remote + ".ready", "&&", "echo", "ready", "||", "true") == "ready":
                self.probe_input = self.shell("cat", self.remote + ".ready") == "input-v1"
                return
            time.sleep(.45)
        print("UI hierarchy capture will use the shell's built-in dump command on this Android image.", flush=True)
        self.stop_probe()

    def stop_probe(self):
        if self.probe is None:
            return
        try:
            self.call("shell", f"echo stop > {self.remote}.request", timeout=5)
            self.probe.wait(timeout=6)
            self.call("shell", f"rm -f {self.remote}.jar {self.remote}.xml {self.remote}.request {self.remote}.ack", timeout=5)
        except (OSError, subprocess.SubprocessError):
            self.probe.terminate()
        finally:
            self.probe_log.close()
            self.probe = None
            self.probe_input = False

    def probe_command(self, action="", read_xml=False):
        self.sequence += 1
        message = str(self.sequence) if not action else str(self.sequence) + " " + action
        command = (
            f"echo '{message}' > {self.remote}.request; "
            f"until [ \"$(cat {self.remote}.ack 2>/dev/null)\" = {self.sequence} ]; do sleep 0.12; done"
        )
        if read_xml:
            command += f"; cat {self.remote}.xml"
        return self.call("exec-out", command, timeout=16)

    def call(self, *args, timeout=35):
        return subprocess.check_output([*self.adb, *args], timeout=timeout)

    def shell(self, *args):
        return self.call("shell", *(str(arg) for arg in args)).decode().strip()

    def nodes(self):
        if self.probe is None:
            dump = self.call("exec-out", "uiautomator", "dump", "/dev/tty")
        else:
            try:
                dump = self.probe_command(read_xml=True)
            except (subprocess.SubprocessError, OSError):
                dump = b""
            if b"</hierarchy>" not in dump:
                print("The hierarchy probe returned no XML; using Android's shell dump.", flush=True)
                self.stop_probe()
                dump = self.call("exec-out", "uiautomator", "dump", "/dev/tty")
        begin = dump.find(b"<?xml")
        end = dump.rfind(b"</hierarchy>")
        if begin < 0 or end < 0:
            raise ValueError("UIAutomator did not return a hierarchy")
        xml = dump[begin:end + len(b"</hierarchy>")]
        self.last = [n.attrib for n in ET.fromstring(xml).iter("node")]
        (self.folder / "current.xml").write_bytes(xml)
        if any(n.get("text") in ("System UI isn't responding", "系统界面无响应") for n in self.last):
            option = next((n for n in self.last if n.get("text") in ("Wait", "等待")), None)
            if option is not None:
                left, top, right, bottom = self.bounds(option)
                self.tap((left + right) // 2, (top + bottom) // 2)
                raise ValueError("Dismissed the emulator's temporary System UI wait dialog")
        return self.last

    def wait(self, label, *, partial=False, scroll=False, seconds=65, resource=False):
        deadline = time.monotonic() + seconds
        tries = 0
        while time.monotonic() < deadline:
            try:
                nodes = self.nodes()
            except (ValueError, subprocess.TimeoutExpired, ET.ParseError):
                continue
            for node in nodes:
                if resource and node.get("resource-id", "").endswith("/" + label):
                    return self.bounds(node)
                values = (node.get("text", ""), node.get("content-desc", ""))
                if any((label in value if partial else label in value.splitlines()) for value in values):
                    return self.bounds(node)
            if scroll and tries in (1, 2, 3, 5, 6, 7):
                width, height = self.screen()
                begin, end = height * 4 // 5, height // 3
                if tries > 3:
                    begin, end = end, begin
                self.swipe(width // 2, begin, width // 2, end, 280)
            tries += 1
        shown = [n.get("text") or n.get("content-desc") for n in self.last]
        raise AssertionError(f"Could not find {label!r}. Visible: {list(filter(None, shown))}")

    def screen(self):
        dims = re.findall(r"(\d+)x(\d+)", self.shell("wm", "size"))
        return tuple(map(int, dims[-1]))

    @staticmethod
    def bounds(node):
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node["bounds"]))
        return left, top, right, bottom

    def click(self, label, **kwargs):
        left, top, right, bottom = self.wait(label, **kwargs)
        self.tap((left + right) // 2, (top + bottom) // 2)

    def tap(self, x, y):
        if self.probe_input:
            self.probe_command(f"tap {round(x)} {round(y)}")
        else:
            self.shell("input", "tap", round(x), round(y))
        time.sleep(.17)

    def back(self):
        if self.probe_input:
            self.probe_command("back")
        else:
            self.shell("input", "keyevent", 4)

    def swipe(self, x1, y1, x2, y2, duration):
        if self.probe_input:
            self.probe_command(f"swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {max(1, round(int(duration) / 5))}")
        else:
            self.shell("input", "swipe", x1, y1, x2, y2, duration)

    def restart(self):
        self.shell("am", "force-stop", self.package)
        self.shell("am", "start", "-n", f"{self.package}/com.kc.board.MainActivity")

    def capture(self, name):
        path = self.folder / (name + ".png")
        try:
            data = self.call("exec-out", "screencap", "-p", timeout=12)
            if not data.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Android returned no PNG frame")
            path.write_bytes(data)
            return
        except (OSError, ValueError, subprocess.SubprocessError):
            if not self.serial.startswith("emulator-"):
                raise
        path.unlink(missing_ok=True)
        self.call("emu", "screenrecord", "screenshot", str(path.resolve()), timeout=15)
        if not path.is_file() or not path.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("The emulator returned no framebuffer screenshot")

    def passed(self, msg):
        self.events.append(msg)
        print("PASS", msg, flush=True)

    def board_point(self, bounds, c, r, game):
        x, y, right, _ = bounds
        step = (right - x) / (15.8 if game == "gomoku" else 9.2)
        inset = ((right - x - 14 * step) / 2) if game == "gomoku" else .6 * step
        self.tap(x + inset + c * step, y + inset + r * step)


def gomoku(p):
    p.restart()
    p.wait("凑一桌")
    p.capture("home")
    p.click("五子棋")
    p.click("同机双人")
    p.click("开始对局")
    board = p.wait("五子棋棋盘，0 手", partial=True)
    p.board_point(board, 7, 7, "gomoku")
    board = p.wait("五子棋棋盘，1 手", partial=True)
    p.board_point(board, 7, 7, "gomoku")
    p.wait("H8 已有棋子")
    p.board_point(board, 0, 0, "gomoku")
    p.wait("五子棋棋盘，2 手", partial=True)
    p.click("对局规则")
    p.wait("五子棋规则")
    p.back()
    p.wait("五子棋棋盘，2 手", partial=True)
    p.restart()
    p.click("五子棋")
    board = p.wait("五子棋棋盘，2 手", partial=True)
    p.passed("五子棋点击交叉点、重复点拒绝、往返规则、强制停止后恢复两手")
    # Redraw after switching turns, ending the game on the original black player's fifth stone.
    for c, r in [(8, 7), (0, 1), (9, 7), (0, 2), (10, 7), (0, 3), (11, 7)]:
        p.board_point(board, c, r, "gomoku")
    p.wait("五子连线")
    p.capture("gomoku")
    p.passed("真实九手点击，五连结算")
    p.click("再来一局", scroll=True)
    p.click("人机练习")
    p.click("白棋 · 后手")
    p.click("开始对局")
    board = p.wait("五子棋棋盘，1 手", partial=True)
    p.board_point(board, 6, 7, "gomoku")
    p.wait("五子棋棋盘，3 手", partial=True)
    p.passed("执白人机，电脑开局并自动应手")


def chess(p):
    p.restart()
    p.click("中国象棋", scroll=True)
    p.click("同机双人")
    p.click("开始对局")
    board = p.wait("象棋棋盘，红方在下，0 手", partial=True)
    p.board_point(board, 7, 7, "chess")  # Select the red cannon at H8.
    p.wait("已选炮", partial=True)
    p.board_point(board, 6, 5, "chess")  # G6 is empty and not on the cannon's line.
    p.wait("此处不能落子", partial=True)
    p.wait("象棋棋盘，红方在下，0 手", partial=True)
    p.board_point(board, 4, 7, "chess")
    board = p.wait("象棋棋盘，红方在下，1 手", partial=True)
    p.wait("黑方行棋")
    p.board_point(board, 6, 3, "chess")
    p.board_point(board, 6, 4, "chess")
    board = p.wait("象棋棋盘，红方在下，2 手", partial=True)
    p.wait("红方行棋")
    p.board_point(board, 6, 6, "chess")
    p.board_point(board, 6, 5, "chess")
    p.wait("象棋棋盘，红方在下，3 手", partial=True)
    p.capture("xiangqi")
    p.click("悔一步", scroll=True)
    p.wait("象棋棋盘，红方在下，2 手", partial=True)
    p.click("认输", scroll=True)
    p.click("确认认输")
    p.wait("认输结束对局")
    p.passed("象棋触屏选炮、拒绝非法点、合法平炮、双方兵卒接续、撤回及认输")


def flying(p):
    p.restart()
    p.click("飞行棋", scroll=True)
    p.click("2 人")
    p.click("开始对局")
    p.wait("红方掷骰")
    p.capture("flying")
    rolled = 0
    while rolled < 80:
        p.click("掷骰子", scroll=True)
        rolled += 1
        nodes = p.nodes()
        if any("号机" in n.get("text", "") for n in nodes):
            break
    p.click("1 号机", scroll=True)
    p.click("起飞 · 1 号机", scroll=True)
    p.wait("掷骰子", scroll=True)
    p.capture("flying-launched")
    p.passed(f"飞行棋两人实掷 {rolled} 次、选中红方或黄方一号机、确认起飞与奖励骰")


def bluetooth_permissions(p):
    api = int(p.shell("getprop", "ro.build.version.sdk"))
    release = p.shell("getprop", "ro.build.version.release")
    features = p.shell("pm", "list", "features").splitlines()
    ble = "feature:android.hardware.bluetooth_le" in features
    state = p.shell("dumpsys", "bluetooth_manager")
    values = [line.strip() for line in state.splitlines()
              if re.search(r"^(enabled|state):", line.strip(), re.IGNORECASE)][:6]
    (p.folder / "bluetooth-environment.txt").write_text(
        f"Android {release}, API {api}\nBLE feature: {ble}\n" + "\n".join(values) + "\n")
    if api < 31:
        raise RuntimeError("Nearby Devices permission actions require an API 31+ image.")
    p.restart()
    p.click("联机对局", scroll=True)
    p.click("蓝牙")
    p.click("搜索", scroll=True)
    if not ble:
        p.wait("这台设备无法使用低功耗蓝牙")
        p.capture("bluetooth-unavailable")
        p.click("返回")
        p.wait("蓝牙")
        p.passed("系统未提供 BLE 控制器时，应用显示原因并允许返回")
        print("UNAVAILABLE  Virtual BLE scan and advertising require a controller", flush=True)
        return
    p.click("permission_deny_button", resource=True)
    p.wait("允许附近设备访问")
    p.capture("nearby-permission-denied")
    p.click("取消")
    p.click("搜索", scroll=True)
    p.click("permission_allow_button", resource=True)
    def wait_radio(label, unavailable=None):
        deadline = time.monotonic() + 80
        names = set()
        while time.monotonic() < deadline:
            try:
                nodes = p.nodes()
            except (ValueError, ET.ParseError, subprocess.TimeoutExpired):
                continue
            names = {line for node in nodes for field in ("text", "content-desc") for line in node.get(field, "").splitlines()}
            if label in names:
                return True
            if unavailable is not None and unavailable in names:
                return False
            for node in nodes:
                package = node.get("package", "")
                resource = node.get("resource-id", "")
                native_allow = "permissioncontroller" in package and resource.endswith("/permission_allow_button")
                native_enable = (resource == "android:id/button1" and
                                 node.get("text", "").lower() in {"yes", "allow", "turn on", "是", "允许", "打开"})
                if native_allow or native_enable:
                    left, top, right, bottom = p.bounds(node)
                    p.tap((left + right) // 2, (top + bottom) // 2)
                    break
            time.sleep(.4)
        raise AssertionError(f"Bluetooth operation did not reach {label!r}. Visible controls: {sorted(names)}")

    wait_radio("停止搜索")
    (p.folder / "bluetooth-scanning.txt").write_text(p.shell("dumpsys", "bluetooth_manager"))
    p.passed("Android 系统附近设备弹窗，在第一次拒绝后重试并允许，实际打开 BLE 搜索")
    p.click("停止搜索", scroll=True)
    p.click("创建棋桌", scroll=True)
    p.click("开房", scroll=True)
    if not wait_radio("棋桌房间", "这台设备无法开启蓝牙棋桌"):
        p.capture("bluetooth-no-advertiser")
        print("UNAVAILABLE This controller can scan but does not support room advertising", flush=True)
        return
    p.capture("bluetooth-host")
    (p.folder / "bluetooth-hosting.txt").write_text(p.shell("dumpsys", "bluetooth_manager"))
    flags = p.shell("dumpsys", "package", p.package)
    rows = [line.strip() for line in flags.splitlines() if "android.permission.BLUETOOTH_" in line and "granted=" in line]
    (p.folder / "bluetooth-permissions.txt").write_text("\n".join(rows) + "\n")
    p.passed("Android 蓝牙房主进入真实房间界面，保留运行权限状态")
    p.click("邀请")
    rect = p.wait("的邀请二维码", partial=True)
    (p.folder / "bluetooth-qr-rect.txt").write_text(" ".join(map(str, rect)) + "\n")
    p.capture("bluetooth-invitation")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--package", default="com.kc.board.android")
    parser.add_argument("--probe-jar", type=Path, help="reuse one on-device UIAutomator process; build using build-tree-probe.sh")
    parser.add_argument("--suite", choices=("local", "chess", "bluetooth", "all"), default="local")
    parser.add_argument("--reset-emulator-app", action="store_true",
                        help="clear the app's test data on the selected emulator before running")
    args = parser.parse_args()
    p = Phone(args.serial, args.output, args.package)
    if not args.serial.startswith("emulator-") or "1" not in (p.shell("getprop", "ro.kernel.qemu"), p.shell("getprop", "ro.boot.qemu")):
        raise SystemExit("Use a disposable Android emulator for these game scenarios.")
    if args.reset_emulator_app:
        assert p.shell("pm", "clear", p.package) == "Success"
    if args.probe_jar:
        p.start_probe(args.probe_jar)
    failures = {}
    cases = {"local": (gomoku, chess, flying), "chess": (chess,), "bluetooth": (bluetooth_permissions,),
             "all": (bluetooth_permissions, gomoku, chess, flying)}
    for play in cases[args.suite]:
        try:
            play(p)
        except Exception as error:
            failures[play.__name__] = str(error)
            print("FAIL", play.__name__, error, flush=True)
            try:
                p.capture("failure-" + play.__name__)
            except (subprocess.SubprocessError, OSError):
                pass
        (p.folder / "events.json").write_text(json.dumps(p.events, ensure_ascii=False, indent=2) + "\n")
    p.stop_probe()
    if failures:
        raise SystemExit(json.dumps(failures, ensure_ascii=False))


if __name__ == "__main__":
    main()
