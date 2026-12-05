package com.kc.board.net

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** A separate signing key per room. Only the public key and fresh proof cross the radio. */
internal class RoomIdentity(val publicKey: String, val privateKey: String) {
    fun sign(code: String, instance: String, nonce: String, token: String): String {
        val secret = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(unhex(privateKey, 512)))
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(secret)
            update(message(code, instance, nonce, token, publicKey))
            hex(sign())
        }
    }
    companion object {
        fun create(): RoomIdentity {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val pair = generator.generateKeyPair()
            return RoomIdentity(hex(pair.public.encoded), hex(pair.private.encoded))
        }
        fun challenge(random: SecureRandom) = hex(ByteArray(24).also(random::nextBytes))
        fun verify(code: String, instance: String, nonce: String, join: Request.Join): Boolean = runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unhex(join.publicKey, 128))) as ECPublicKey
            check(key.params.curve.field.fieldSize == 256)
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(message(code, instance, nonce, join.token, join.publicKey))
                verify(unhex(join.signature, 80))
            }
        }.getOrDefault(false)
        private fun message(code: String, instance: String, nonce: String, token: String, publicKey: String) =
            listOf("KBoard/room-proof/1", code, instance, nonce, token, publicKey).joinToString("|").toByteArray(Charsets.US_ASCII)
        private fun hex(data: ByteArray) = data.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        private fun unhex(text: String, maxBytes: Int): ByteArray {
            require(text.length in 2..maxBytes * 2 && text.length % 2 == 0 && text.all { it in '0'..'9' || it in 'a'..'f' })
            return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
