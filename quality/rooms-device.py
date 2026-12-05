#!/usr/bin/env python3
"""Exercise the release room UI on installed Android builds. Use --help for the one- and two-device paths."""
import argparse
import importlib.util
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET
from urllib.parse import parse_qs, urlsplit

PACKAGE = "com.kc.board.android"
ACTIVITY = PACKAGE + "/com.kc.board.MainActivity"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
CODE = re.compile(r"[0-9]{4}")

class BluetoothUnavailable(Exception):
    pass


class Device:
    def __init__(self, serial, adb, output, transport):
        self.serial = serial
        self.adb = adb
        self.output = output
        self.last_xml = ""
        self.last_error = ""
        self.probe = None
        self.transport = transport

    def attach_probe(self, jar, temporary):
        source = Path(__file__).with_name("android-board-audit.py")
        spec = importlib.util.spec_from_file_location("kboard_board_audit", source)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        folder = (self.output or temporary) / (self.serial + "-probe")
        self.probe = module.Phone(self.serial, folder, PACKAGE)
        self.probe.adb = [self.adb, "-s", self.serial]
        self.probe.start_probe(jar)

    def command(self, *args, timeout=40, binary=False):
        result = subprocess.run([self.adb, "-s", self.serial, *args], check=True,
                                capture_output=True, timeout=timeout)
        return result.stdout if binary else result.stdout.decode("utf-8", errors="replace").strip()

    def tree(self):
        if self.probe is not None and self.probe.probe is not None:
            try:
                self.probe.nodes()
                self.last_xml = (self.probe.folder / "current.xml").read_text(encoding="utf-8")
                return ET.fromstring(self.last_xml)
            except (ValueError, subprocess.SubprocessError):
                if self.probe.probe is not None:
                    raise
        remote = "/data/local/tmp/kboard-room-" + uuid.uuid4().hex[:12] + ".xml"
        raw = self.command("exec-out", f"uiautomator dump {remote} >/dev/null && cat {remote} && rm -f {remote}", timeout=45)
        start, end = raw.find("<?xml"), raw.rfind("</hierarchy>")
        if start < 0 or end < start:
            raise ValueError("UI hierarchy is not ready: " + raw[-180:])
        self.last_xml = raw[start:end + len("</hierarchy>")]
        if self.output:
            self.output.mkdir(parents=True, exist_ok=True)
            (self.output / (self.serial + "-current.xml")).write_text(self.last_xml, encoding="utf-8")
        return ET.fromstring(self.last_xml)

    @staticmethod
    def bounds(node):
        match = BOUNDS.fullmatch(node.get("bounds", ""))
        if match:
            left, top, right, bottom = map(int, match.groups())
            if right > left and bottom > top:
                return left, top, right, bottom
        return None

    @staticmethod
    def names(node):
        return [token.strip() for key in ("text", "content-desc")
                for token in node.get(key, "").splitlines() if token.strip()]

    @staticmethod
    def matches(node, label):
        if callable(label):
            return label(node)
        return label in Device.names(node)

    def swipe(self, up=True):
        window = None
        if self.last_xml:
            root_node = next(ET.fromstring(self.last_xml).iter("node"), None)
            if root_node is not None:
                window = self.bounds(root_node)
        if window is None:
            sizes = re.findall(r"(\d+)x(\d+)", self.command("shell", "wm", "size"))
            window = (0, 0, *map(int, sizes[-1]))
        left, top, right, bottom = window
        x = round(left + (right - left) * .45)
        low, high = round(top + (bottom - top) * .76), round(top + (bottom - top) * .32)
        start, end = (low, high) if up else (high, low)
        if getattr(self.probe, "probe_input", False):
            self.probe.swipe(x, start, x, end, 420)
        else:
            self.command("shell", "input", "swipe", str(x), str(start), str(x), str(end), "420")

    def locate(self, label, *, scroll=False, timeout=85):
        deadline = time.monotonic() + timeout
        attempts = 0
        while time.monotonic() < deadline:
            try:
                root = self.tree()
                nodes = list(root.iter("node"))
                texts = {name for node in nodes for name in self.names(node)}
                if self.transport == "ble":
                    if any("这台设备无法" in value and "蓝牙" in value for value in texts):
                        raise BluetoothUnavailable(f"{self.serial} has no usable BLE peripheral/central capability for this role")
                    if any(word in value.lower() for value in texts for word in (
                            "nearby device", "bluetooth", "location", "附近的设备", "蓝牙权限", "定位权限",
                            "turn on", "开启蓝牙", "打开设备蓝牙")):
                        allow = next((node for node in nodes if
                                      node.get("resource-id", "").endswith(("/permission_allow_button", "/permission_allow_foreground_only_button"))
                                      or (node.get("resource-id") == "android:id/button1" and
                                          {"允许", "Allow", "ALLOW", "是", "Yes"} & set(self.names(node)))), None)
                        if allow is not None:
                            self.tap(allow)
                            time.sleep(.5)
                            continue
                system_busy = any(
                    ("System UI isn't responding" in value or "系统界面无响应" in value or
                     "System UI isn’t responding" in value or "Process system isn't responding" in value)
                    for node in nodes for value in self.names(node)
                )
                if system_busy:
                    wait_button = next((node for node in nodes if {"Wait", "等待"} & set(self.names(node))), None)
                    if wait_button is not None:
                        print(self.serial, "Android system UI was busy; waiting for it to recover", flush=True)
                        self.tap(wait_button)
                        time.sleep(1)
                        continue
                for node in nodes:
                    if self.bounds(node) and self.matches(node, label):
                        return node
                if scroll and attempts in (1, 2, 3, 5, 6, 7):
                    self.swipe(up=attempts <= 3)
            except (ValueError, ET.ParseError, subprocess.SubprocessError) as err:
                self.last_error = str(err)
            attempts += 1
            time.sleep(.5)
        visible = []
        if self.last_xml:
            visible = [name for node in ET.fromstring(self.last_xml).iter("node") for name in self.names(node)][:32]
        raise AssertionError(f"{self.serial} could not locate {label!r}; last hierarchy error={self.last_error}; visible={visible}")

    def click(self, label, *, scroll=True, timeout=85):
        print(self.serial, "tap", str(label), flush=True)
        node = self.locate(label, scroll=scroll, timeout=timeout)
        if node.get("enabled") == "false":
            raise AssertionError("Control is disabled: " + str(label))
        self.tap(node)

    def tap(self, node, x=.5, y=.5):
        left, top, right, bottom = self.bounds(node)
        point = round(left + (right-left)*x), round(top + (bottom-top)*y)
        if getattr(self.probe, "probe_input", False):
            self.probe.tap(*point)
        else:
            self.command("shell", "input", "tap", *map(str, point))

    def back(self):
        if getattr(self.probe, "probe_input", False):
            self.probe.back()
        else:
            self.command("shell", "input", "keyevent", "KEYCODE_BACK")

    def capture(self, label):
        if not self.output:
            return
        self.output.mkdir(parents=True, exist_ok=True)
        base = self.output / (self.serial + "-" + label)
        base.with_suffix(".xml").write_text(self.last_xml, encoding="utf-8")
        screenshot = base.with_suffix(".png").resolve()
        if self.serial.startswith("emulator-"):
            with tempfile.TemporaryDirectory(dir=screenshot.parent) as temporary:
                frame = Path(temporary) / "screen.png"
                try:
                    self.command("emu", "screenrecord", "screenshot", str(frame), timeout=8)
                    if frame.read_bytes()[:8] == b"\x89PNG\r\n\x1a\n":
                        frame.replace(screenshot)
                        return
                except (OSError, subprocess.SubprocessError):
                    pass
        screenshot.write_bytes(self.command("exec-out", "screencap", "-p", binary=True))

    def enter_rooms(self):
        print(self.serial, "opening the installed application", flush=True)
        if self.transport == "ble":
            if "feature:android.hardware.bluetooth_le" not in self.command("shell", "pm", "list", "features").splitlines():
                raise BluetoothUnavailable(f"{self.serial} does not expose android.hardware.bluetooth_le")
        self.command("shell", "am", "start", "-W", "-f", "0x10008000", "-n", ACTIVITY, timeout=90)
        self.click("联机对局", scroll=True)
        self.locate("蓝牙", scroll=True)
        self.click("Wi-Fi / 热点" if self.transport == "lan" else "蓝牙")

    def leave_owned_room(self, host):
        self.click("解散棋桌" if host else "离开棋桌")
        self.locate("解散这张棋桌？" if host else "离开这张棋桌？")
        self.click("解散棋桌" if host else "离开棋桌", scroll=False)
        self.locate("联机对局", scroll=True)
        self.locate("创建棋桌", scroll=True)
        if self.has_visible("返回当前房间"):
            raise AssertionError("The departed room is still offered as the current room")

    def has_visible(self, label):
        return any(self.bounds(node) and self.matches(node, label)
                   for node in ET.fromstring(self.last_xml).iter("node"))

    def retained_room(self, code, role, status):
        self.locate("联机对局", scroll=True)
        self.locate("房间 " + code)
        self.locate(lambda node: any(role in line and status in line for line in self.names(node)))
        self.locate("返回当前房间")
        if any(self.has_visible(label) for label in ("创建棋桌", "搜索", "输入房间码或扫码")):
            raise AssertionError("The active room can be replaced from the directory")

    def visit_home_with_room(self, code, role, status, label, toolbar_first, foreign_invite=False):
        self.locate("棋桌房间", scroll=True)
        if toolbar_first:
            self.click("返回")
        else:
            self.back()
        self.retained_room(code, role, status)
        self.capture(label + "-nearby")
        if toolbar_first:
            self.back()
        else:
            self.click("返回")
        self.locate("联机对局", scroll=True)
        self.locate("Wi-Fi / 热点 · 蓝牙")
        self.capture(label + "-home")
        self.click("联机对局")
        self.retained_room(code, role, status)
        if foreign_invite:
            other = "0001" if code != "0001" else "0002"
            self.open_link(f"kboard://room/{other}/{self.transport}/00000000000001")
            self.locate(lambda node: any("收到房间 " + other + " 的邀请" in line for line in self.names(node)), scroll=True)
            self.click("忽略邀请")
            self.retained_room(code, role, status)
        self.click("返回当前房间")
        self.locate("棋桌房间", scroll=True)
        if self.code() != code:
            raise AssertionError("The room identity changed after navigating through Nearby and Home")
        self.locate(lambda node: any(line.endswith(" · " + role) for line in self.names(node)), scroll=True)
        print("PASS", label, "lobby → nearby → home → nearby → same lobby;", code, role, status, flush=True)

    def enter_code(self, value):
        self.click("输入房间码或扫码")
        node = self.locate(lambda item: item.get("class") == "android.widget.EditText")
        self.tap(node)
        self.command("shell", "input", "text", value)
        ime = self.command("shell", "dumpsys", "input_method")
        if re.search(r"m(?:InputShown|IsInputViewShown)=true", ime):
            self.back()
        self.click("查找并加入")

    def code(self):
        field = self.locate(lambda node: any(CODE.fullmatch(t) for t in self.names(node)), scroll=True)
        return next(t for t in self.names(field) if CODE.fullmatch(t))

    def open_link(self, uri):
        self.command("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                     "-d", shlex.quote(uri), "-p", PACKAGE, timeout=90)

    def board(self, moves, full=False):
        marker = f"五子棋棋盘，{moves} 手"
        def matches(node):
            if not any(name.startswith(marker) for name in self.names(node)):
                return False
            left, top, right, bottom = self.bounds(node)
            return not full or abs((right - left) - (bottom - top)) <= 3
        return self.locate(matches, scroll=True, timeout=85)

    def turn_controls(self, own_turn):
        labels = ("按坐标落子", "认输")
        for attempt in range(7):
            try:
                root = self.tree()
            except (ValueError, ET.ParseError, subprocess.SubprocessError):
                time.sleep(.35)
                continue
            parents = {child: parent for parent in root.iter() for child in parent}
            buttons = {}
            for node in root.iter("node"):
                for label in labels:
                    if not self.matches(node, label) or not self.bounds(node):
                        continue
                    target = node
                    while target in parents and target.get("clickable") != "true":
                        target = parents[target]
                    if self.bounds(target) and target.get("clickable") == "true":
                        buttons[label] = target
            if set(buttons) == set(labels):
                coords, resign = (buttons[label] for label in labels)
                if (coords.get("enabled") == "true") != own_turn or resign.get("enabled") != "true":
                    raise AssertionError("The coordinate or resign control is enabled on the wrong turn")
                ca, cb = self.bounds(coords), self.bounds(resign)
                if cb[1] < ca[3] - 2:
                    raise AssertionError("The resign control overlaps or precedes coordinate entry")
                if not own_turn:
                    self.tap(coords)
                    self.locate("按坐标落子", timeout=15)
                    if any(self.matches(n, "确认认输？") or self.matches(n, "坐标落子")
                           for n in ET.fromstring(self.last_xml).iter("node")):
                        raise AssertionError("Tapping disabled coordinates opened a dialog")
                self.capture("guest-own-controls" if own_turn else "guest-wait-controls")
                print("PASS", "own" if own_turn else "opponent", "turn controls:", ca, cb,
                      "coordinate enabled=" + coords.get("enabled"), "resign enabled=" + resign.get("enabled"), flush=True)
                return ca[2] - ca[0], cb[2] - cb[0], cb[1] - ca[1]
            if attempt < 6:
                self.swipe(up=attempt < 3)
                time.sleep(.25)
        raise AssertionError("Coordinate entry and resign were not both present on the board")

    def check_rotation(self, code):
        keys = ("accelerometer_rotation", "user_rotation")
        old = {key: self.command("shell", "settings", "get", "system", key) for key in keys}
        def rotation():
            info = self.command("shell", "dumpsys", "input")
            actual = re.search(r"SurfaceOrientation:\s*(\d)", info)
            if actual:
                return int(actual.group(1))
            info = self.command("shell", "dumpsys", "window", "displays")
            actual = re.search(r"(?:mCurrentRotation|mRotation)=(?:ROTATION_)?(\d+)", info)
            if not actual:
                raise AssertionError("Android did not report the current display rotation")
            value = int(actual.group(1))
            return value // 90 if value > 3 else value
        desired = 0 if rotation() == 1 else 1
        try:
            self.command("shell", "settings", "put", "system", keys[0], "0")
            self.command("shell", "settings", "put", "system", keys[1], str(desired))
            stop = time.monotonic() + 45
            while rotation() != desired:
                if time.monotonic() >= stop:
                    raise AssertionError("Android did not rotate its display")
                time.sleep(.7)
            if self.code() != code:
                raise AssertionError("room identity changed during recreation")
        finally:
            for key in reversed(keys):
                if old[key] == "null":
                    self.command("shell", "settings", "delete", "system", key)
                else:
                    self.command("shell", "settings", "put", "system", key, old[key])
        self.locate("棋桌房间", scroll=True)

    def check_ble_access(self):
        self.click("蓝牙")
        self.click("搜索")
        deny_labels = {"拒绝", "不允许", "Deny", "DENY", "Don’t allow", "Don’t Allow", "Don't allow"}
        outcomes = {"这台设备无法使用低功耗蓝牙", "打开系统定位", "打开蓝牙", "允许附近设备访问", "停止搜索"}
        prompt = self.locate(lambda node: bool((deny_labels | outcomes) & set(self.names(node))) or
                             "permission_deny_button" in node.get("resource-id", ""))
        visible = set(self.names(prompt))
        if visible & deny_labels or "permission_deny_button" in prompt.get("resource-id", ""):
            self.tap(prompt)
            self.locate("允许附近设备访问")
            self.click("取消")
            print("PASS denied Bluetooth discovery permission remains recoverable", flush=True)
        elif "停止搜索" in visible:
            self.tap(prompt)
            print("PASS Bluetooth discovery can be stopped", flush=True)
        elif "这台设备无法使用低功耗蓝牙" in visible:
            self.click("返回", scroll=False)
            print("PASS Bluetooth hardware absence is explained", flush=True)
        else:
            self.click("取消")
            print("PASS disabled Bluetooth or location gate is dismissible", flush=True)
        self.click("Wi-Fi / 热点")


def check_rooms(host, guest, rotate, ble_access, resume_lobby):
    if not resume_lobby:
        host.enter_rooms()
        if ble_access:
            host.check_ble_access()
        host.click("创建棋桌")
        host.click("五子棋")
        host.click("棋手" if guest else "观众")
        host.click("开房")
    host.locate("棋桌房间", scroll=True)
    code = host.code()
    host.capture("lobby")
    print("PASS", "resume an existing" if resume_lobby else "create a", host.transport.upper(), "host room with four-digit code", flush=True)

    host.click("邀请")
    host.locate("房间 " + code + " 的邀请二维码")
    host.click(lambda node: bool({"复制房间码", "已复制房间码"} & set(host.names(node))))
    host.locate("已复制房间码")
    host.capture("invitation")
    host.click("完成")
    other = "0001" if code != "0001" else "0002"
    host.open_link("kboard://room/" + other + "/" + host.transport + "/00000000000001")
    host.click("忽略邀请")
    assert host.code() == code, "opening another invitation displaced the active room"
    print("PASS opening an external invitation preserves the currently hosted table", flush=True)
    host.visit_home_with_room(code, "房主 · 黑方" if guest else "房主 · 观众", "等候开局",
                              "host-lobby", toolbar_first=True)
    if rotate:
        host.check_rotation(code)
        print("PASS Android reported a new display orientation, and the same room survived", flush=True)
    print("PASS invitation QR, copy, navigation and room identity", flush=True)

    if guest:
        guest.enter_rooms()
        guest.enter_code(code)
        guest.locate("棋桌房间", timeout=82)
        assert guest.code() == code, "guest joined a different room"
        host.click("准备")
        guest.click("准备")
        next_control = host.locate(lambda node: "开始对局" in Device.names(node) or any(
            text.startswith("五子棋棋盘，") for text in Device.names(node)))
        if "开始对局" in Device.names(next_control):
            host.tap(next_control)
        host.tap(host.board(0, full=True))
        guest.tap(guest.board(1, full=True), x=.565)
        host.board(2)
        guest.board(2)
        host.capture("two-moves")
        guest.capture("two-moves")
        print("PASS real", host.transport.upper(), "discovery by code, two players ready and two synchronized moves", flush=True)
        guest.back()
        guest.locate("棋桌房间")
        guest.click("回到棋盘")
        guest.board(2)
        guest.click("认输")
        guest.click("确认认输")
        host.locate("黑方获胜", scroll=True, timeout=85)
        guest.locate("黑方获胜", scroll=True, timeout=85)
        host.back()
        guest.back()
        host.click("回到等候室")
        guest.locate("准备", scroll=True)
        guest.leave_owned_room(False)
        print("PASS guest navigation, authoritative surrender and reset for next game", flush=True)
    else:
        host.locate(lambda node: any("房主 · 观众" in item for item in Device.names(node)), scroll=True)
        host.click("申请上场")
        host.locate("准备", scroll=True)
        host.click("让座并观战")
        host.locate("申请上场", scroll=True)
        print("PASS hosting as spectator, claiming a seat and returning it", flush=True)

    host.leave_owned_room(True)
    print("PASS explicit room closure", flush=True)
    host.open_link("kboard://room/0042")
    host.locate("凭码加入")
    host.locate(lambda node: node.get("class") == "android.widget.EditText" and "0042" in host.names(node))
    host.click("取消", scroll=False)
    host.locate("联机对局")
    print("PASS old invitation deep link preserves leading zeros and waits for confirmation", flush=True)

def check_guest(device, code, invitation, check_controls, check_navigation):
    """The reference room in the other process uses the actual Android transport and plays the opening stone."""
    device.enter_rooms()
    if invitation:
        device.open_link(invitation)
        parsed = urlsplit(invitation)
        endpoint = parse_qs(parsed.query).get("endpoint", [None])[0]
        bare_address = parsed.path == "/direct"
        device.locate("通过地址直连" if endpoint else "凭码加入")
        if endpoint:
            device.locate(lambda item: item.get("class") == "android.widget.EditText" and endpoint in device.names(item), scroll=True)
        if not bare_address:
            device.locate(lambda item: item.get("class") == "android.widget.EditText" and code in device.names(item), scroll=True)
        device.click("连接此地址" if endpoint else "查找并加入")
        if bare_address:
            device.locate("确认加入这张棋桌？")
            device.locate(lambda node: any(code in line for line in device.names(node)))
            device.click("确认加入")
    else:
        device.enter_code(code)
    device.locate("棋桌房间", scroll=True)
    assert device.code() == code, "the discovery result has a different room code"
    device.locate(lambda node: any(name.endswith(" · 白方") for name in device.names(node)), scroll=True)
    device.capture("guest-lobby")
    how = "verified invitation" if invitation else "four-digit code"
    print("PASS production guest discovered the reference host by", how, "and joined the white seat", flush=True)
    if check_navigation:
        device.visit_home_with_room(code, "白方", "等候开局", "guest-lobby", toolbar_first=False)
    device.click("准备")
    device.board(1)
    own_layout = device.turn_controls(True) if check_controls else None
    first_stone = device.board(1, full=True)
    device.tap(first_stone, x=.565)
    device.board(2)
    device.capture("guest-two-moves")
    print("PASS real host opening arrived; a touch from the white side advanced the synchronized board to two moves", flush=True)
    if check_controls:
        waiting_layout = device.turn_controls(False)
        if any(abs(before - after) > 3 for before, after in zip(own_layout, waiting_layout)):
            raise AssertionError("Coordinate entry or resign changed relative position when the turn changed")
        print("PASS the disabled coordinate action kept its space above the enabled resign action", flush=True)
    if check_navigation:
        device.click("返回")
        device.visit_home_with_room(code, "白方", "对局中", "guest-game", toolbar_first=True, foreign_invite=True)
        device.click("回到棋盘")
        device.board(2)
        device.capture("guest-resumed-board")
        print("PASS board → lobby → nearby → home and back preserved two moves and the active white seat", flush=True)
    device.click("认输")
    device.click("确认认输")
    device.locate("黑方获胜", scroll=True)
    device.capture("guest-result")
    print("PASS production guest received the host's authoritative black win after resigning", flush=True)
    device.back()
    device.locate("棋桌房间", scroll=True)
    device.leave_owned_room(False)
    print("PASS guest returned to the room and explicitly left it", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default=os.getenv("ANDROID_SERIAL"), help="ADB serial of the host device")
    parser.add_argument("--guest", help="Optional second device with working multicast LAN visibility to the host")
    parser.add_argument("--join-code", type=str, help="Use the production UI as white against a real, already-hosted Gomoku reference room")
    parser.add_argument("--invite-uri", help="Open the matching reference room invitation through Android's intent dispatcher")
    parser.add_argument("--check-turn-controls", action="store_true", help="Check that coordinate entry remains in place but disabled on the opponent's turn")
    parser.add_argument("--check-room-navigation", action="store_true", help="Check toolbar and system back, Home re-entry and seat preservation against the reference host")
    parser.add_argument("--transport", choices=("lan", "ble"), default="lan", help="Use LAN discovery/TCP or BLE advertising/scanning/GATT")
    parser.add_argument("--rotate", action="store_true", help="Verify the room survives activity recreation")
    parser.add_argument("--resume-lobby", action="store_true", help="Resume a previous audit on its still-open single-device observer room")
    parser.add_argument("--ble-access", action="store_true", help="Exercise the Bluetooth availability or Android permission gate before LAN")
    parser.add_argument("--artifacts", type=Path, help="Save screen and accessibility evidence to this directory")
    parser.add_argument("--tree-probe", type=Path, help="Optional JAR from build-tree-probe.sh to reuse one UIAutomator session per device")
    parser.add_argument("--adb", default=os.getenv("ADB") or shutil.which("adb") or "adb")
    args = parser.parse_args()
    if not args.host or args.guest == args.host:
        parser.error("Provide a host serial and use a different serial for the guest")
    if args.ble_access and args.transport == "ble":
        parser.error("Run the permission-refusal check on the LAN scenario separately from a BLE game")
    if args.resume_lobby and (args.guest or args.ble_access):
        parser.error("Only resume the previous single-device observer room")
    if args.join_code is not None and (not CODE.fullmatch(args.join_code) or args.guest or args.resume_lobby or args.ble_access):
        parser.error("--join-code needs exactly four ASCII digits and one guest UI device")
    if args.check_turn_controls and not args.join_code:
        parser.error("--check-turn-controls requires a reference host to hold black's second turn")
    if args.check_room_navigation and not args.join_code:
        parser.error("--check-room-navigation is for the reference-host guest scenario")
    if args.invite_uri:
        uri = urlsplit(args.invite_uri)
        scoped = re.fullmatch(rf"/{args.join_code}/{args.transport}/[0-9a-f]{{14}}", uri.path)
        query = parse_qs(uri.query)
        endpoint = query.get("endpoint", [])
        valid_query = not uri.query or (args.transport == "lan" and set(query) == {"endpoint"} and len(endpoint) == 1)
        if not (args.join_code and uri.scheme == "kboard" and uri.netloc == "room" and not uri.fragment and
                valid_query and (scoped or (uri.path == "/direct" and endpoint))):
            parser.error("--invite-uri needs a corresponding room invitation or a LAN endpoint")
    host = Device(args.host, args.adb, args.artifacts, args.transport)
    guest = Device(args.guest, args.adb, args.artifacts, args.transport) if args.guest else None
    with tempfile.TemporaryDirectory() as temp:
        try:
            if args.tree_probe:
                for device in (host, guest):
                    if device:
                        device.attach_probe(args.tree_probe, Path(temp))
            if args.join_code is None:
                check_rooms(host, guest, args.rotate, args.ble_access, args.resume_lobby)
            else:
                check_guest(host, args.join_code, args.invite_uri, args.check_turn_controls, args.check_room_navigation)
        except BluetoothUnavailable as err:
            print("SKIP BLE system does not expose the required radio capability:", err, file=sys.stderr)
            raise SystemExit(77)
        except Exception:
            for device in (host, guest):
                if device:
                    try:
                        device.capture("failure")
                    except Exception as capture_error:
                        print(capture_error, file=sys.stderr)
            raise
        finally:
            for device in (host, guest):
                if device and device.probe is not None:
                    device.probe.stop_probe()


if __name__ == "__main__":
    main()
