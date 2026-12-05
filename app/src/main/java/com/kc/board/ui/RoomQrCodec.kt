package com.kc.board.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.kc.board.net.LanEndpoint
import com.kc.board.net.NearbyTransport
import java.net.URLDecoder
import java.net.URLEncoder

internal data class RoomInvite(val code: String, val transport: NearbyTransport? = null, val instance: String = "",
                              val endpoint: LanEndpoint? = null) {
    init {
        require(code.matches(Regex("[0-9]{4}")) || endpoint != null && code.isEmpty() && instance.isEmpty())
        require(endpoint == null || transport == NearbyTransport.LAN)
        require(if (instance.isEmpty()) transport == null || endpoint != null
                else transport != null && instance.matches(Regex("[a-f0-9]{14}")))
    }

    val link: String get() {
        val target = endpoint?.let { URLEncoder.encode(it.address, "UTF-8") }
        val prefix = "kboard://room/"
        if (transport == null) return prefix + code
        if (instance.isEmpty()) return prefix + "direct?endpoint=" + target + if (code.isEmpty()) "" else "&code=" + code
        val path = prefix + code + "/" + when (transport) {
            NearbyTransport.LAN -> "lan"
            NearbyTransport.BLE -> "ble"
            NearbyTransport.INTERNET -> "net"
        } + "/" + instance
        return if (target == null) path else path + "?endpoint=" + target
    }

    /** Digits locate a legacy invitation. A current invitation also identifies one transport and one table. */
    fun matches(actualCode: String, actualTransport: NearbyTransport, actualInstance: String): Boolean =
        code == actualCode && (transport == null || (transport == actualTransport && instance == actualInstance))
}

internal object RoomQrCodec {
    private const val PREFIX = "kboard://room/"
    private val legacy = Regex("[0-9]{4}")
    private val scoped = Regex("([0-9]{4})/(lan|ble|net)/([a-f0-9]{14})")
    private val direct = Regex("""direct\?endpoint=([^&#?]+)(?:&code=([0-9]{4}))?""")
    private val encodedEndpoint = Regex("""endpoint=([^&#?]+)""")
    private val oldToken = Regex("[A-Za-z0-9]{8}")
    // A legacy credential is flat JSON. Nicknames may contain escaped quotes or Unicode.
    private val field = Regex("""\s*"([a-zA-Z][a-zA-Z0-9_]*)"\s*:\s*("(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"|-?(?:0|[1-9][0-9]*)|null)\s*""")

    private fun endpoint(value: String): LanEndpoint? = runCatching {
        LanEndpoint.parse(URLDecoder.decode(value, "UTF-8"))
    }.getOrNull()

    private fun legacyJson(text: String): RoomInvite? {
        if (!text.endsWith('}')) return null
        val body = text.substring(1, text.lastIndex)
        val fields = mutableMapOf<String, String>()
        var offset = 0
        while (offset < body.length) {
            val member = field.find(body, offset) ?: return null
            if (member.range.first != offset || fields.size >= 24) return null
            val name = member.groupValues[1]
            if (fields.put(name, member.groupValues[2].removeSurrounding("\"")) != null) return null
            offset = member.range.last + 1
            if (offset == body.length) break
            if (body[offset++] != ',' || offset == body.length) return null
        }
        if (fields["v"] !in setOf("1", "2") || fields["t"].isNullOrBlank() ||
            fields["t"]?.lowercase() in setOf("null", "bt", "ble", "bluetooth", "relay")) return null
        val host = fields["ip"] ?: return null
        val port = fields["port"]?.toIntOrNull() ?: return null
        val target = LanEndpoint.from(host, port) ?: return null
        val code = fields["rc"].orEmpty().takeUnless { it == "null" }.orEmpty()
        val token = fields["tk"].orEmpty().takeUnless { it == "null" }.orEmpty()
        if (code.isNotEmpty() && !legacy.matches(code) || token.isNotEmpty() && !oldToken.matches(token)) return null
        return RoomInvite(code, NearbyTransport.LAN, endpoint = target)
    }

    fun invitation(value: String): RoomInvite? {
        if (value.length > 512) return null
        val text = value.trim()
        if (legacy.matches(text)) return RoomInvite(text)
        if (text.startsWith('{')) return legacyJson(text)
        if (!text.startsWith(PREFIX)) {
            val address = text.substringBefore('#')
            if (address != text && !oldToken.matches(text.substringAfter('#'))) return null
            return LanEndpoint.parse(address)?.let { RoomInvite("", NearbyTransport.LAN, endpoint = it) }
        }
        val payload = text.removePrefix(PREFIX)
        if (legacy.matches(payload)) return RoomInvite(payload)
        direct.matchEntire(payload)?.groupValues?.let { parts ->
            val target = endpoint(parts[1]) ?: return null
            return RoomInvite(parts[2], NearbyTransport.LAN, endpoint = target)
        }
        val path = payload.substringBefore('?')
        val parts = scoped.matchEntire(path)?.groupValues ?: return null
        val transport = when (parts[2]) {
            "lan" -> NearbyTransport.LAN
            "net" -> NearbyTransport.INTERNET
            else -> NearbyTransport.BLE
        }
        if (path == payload) return RoomInvite(parts[1], transport, parts[3])
        if (transport != NearbyTransport.LAN) return null
        val query = encodedEndpoint.matchEntire(payload.substringAfter('?')) ?: return null
        val target = endpoint(query.groupValues[1]) ?: return null
        return RoomInvite(parts[1], transport, parts[3], target)
    }

    fun sharedInvitation(value: String): RoomInvite? {
        if (value.length > 512) return null
        invitation(value)?.let { return it }
        val link = value.lineSequence().map(String::trim).filter { it.startsWith(PREFIX) }.singleOrNull() ?: return null
        return invitation(link)
    }

    fun codeIn(value: String): String? = invitation(value)?.code

    fun grid(code: String): BitMatrix = grid(RoomInvite(code))

    fun grid(invite: RoomInvite): BitMatrix = QRCodeWriter().encode(
        invite.link, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4),
    )

    fun read(source: LuminanceSource): String? = readInvitation(source)?.code

    fun readInvitation(source: LuminanceSource): RoomInvite? = readPayload(source)?.let(::invitation)

    fun readPayload(source: LuminanceSource): String? {
        val reader = QRCodeReader()
        for (input in listOf(source, source.invert())) {
            try {
                val result = reader.decode(BinaryBitmap(HybridBinarizer(input)), mapOf(DecodeHintType.TRY_HARDER to true))
                return result.text
            } catch (_: ReaderException) {
                reader.reset()
            }
        }
        return null
    }
}
