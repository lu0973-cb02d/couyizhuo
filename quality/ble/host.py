"""Host a real Kotlin table on the independent Google Bumble GATT peripheral."""
import argparse
import asyncio
import os
from pathlib import Path
import re
import struct
from bumble.core import AdvertisingData, UUID
from bumble.device import Device
from bumble.gatt import Characteristic, CharacteristicValue, Service
from bumble.hci import Address
from bumble.transport import open_transport

SERVICE = UUID("643CC498-B612-4CD5-8465-2A759621A1F0")
RX = UUID("643CC499-B612-4CD5-8465-2A759621A1F0")
TX = UUID("643CC49A-B612-4CD5-8465-2A759621A1F0")


async def host(args):
    code, instance = args.code, args.instance
    assert re.fullmatch(r"[0-9]{4}", code) and re.fullmatch(r"[a-f0-9]{14}", instance)
    compiled = args.classes.resolve()
    cp = os.pathsep.join((str(compiled / "classes"), str(compiled / "shared.jar"), str(compiled / "kotlin-stdlib.jar")))
    core = await asyncio.create_subprocess_exec(args.java, "-Xmx64m", "-cp", cp, "com.kc.board.net.RadioAuthority",
                                                code, instance, "guest" if args.guest_resigns else "host",
                                                stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
    try:
        async with await open_transport(args.network) as channel:
            device = Device.with_hci("KBoard QA host", Address.generate_static_address(), channel.source, channel.sink)
            incoming = bytearray()
            def write(_connection, data):
                incoming.extend(data)
                while len(incoming) >= 4:
                    n = struct.unpack_from(">I", incoming)[0]
                    assert 4 <= n <= 16384
                    if len(incoming) < 4 + n:
                        return
                    core.stdin.write(b"R " + incoming[4:4 + n].hex().encode("ascii") + b"\n")
                    del incoming[:4 + n]
            rx = Characteristic(RX, Characteristic.Properties.WRITE, Characteristic.Permissions.WRITEABLE,
                                CharacteristicValue(write=write))
            tx = Characteristic(TX, Characteristic.Properties.NOTIFY, Characteristic.Permissions(0), b"")
            @tx.on(Characteristic.EVENT_SUBSCRIPTION)
            def subscribed(_bearer, notify, _indicate):
                if notify:
                    core.stdin.write(b"S\n")
            @device.on(Device.EVENT_CONNECTION)
            def connected(connection):
                @connection.on(connection.EVENT_DISCONNECTION)
                def disconnected(_reason):
                    if not core.stdin.is_closing():
                        core.stdin.write(b"D\n")
            device.add_service(Service(SERVICE, [rx, tx]))
            await device.power_on()
            advert = AdvertisingData([(AdvertisingData.FLAGS, bytes((6,))),
                                      (AdvertisingData.COMPLETE_LIST_OF_128_BIT_SERVICE_CLASS_UUIDS, SERVICE.to_bytes())])
            response = AdvertisingData([(AdvertisingData.SERVICE_DATA_128_BIT_UUID,
                    SERVICE.to_bytes() + bytes((1, 0)) + code.encode("ascii") + bytes.fromhex(instance))])
            await device.start_advertising(advertising_data=bytes(advert), scan_response_data=bytes(response))
            print(f"BLE_ROOM {code} {instance}", flush=True)
            while True:
                line = (await core.stdout.readline()).decode("ascii").strip()
                if line.startswith("F "):
                    frame = bytes.fromhex(line[2:])
                    packet = struct.pack(">I", len(frame)) + frame
                    for i in range(0, len(packet), 20):
                        await device.notify_subscribers(tx, packet[i:i + 20])
                elif line.startswith("PASS "):
                    expected = "KB2|GOMOKU|2|0:p7,7|1:p7,8|" + ("1:r" if args.guest_resigns else "0:r")
                    assert line.endswith(expected), line
                    print(line, flush=True)
                    return
                else:
                    raise AssertionError("Room authority closed before the completed turn exchange: " + line)
    finally:
        if core.returncode is None:
            core.terminate()
            await core.wait()


if __name__ == "__main__":
    opts = argparse.ArgumentParser(description=__doc__)
    opts.add_argument("--code", required=True)
    opts.add_argument("--instance", required=True)
    opts.add_argument("--network", required=True)
    opts.add_argument("--classes", type=Path, required=True, help="Directory produced by build-authority.sh")
    opts.add_argument("--java", default=os.environ.get("JAVA", "java"))
    opts.add_argument("--guest-resigns", action="store_true")
    asyncio.run(host(opts.parse_args()))
