#!/usr/bin/env python3
"""Exercise the normal Android release UI as a non-host player against the supplied BLE room invitation."""
import argparse
import importlib.util
import os
from pathlib import Path
import re
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--invite", required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--tree-probe", type=Path)
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    args = parser.parse_args()
    fields = re.fullmatch(r"kboard://room/([0-9]{4})/ble/([a-f0-9]{14})", args.invite)
    if not fields:
        parser.error("Supply the invitation for the host that is participating in this test.")
    source = Path(__file__).resolve().parents[1] / "rooms-device.py"
    spec = importlib.util.spec_from_file_location("kboard_room_ui", source)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    guest = module.Device(args.serial, args.adb, args.artifacts, "ble")
    with tempfile.TemporaryDirectory() as temporary:
        try:
            guest.command("shell", "am", "force-stop", module.PACKAGE)
            if args.tree_probe:
                guest.attach_probe(args.tree_probe, Path(temporary))
            guest.enter_rooms()
            guest.open_link(args.invite)
            guest.locate("凭码加入")
            guest.click("查找并加入")
            guest.locate("棋桌房间", timeout=100)
            assert guest.code() == fields[1]
            guest.capture("guest-lobby")
            guest.click("准备")
            board = guest.board(1)
            guest.capture("host-first-stone")
            guest.tap(board, x=.565, y=.5)
            guest.board(2)
            guest.capture("client-white-stone")
            guest.click("认输")
            guest.click("确认认输")
            guest.locate("黑方获胜", timeout=80)
            guest.capture("client-resignation")
            guest.back()
            guest.locate("棋桌房间")
            guest.leave_owned_room(False)
            print("PASS Release Android guest joined the invited BLE room, received the host's black stone, "
                  "played white on the real screen, resigned, saw black win and left")
        except Exception:
            guest.capture("failure")
            raise
        finally:
            if guest.probe is not None:
                guest.probe.stop_probe()


if __name__ == "__main__":
    main()
