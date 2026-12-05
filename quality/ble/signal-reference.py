"""Advertise or observe a distinct QA room over an actual Bumble HCI transport."""
import argparse
import asyncio
import re

from bumble.core import AdvertisingData, UUID
from bumble.device import Device
from bumble.hci import Address, Phy
from bumble.transport import open_transport

SERVICE = UUID("643CC498-B612-4CD5-8465-2A759621A1F0")


async def run(args):
    if not re.fullmatch(r"[0-9]{4}", args.code) or not re.fullmatch(r"[a-f0-9]{14}", args.instance):
        raise ValueError("The QA room requires a four-digit code and a seven-byte instance.")
    payload = SERVICE.to_bytes() + bytes((1, 0)) + args.code.encode("ascii") + bytes.fromhex(args.instance)
    async with await open_transport(args.network) as transport:
        radio = Device.with_hci("KBoard signal reference", Address.generate_static_address(), transport.source, transport.sink)
        await radio.power_on()
        if args.role == "advertise":
            primary = AdvertisingData([
                (AdvertisingData.FLAGS, bytes((6,))),
                (AdvertisingData.COMPLETE_LIST_OF_128_BIT_SERVICE_CLASS_UUIDS, SERVICE.to_bytes()),
            ])
            response = AdvertisingData([(AdvertisingData.SERVICE_DATA_128_BIT_UUID, payload)])
            await radio.start_advertising(advertising_data=bytes(primary), scan_response_data=bytes(response))
            print("BLE_ROOM", args.code, args.instance, str(radio.random_address), flush=True)
        else:
            last = None

            @radio.on(Device.EVENT_ADVERTISEMENT)
            def observed(record):
                nonlocal last
                fields = record.data.get_all(AdvertisingData.SERVICE_DATA_128_BIT_UUID, raw=True)
                if payload in fields and record.rssi != last:
                    last = record.rssi
                    print("RX_DBM", record.rssi, args.code, args.instance, str(record.address), flush=True)

            await radio.start_scanning(active=True, filter_duplicates=False, scanning_phys=(Phy.LE_1M,))
            print("SCANNER_READY", flush=True)
        await asyncio.Event().wait()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("role", choices=("advertise", "observe"))
    cli.add_argument("--network", required=True)
    cli.add_argument("--code", required=True)
    cli.add_argument("--instance", required=True)
    asyncio.run(run(cli.parse_args()))
