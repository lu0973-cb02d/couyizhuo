"""A guest on an independent Google Bumble controller for one invitation created by the test Android host."""
import argparse
import asyncio
import io
import re
import struct
from bumble.core import AdvertisingData, UUID
from bumble.device import Device, Peer
from bumble.hci import Address, Phy
from bumble.transport import open_transport
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


SERVICE = UUID("643CC498-B612-4CD5-8465-2A759621A1F0")
RX = UUID("643CC499-B612-4CD5-8465-2A759621A1F0")
TX = UUID("643CC49A-B612-4CD5-8465-2A759621A1F0")
WIRE = b"KB\x01"


def string(value):
    raw = value.encode("utf-8")
    return struct.pack(">I", len(raw)) + raw


def uint(reader):
    return struct.unpack(">I", reader.read(4))[0]


def text(reader):
    size = uint(reader)
    value = reader.read(size)
    assert len(value) == size
    return value.decode("utf-8")


async def guest(uri, network, host_instrumentation):
    room = re.fullmatch(r"kboard://room/([0-9]{4})/ble/([a-f0-9]{14})", uri)
    if not room:
        raise ValueError("Supply the invitation from this Android test host.")
    code, instance = room.groups()
    advertisement = SERVICE.to_bytes() + bytes((1, 0)) + code.encode("ascii") + bytes.fromhex(instance)
    async with await open_transport(network) as transport:
        device = Device.with_hci("棋桌互操作测试", Address.generate_static_address(), transport.source, transport.sink)
        await device.power_on()
        found = asyncio.get_running_loop().create_future()

        @device.on(Device.EVENT_ADVERTISEMENT)
        def see(record):
            fields = record.data.get_all(AdvertisingData.SERVICE_DATA_128_BIT_UUID, raw=True)
            if advertisement in fields and not found.done():
                found.set_result(record.address)

        await device.start_scanning(active=True, scanning_phys=(Phy.LE_1M,))
        address = await asyncio.wait_for(found, timeout=55)
        await device.stop_scanning()
        print("PASS Independent active scanner received the exact invited room", flush=True)
        connection = await device.connect(address, timeout=30)
        try:
            peer = Peer(connection)
            service, = await peer.discover_services((SERVICE,))
            chars = {c.uuid: c for c in await service.discover_characteristics()}
            assert RX in chars and TX in chars
            incoming = asyncio.Queue()
            awaiting = bytearray()
            def receive(fragment):
                awaiting.extend(fragment)
                while len(awaiting) >= 4:
                    size = struct.unpack_from(">I", awaiting)[0]
                    assert 4 <= size <= 524288
                    if len(awaiting) < 4 + size:
                        return
                    payload = bytes(awaiting[4:4 + size])
                    del awaiting[:4 + size]
                    assert payload[:3] == WIRE
                    incoming.put_nowait((payload[3], io.BytesIO(payload[4:])))

            async def next_kind(kind):
                while True:
                    actual, value = await incoming.get()
                    if actual == kind:
                        return value
                    if actual in (23, 24):
                        raise AssertionError("The host declined this normal action: " + text(value))

            async def send(kind, data=b""):
                frame = WIRE + bytes((kind,)) + data
                body = struct.pack(">I", len(frame)) + frame
                for i in range(0, len(body), 20):
                    await chars[RX].write_value(body[i:i + 20], with_response=True)

            await chars[TX].subscribe(receive)
            challenge = await asyncio.wait_for(next_kind(27), 40)
            assert text(challenge) == instance
            nonce = text(challenge)
            assert re.fullmatch("[0-9a-f]{48}", nonce)
            key = ec.generate_private_key(ec.SECP256R1())
            public = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo).hex()
            proof = "|".join(("KBoard/room-proof/1", code, instance, nonce, "", public)).encode("ascii")
            signature = key.sign(proof, ec.ECDSA(hashes.SHA256())).hex()
            await send(1, string(code) + string("蓝牙乙") + string("") + b"\0" +
                       string("p6") + string(instance) + string(public) + string(signature))
            roster = await asyncio.wait_for(next_kind(20), 60)
            uint(roster)
            assert text(roster) and text(roster) == code and text(roster) == instance
            assert roster.read(3) == bytes((0, 2, 1))
            print("PASS GATT service discovery, segmented P-256 registration and acknowledged guest seat", flush=True)
            await send(2, b"\x01")
            snapshot = await asyncio.wait_for(next_kind(21), 150)
            match = uint(snapshot)
            assert "GOMOKU" in text(snapshot)
            async def step(revision, actor, action):
                packet = await asyncio.wait_for(next_kind(22), 120)
                assert (uint(packet), uint(packet), packet.read(1)[0], text(packet)) == (match, revision, actor, action)
            await step(1, 0, "p7,7")
            await send(7, struct.pack(">II", match, 1) + string("p7,8"))
            await step(2, 1, "p7,8")
            if not host_instrumentation:
                await send(7, struct.pack(">II", match, 2) + string("r"))
            await step(3, 0 if host_instrumentation else 1, "r")
            print("PASS Independent GATT guest received the host's black stone, synchronized its white move and acknowledged resignation", flush=True)
        finally:
            if connection.handle in device.connections:
                await connection.disconnect()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--invite", required=True)
    parser.add_argument("--network", default="android-netsim:name=kboard-qa-guest")
    parser.add_argument("--host-instrumentation", action="store_true",
                        help="the Android bleHost instrumentation will resign after accepting the white stone")
    args = parser.parse_args()
    asyncio.run(guest(args.invite, args.network, args.host_instrumentation))
