package com.kc.board.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

class AccountLogicTest {
    @Test fun usernameRules() {
        assertNull(AccountValidation.username("弈间_01"))
        assertNull(AccountValidation.username(" ab "))
        assertNotNull(AccountValidation.username("a"))
        assertNotNull(AccountValidation.username("a".repeat(21)))
        assertNotNull(AccountValidation.username("bad name"))
        assertNotNull(AccountValidation.username("a-b"))
    }

    @Test fun passwordRulesCountCodePoints() {
        assertNotNull(AccountValidation.password("1234567"))
        assertNull(AccountValidation.password("12345678"))
        assertNull(AccountValidation.password("a".repeat(64)))
        assertNotNull(AccountValidation.password("a".repeat(65)))
        // 8 emoji are 8 code points though 16 UTF-16 units.
        assertNull(AccountValidation.password("😀".repeat(8)))
        assertNotNull(AccountValidation.password("😀".repeat(7)))
    }

    @Test fun nicknameEmailCodeConfirm() {
        assertNull(AccountValidation.nickname("青竹"))
        assertNotNull(AccountValidation.nickname("  "))
        assertNotNull(AccountValidation.nickname("a".repeat(21)))
        assertNotNull(AccountValidation.nickname("a\nb"))
        assertNull(AccountValidation.email(""))
        assertNull(AccountValidation.email("a.b+c@example.com"))
        assertNotNull(AccountValidation.email("nope@host"))
        assertNull(AccountValidation.code("012345"))
        assertNotNull(AccountValidation.code("12345"))
        assertNotNull(AccountValidation.code("12345a"))
        assertNull(AccountValidation.confirm("x", "x"))
        assertNotNull(AccountValidation.confirm("x", "y"))
    }

    @Test fun devServerFormat() {
        assertNull(AccountValidation.devServer(""))
        assertNull(AccountValidation.devServer("10.0.2.2:8080"))
        assertNotNull(AccountValidation.devServer("http://x"))
    }

    @Test fun userConstruction() {
        assertEquals(OnlineUser(1, "u", "u", 3, null), OnlineParsing.user(1, "u", "", 3, "  "))
        assertEquals("a@b.cc", OnlineParsing.user(1, "u", "n", 0, " a@b.cc ").email)
    }

    @Test fun errorMapping() {
        val e = OnlineParsing.failure(401, "x", "y")
        assertEquals("unauthorized", e.code); assertEquals(401, e.status); assertEquals("登录已过期，请重新登录", e.message)
        val s = OnlineParsing.failure(409, "username_taken", "用户名已被占用")
        assertEquals("username_taken", s.code); assertEquals("用户名已被占用", s.message); assertEquals(409, s.status)
        assertEquals("http_502", OnlineParsing.failure(502, null, null).code)
        assertTrue(OnlineParsing.failure(500, null, " ").message!!.isNotBlank())
    }

    @Test fun tlsDetection() {
        assertTrue(OnlineParsing.isTlsFailure(SSLHandshakeException("pin")))
        assertTrue(OnlineParsing.isTlsFailure(IOException("wrapped", SSLHandshakeException("pin"))))
        assertFalse(OnlineParsing.isTlsFailure(IOException("timeout")))
    }

    @Test fun portraitsFollowTheAccount() {
        val plain = OnlineParsing.user(1, "alice", "", 0, null)
        assertEquals("p0", OnlineParsing.accountFace(plain))
        val preset = OnlineParsing.user(1, "alice", "", 5, null)
        assertEquals("p5", OnlineParsing.accountFace(preset))
        assertEquals("p0", OnlineParsing.accountFace(OnlineParsing.user(1, "a", "", 40, null))) // server allows 0..63
        val photo = OnlineParsing.user(1, "alice", "", 0, null, "j/9j/4AAQ")
        assertEquals("j/9j/4AAQ", OnlineParsing.accountFace(photo))
        assertNull(OnlineParsing.user(1, "a", "", 0, null, "").photo)
        assertNull(OnlineParsing.user(1, "a", "", 0, null, "p3").photo)

        assertEquals(3 to "", OnlineParsing.faceUpdate("p3"))
        assertEquals(null to "j/9j/4AAQ", OnlineParsing.faceUpdate("j/9j/4AAQ"))
        assertNull(OnlineParsing.faceUpdate("p9"))
        assertNull(OnlineParsing.faceUpdate("x"))
        assertNull(OnlineParsing.faceUpdate("j"))
    }

    @Test fun portraitChangesFlowFromWhicheverSideMadeThem() {
        val none = OnlineParsing.FaceAction.NONE
        val adopt = OnlineParsing.FaceAction.ADOPT
        val upload = OnlineParsing.FaceAction.UPLOAD
        assertEquals(none, OnlineParsing.faceAction("p2", "p2", null))
        assertEquals(upload, OnlineParsing.faceAction("jPHOTO", "p0", null)) // just registered
        assertEquals(upload, OnlineParsing.faceAction("p4", "p2", "p2")) // changed on this phone
        assertEquals(adopt, OnlineParsing.faceAction("jOLD", "p0", "jOLD")) // set back to p0 on another phone
        assertEquals(adopt, OnlineParsing.faceAction("p2", "jNEW", "p2"))
        assertEquals(upload, OnlineParsing.faceAction("p5", "jNEW", "p2")) // both changed: the latest edit here wins
    }

    @Test fun serverAddressParsing() {
        assertEquals(ServerAddress("kboard.example.com", 8443, null), ServerAddress.parse("kboard.example.com"))
        assertEquals(ServerAddress("kboard.example.com", 443, null), ServerAddress.parse(" https://KBoard.Example.com:443/ "))
        assertEquals(ServerAddress("192.168.1.20", 9000, null), ServerAddress.parse("192.168.1.20:9000"))
        assertEquals("kboard.example.com:8443", ServerAddress.parse("kboard.example.com")!!.label)
        assertNotNull(ServerAddress.addressError(""))
        assertNotNull(ServerAddress.addressError("http://kboard.example.com")) // plain HTTP is never offered
        assertNotNull(ServerAddress.addressError("kboard.example.com:0"))
        assertNotNull(ServerAddress.addressError("kboard.example.com:70000"))
        assertNotNull(ServerAddress.addressError("kboard..example.com"))
        assertNotNull(ServerAddress.addressError("-bad.example.com"))
        assertNotNull(ServerAddress.addressError("a:b:c"))
        assertNull(ServerAddress.parse("bad host"))
    }

    @Test fun serverPinMatchesWhatInstallPrints() {
        val random = java.util.Random(7)
        repeat(200) {
            val digest = ByteArray(32).also(random::nextBytes)
            val pin = java.util.Base64.getEncoder().encodeToString(digest)
            assertNull(pin, ServerAddress.pinError(pin))
            assertEquals(pin, ServerAddress.parse("kboard.example.com", "sha256/$pin ")!!.pin)
        }
        assertNull(ServerAddress.pinError("")) // optional
        assertNull(ServerAddress.parse("kboard.example.com", "  ")!!.pin)
        assertNotNull(ServerAddress.pinError("A".repeat(43))) // no padding
        assertNotNull(ServerAddress.pinError("A".repeat(42) + "B=")) // not a 32-byte encoding
        assertNotNull(ServerAddress.pinError("A".repeat(40) + "==")) // 31 bytes
        assertNull(ServerAddress.parse("kboard.example.com", "not-a-pin"))
    }
}
