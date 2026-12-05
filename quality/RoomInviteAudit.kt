package com.kc.board.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.kc.board.net.LanEndpoint
import com.kc.board.net.isLanInterfaceName
import com.kc.board.net.NearbyTransport
import java.io.File
import javax.imageio.ImageIO

private fun image(grid: BitMatrix, rotation: Int = 0, inverse: Boolean = false): RGBLuminanceSource {
    val scale = 5
    val n = grid.width * scale
    val pixels = IntArray(n * n) { i ->
        val x = i % n / scale
        val y = i / n / scale
        val last = grid.width - 1
        val dark = when (rotation) {
            1 -> grid[y, last - x]
            2 -> grid[last - x, last - y]
            3 -> grid[last - y, x]
            else -> grid[x, y]
        }
        if (dark != inverse) 0xff102824.toInt() else 0xfffafafa.toInt()
    }
    return RGBLuminanceSource(n, n, pixels)
}

fun main(args: Array<String>) {
    val instances = listOf("00000000000001", "dee3f9a425bc78")
    var images = 0
    for (code in listOf("0000", "0042", "9017", "9999")) {
        val legacy = RoomInvite(code)
        check(RoomQrCodec.invitation(code) == legacy && RoomQrCodec.invitation(legacy.link) == legacy)
        check(RoomQrCodec.read(image(RoomQrCodec.grid(code))) == code)
        val printedDigits = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 0, 0)
        check(RoomQrCodec.readInvitation(image(printedDigits)) == legacy)
        images += 2
        for (transport in NearbyTransport.entries) {
            for (instance in instances) {
                val invite = RoomInvite(code, transport, instance)
                check(RoomQrCodec.invitation(invite.link) == invite)
                check(RoomQrCodec.sharedInvitation("凑一桌棋桌邀请。房间码 " + code + "\n" + invite.link) == invite)
                check(invite.matches(code, transport, instance))
                check(!invite.matches(if (code == "1111") "1112" else "1111", transport, instance))
                check(!invite.matches(code, transport, if (instance == instances.first()) instances.last() else instances.first()))
                check(!invite.matches(code, NearbyTransport.entries.first { it != transport }, instance))
                check(legacy.matches(code, transport, instance))
                for (turn in 0..3) for (inverted in listOf(false, true)) {
                    val actual = RoomQrCodec.readInvitation(image(RoomQrCodec.grid(invite), turn, inverted))
                    check(actual == invite) { "QR image lost room identity at rotation " + turn + " inverse " + inverted }
                    images++
                }
            }
        }
    }
    for (value in listOf("１２３４", "12345", "https://example.org/0001", "room/0001", "kboard://ROOM/0001",
        "kboard://room/1234/lan/abc", "kboard://room/1234/ble/abcdef1234567g", "kboard://room/1234/lan/",
        "kboard://room/0420/wan/0123456789abcd", "kboard://room/0420/lan/0123456789abcd?x=1",
        "kboard://room/0420?instance=unsupported", "kboard://room/0420/ble/0123456789abcd/extra")) {
        check(RoomQrCodec.invitation(value) == null)
    }
    check(RoomQrCodec.sharedInvitation("kboard://room/0001\nkboard://room/0002") == null)
    check(RoomQrCodec.sharedInvitation("A".repeat(513) + "\nkboard://room/0001") == null)
    for (source in listOf("192.168.10.37:30807", "[fd00::367]:65535", "[fe80::7%wlan0]:3133")) {
        val target = checkNotNull(LanEndpoint.parse(source))
        for (bound in listOf(false, true)) {
            val instance = if (bound) instances[0] else ""
            val invite = RoomInvite("0042", NearbyTransport.LAN, instance, target)
            check(RoomQrCodec.invitation(invite.link) == invite)
            for (turn in 0..3) for (negative in listOf(false, true)) {
                check(RoomQrCodec.readInvitation(image(RoomQrCodec.grid(invite), turn, negative)) == invite)
                images++
            }
        }
        val manual = RoomInvite("", NearbyTransport.LAN, endpoint = target)
        check(RoomQrCodec.invitation(source) == manual && RoomQrCodec.invitation(manual.link) == manual)
        check(RoomQrCodec.invitation(source + "#ABC2345K") == manual)
        check(RoomQrCodec.invitation(source + "#abc") == null)
    }
    val local = checkNotNull(LanEndpoint.parse("[fe80::1234%wlan0]:40010"))
    check(local.forSharing().address == "[fe80::1234]:40010" && local.address == "[fe80::1234%wlan0]:40010")
    val linkLocalInvite = RoomInvite("0042", NearbyTransport.LAN, instances[0], local.forSharing())
    check(RoomQrCodec.readInvitation(image(RoomQrCodec.grid(linkLocalInvite))) == linkLocalInvite)
    check(RoomQrCodec.invitation(linkLocalInvite.link)?.endpoint?.host == "fe80::1234")
    val ipv4 = checkNotNull(LanEndpoint.parse("192.168.43.1:40010"))
    check(ipv4.forSharing() == ipv4)
    for (iface in listOf("wlan0", "softap0", "SOFTAP1", "ap_br_wlan2", "swlan0", "eth0", "rndis0")) check(isLanInterfaceName(iface))
    for (iface in listOf("lo", "rmnet_data0", "v4-rmnet0", "tun0")) check(!isLanInterfaceName(iface))
    println("PASS softap interface names and IPv6 re-sharing with a per-device zone removed; original reconnect address preserved")
    val historic = """{"v":1,"t":"lan","nm":"甲\"乙","ip":"192.168.10.37","port":30807,"tk":"ABC2345K","rc":"0042"}"""
    check(RoomQrCodec.invitation(historic) == RoomInvite("0042", NearbyTransport.LAN, endpoint = LanEndpoint.parse("192.168.10.37:30807")))
    check(RoomQrCodec.readInvitation(image(QRCodeWriter().encode(historic, BarcodeFormat.QR_CODE, 0, 0))) == RoomQrCodec.invitation(historic))
    for (bad in listOf("server.local:80", "192.168.2.999:45", "224.0.0.1:1234", "255.255.255.255:80",
        "0.0.0.0:80", "010.1.1.1:70", "127.0.0.1:0", "[::]:1", "[::1]:99999", "a@127.0.0.1:465",
        "kboard://room/0042/ble/0123456789abcd?endpoint=127.0.0.1%3A3133",
        "kboard://room/0042/lan/0123456789abcd?endpoint=127.0.0.1%3A3133&z=3",
        "kboard://room/0042/lan/0123456789abcd?endpoint=localhost%3A3133",
        historic.replace("\"rc\":", "\"ip\":\"127.0.0.1\",\"rc\":"),
        historic.replace("\"0042\"", "\"42\""))) check(RoomQrCodec.invitation(bad) == null) { bad }
    println("PASS LAN endpoint IPv4/IPv6, old JSON and raw address credentials, strict unicast bounds and room-scoped QR images")
    val unrelated = "https://example.org/catalog"
    val foreignQr = image(QRCodeWriter().encode(unrelated, BarcodeFormat.QR_CODE, 0, 0))
    check(RoomQrCodec.readPayload(foreignQr) == unrelated && RoomQrCodec.readInvitation(foreignQr) == null)
    check(RoomQrCodec.readPayload(RGBLuminanceSource(90, 90, IntArray(90 * 90) { -1 })) == null)
    println("PASS a decoded foreign QR can give one invalid-scan cue while an empty camera frame remains silent")
    println("PASS $images actual QR image decodes, including rotated and inverted images, old digits, old links, LAN and BLE invitations")
    println("PASS transport/instance checks reject expired or mismatched rooms; shared invitation text and invalid input boundaries")
    for (path in args) {
        val screenshot = checkNotNull(ImageIO.read(File(path))) { "Unreadable Android screenshot " + path }
        val pixels = screenshot.getRGB(0, 0, screenshot.width, screenshot.height, null, 0, screenshot.width)
        val invite = checkNotNull(RoomQrCodec.readInvitation(RGBLuminanceSource(screenshot.width, screenshot.height, pixels))) {
            "No valid room invitation on " + path
        }
        check(invite.transport != null && invite.instance.isNotEmpty()) { "The visible QR is unbound" }
        val imageFile = File(path)
        val hierarchy = File(imageFile.parentFile, imageFile.nameWithoutExtension + ".xml")
        if (hierarchy.isFile) {
            val visibleCode = Regex("房间 ([0-9]{4}) 的邀请二维码").find(hierarchy.readText())?.groupValues?.get(1)
            check(visibleCode == invite.code) { "The visible Android room code and QR disagree" }
        }
        println("PASS camera-compatible QR on actual Android screenshot " + File(path).name + ": " + invite.link)
    }
}
