#!/usr/bin/env python3
"""Test production Bluetooth room controllers on two idle Android 12+ devices with matching debug and androidTest APKs installed."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time


PACKAGE = "com.kc.board.android"
RUNNER = PACKAGE + ".test/com.kc.board.qa.DeviceChecks"


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--host", required=True, help="adb serial for the BLE peripheral")
    args.add_argument("--guest", required=True, help="different adb serial for the BLE central")
    args.add_argument("--artifacts", type=Path, required=True)
    args.add_argument("--adb", default=os.getenv("ADB") or shutil.which("adb") or "adb")
    options = args.parse_args()
    if options.host == options.guest:
        args.error("Provide two different devices.")
    options.artifacts.mkdir(parents=True, exist_ok=True)

    def shell(serial, *words):
        return subprocess.check_output([options.adb, "-s", serial, "shell", *words], text=True, timeout=45)

    def preflight(serial, role):
        feature = "feature:android.hardware.bluetooth_le"
        sdk = int(shell(serial, "getprop", "ro.build.version.sdk").strip())
        if sdk < 31 or feature not in shell(serial, "pm", "list", "features").splitlines():
            print(f"SKIP {serial} has API {sdk} or lacks {feature}", file=sys.stderr)
            raise SystemExit(77)
        system = shell(serial, "dumpsys", "bluetooth_manager")
        package = shell(serial, "dumpsys", "package", PACKAGE)
        runtime = [line.strip() for line in package.splitlines() if "android.permission.BLUETOOTH_" in line and "granted=" in line]
        (options.artifacts / (role + "-permission.txt")).write_text(
            f"API {sdk}\n" + "\n".join(runtime) + "\n", encoding="utf-8"
        )
        (options.artifacts / (role + "-initial-radio.txt")).write_text(system, encoding="utf-8")
        needs = ("CONNECT", "ADVERTISE" if role == "host" else "SCAN")
        for permission in needs:
            if not any("android.permission.BLUETOOTH_" + permission + ": granted=true" in line for line in runtime):
                raise SystemExit(f"{serial}: allow Nearby devices in the test app for its {role} role.")

    def body(path):
        return path.read_text(encoding="utf-8", errors="replace")

    participants = ((options.host, "host"), (options.guest, "guest"))
    for serial, role in participants:
        preflight(serial, role)
    children = []

    def start(serial, role, *params):
        path = options.artifacts / (role + "-instrument.txt")
        with path.open("wb") as log:
            proc = subprocess.Popen([options.adb, "-s", serial, "shell", "am", "instrument", "-w", "-r",
                                     "-e", "part", "ble" + role.title(), *params, RUNNER],
                                    stdout=log, stderr=subprocess.STDOUT)
        children.append((serial, proc, path))
        return proc, path

    try:
        host, host_log = start(options.host, "host")
        deadline = time.monotonic() + 150
        while True:
            announced = re.search(r"BLE_ROOM (\d{4}) ([\da-f]{14})", body(host_log))
            if announced:
                break
            if host.poll() is not None or time.monotonic() >= deadline:
                raise RuntimeError("Host did not initialize its BLE room. " + body(host_log)[-2000:])
            time.sleep(.4)
        code, instance = announced.groups()
        guest, guest_log = start(options.guest, "guest", "-e", "code", code, "-e", "instance", instance)
        deadline = time.monotonic() + 360
        while any(p.poll() is None for _, p, _ in children):
            for _, p, log in children:
                if p.poll() is not None and (p.returncode or "failures=0" not in body(log)):
                    raise RuntimeError(log.name + " failed. " + body(log)[-2200:])
            if time.monotonic() >= deadline:
                raise TimeoutError("The two-device GATT game did not finish in six minutes.")
            time.sleep(.5)
        hashes = []
        for _, proc, log in children:
            raw = body(log)
            result = re.search(r"BLE_STATE ([\da-f]{64})", raw)
            if proc.returncode or not result or "failures=0" not in raw or "INSTRUMENTATION_CODE: -1" not in raw:
                raise RuntimeError(log.name + " did not complete successfully. " + raw[-2200:])
            hashes.append(result.group(1))
        if hashes[0] != hashes[1] or f"BLE_DISCOVERED {code} {instance}" not in body(guest_log):
            raise RuntimeError("Different room announcement or final game on the two devices.")
        print("PASS Two Android BLE controllers discovered the same advertisement, exchanged signed seats, "
              "synchronized black and white moves over GATT and agreed on the resignation. SHA-256 " + hashes[0])
    finally:
        for _, proc, _ in children:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)
        for serial, role in participants:
            try:
                (options.artifacts / (role + "-final-radio.txt")).write_text(
                    shell(serial, "dumpsys", "bluetooth_manager"), encoding="utf-8")
            except (OSError, subprocess.SubprocessError):
                pass


if __name__ == "__main__":
    main()
