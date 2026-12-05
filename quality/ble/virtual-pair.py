#!/usr/bin/env python3
"""Run the production Kotlin room authority and an independent BLE peer on two separate virtual controllers."""
import argparse
from pathlib import Path
import secrets
import subprocess
import sys
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--network", required=True, help="Bumble Android netsim transport with a host and port, without a device name")
    parser.add_argument("--classes", required=True, type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--artifacts", required=True, type=Path)
    parser.add_argument("--resigner", choices=("host", "guest"), default="guest")
    args = parser.parse_args()
    if not args.network.startswith("android-netsim:") or "," in args.network:
        parser.error("Supply android-netsim:HOST:PORT for the shared virtual radio scene.")
    args.artifacts.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parent
    code, instance = f"{secrets.randbelow(10000):04}", secrets.token_hex(7)
    host_log = args.artifacts / "host.txt"
    guest_log = args.artifacts / "guest.txt"
    host_args = [sys.executable, "-u", root / "host.py", "--classes", args.classes, "--java", args.java,
                 "--code", code, "--instance", instance, "--network", args.network + ",name=board-host-" + instance]
    guest_args = [sys.executable, "-u", root / "guest.py", "--invite", f"kboard://room/{code}/ble/{instance}",
                  "--network", args.network + ",name=board-guest-" + instance]
    if args.resigner == "guest":
        host_args.append("--guest-resigns")
    else:
        guest_args.append("--host-instrumentation")
    with host_log.open("wb") as stream:
        host = subprocess.Popen(host_args, stdout=stream, stderr=subprocess.STDOUT)
    try:
        until = time.monotonic() + 35
        while f"BLE_ROOM {code} {instance}" not in host_log.read_text(errors="replace"):
            if host.poll() is not None or time.monotonic() >= until:
                raise RuntimeError("GATT peripheral failed to start. " + host_log.read_text(errors="replace")[-1400:])
            time.sleep(.2)
        with guest_log.open("wb") as stream:
            subprocess.run(guest_args, stdout=stream, stderr=subprocess.STDOUT, timeout=175, check=True)
        if host.wait(timeout=25):
            raise RuntimeError("GATT peripheral did not complete the game.")
        expected = "KB2|GOMOKU|2|0:p7,7|1:p7,8|" + ("1:r" if args.resigner == "guest" else "0:r")
        if "PASS " + expected not in host_log.read_text() or "acknowledged resignation" not in guest_log.read_text():
            raise RuntimeError("The radio peers did not agree on the completed game.")
        print("PASS two independent virtual BLE controllers completed " + expected)
    finally:
        if host.poll() is None:
            host.terminate()
            host.wait(timeout=10)


if __name__ == "__main__":
    main()
