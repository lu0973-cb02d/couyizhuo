package com.kc.board.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountApiTest {
    @Test
    fun registerLoginMeLogout() = runApi {
        val reg = register("小明_01", extra = ""","nickname":"明明","email":"a@b.com"""")
        assertEquals(HttpStatusCode.Created, reg.status)
        val token = json(reg)["token"]!!.jsonPrimitive.content
        assertTrue(token.length >= 43) // 32 bytes as base64url

        val me = json(get("/me", token))
        assertEquals("小明_01", me["username"]!!.jsonPrimitive.content)
        assertEquals("明明", me["nickname"]!!.jsonPrimitive.content)
        assertEquals("a@b.com", me["email"]!!.jsonPrimitive.content)

        val t2 = loginToken("小明_01")
        assertEquals(HttpStatusCode.OK, get("/me", t2).status)

        assertEquals(HttpStatusCode.OK, post("/logout", "{}", token).status)
        assertEquals(HttpStatusCode.Unauthorized, get("/me", token).status)
        assertEquals("unauthorized", errorCode(get("/me", token)))
        // The other session is unaffected.
        assertEquals(HttpStatusCode.OK, get("/me", t2).status)
    }

    @Test
    fun tokensAreStoredHashedOnly() = runApi {
        val token = registerToken("alice01")
        assertNotNull(env.db.findSession(AuthService.sha256Hex(token), env.now.get()))
        assertNull(env.db.findSession(token, env.now.get()))
    }

    @Test
    fun wrongCredentialsAreIndistinguishable() = runApi {
        registerToken("alice01")
        val bad = login("alice01", "wrong-password")
        val unknown = login("nobody", "wrong-password")
        assertEquals(HttpStatusCode.Unauthorized, bad.status)
        assertEquals(HttpStatusCode.Unauthorized, unknown.status)
        assertEquals(bad.bodyAsText(), unknown.bodyAsText())
        assertEquals("bad_credentials", errorCode(bad))
    }

    @Test
    fun usernameIsCaseInsensitiveUnique() = runApi {
        registerToken("Alice")
        val dup = register("aLICE")
        assertEquals(HttpStatusCode.Conflict, dup.status)
        assertEquals("username_taken", errorCode(dup))
        // Login works with any casing.
        assertEquals(HttpStatusCode.OK, login("ALICE").status)
    }

    @Test
    fun invalidInputsAreRejected() = runApi {
        assertEquals("invalid_username", errorCode(register("a")))
        assertEquals("invalid_username", errorCode(register("a".repeat(21))))
        assertEquals("invalid_username", errorCode(register("bad name")))
        assertEquals("invalid_username", errorCode(register("x;drop")))
        assertEquals("invalid_password", errorCode(register("alice01", "short")))
        assertEquals("invalid_password", errorCode(register("alice01", "p".repeat(65))))
        assertEquals("invalid_email", errorCode(register("alice01", extra = ""","email":"nope"""")))
        assertEquals("invalid_nickname", errorCode(register("alice01", extra = ""","nickname":"${"n".repeat(21)}"""")))
        assertEquals(HttpStatusCode.BadRequest, post("/register", "not json").status)
        assertEquals("bad_request", errorCode(post("/login", "[1,2]")))
        assertEquals(HttpStatusCode.PayloadTooLarge, post("/login", """{"username":"${"x".repeat(20000)}"}""").status)
        // Nothing was created by any of the above.
        assertEquals(HttpStatusCode.Unauthorized, login("alice01").status)
        // Minimum and maximum valid shapes are accepted.
        assertEquals(HttpStatusCode.Created, register("ab", "12345678").status)
        assertEquals(HttpStatusCode.Created, register("a".repeat(20), "p".repeat(64)).status)
    }

    @Test
    fun errorsUseJsonEnvelope() = runApi {
        val r = get("/me")
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        val j = json(r)
        assertEquals("unauthorized", j["error"]!!.jsonPrimitive.content)
        assertTrue(j["message"]!!.jsonPrimitive.content.isNotEmpty())
        assertEquals("not_found", errorCode(get("/nothing")))
    }

    @Test
    fun updateProfile() = runApi {
        val t = registerToken("alice01", extra = ""","email":"a@b.com"""")
        val up = json(post("/me", """{"nickname":"  爱丽丝 ","avatar":7}""", t))
        assertEquals("爱丽丝", up["nickname"]!!.jsonPrimitive.content)
        assertEquals(7, up["avatar"]!!.jsonPrimitive.int)
        assertEquals("a@b.com", up["email"]!!.jsonPrimitive.content) // untouched
        assertEquals("invalid_avatar", errorCode(post("/me", """{"avatar":999}""", t)))
        assertEquals("invalid_email", errorCode(post("/me", """{"email":"zzz"}""", t)))
        // Empty string clears the email.
        val cleared = json(post("/me", """{"email":""}""", t))
        assertEquals("null", cleared["email"].toString())
        assertEquals(HttpStatusCode.Unauthorized, post("/me", "{}").status)
    }

    @Test
    fun photoTravelsWithTheAccount() = runApi {
        val t = registerToken("alice02")
        assertEquals("null", json(get("/me", t))["photo"].toString())
        val photo = testPhoto()
        assertTrue(com.kc.board.net.Avatars.valid(photo))
        val up = json(post("/me", "{\"photo\":\"$photo\"}", t))
        assertEquals(photo, up["photo"]!!.jsonPrimitive.content)
        // Another sign-in (another phone) sees the same portrait.
        val t2 = json(login("alice02"))["token"]!!.jsonPrimitive.content
        assertEquals(photo, json(get("/me", t2))["photo"]!!.jsonPrimitive.content)
        // Untouched by other edits; refused when it is not a small JPEG; cleared by "".
        assertEquals(photo, json(post("/me", """{"nickname":"爱丽丝"}""", t))["photo"]!!.jsonPrimitive.content)
        assertEquals("invalid_photo", errorCode(post("/me", """{"photo":"jAAAAAAAAAAA"}""", t)))
        assertEquals("invalid_photo", errorCode(post("/me", """{"photo":"p3"}""", t)))
        assertEquals("invalid_photo", errorCode(post("/me", "{\"photo\":\"${testPhoto(128)}\"}", t)))
        // A frame header with no picture behind it is not a portrait.
        val sof = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xc0.toByte(), 0, 17, 8, 0, 64, 0, 64, 3,
            1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1) + ByteArray(40) { 7 } + byteArrayOf(0xff.toByte(), 0xd9.toByte())
        assertEquals("invalid_photo", errorCode(post("/me", "{\"photo\":\"j${java.util.Base64.getEncoder().encodeToString(sof)}\"}", t)))
        val cleared = json(post("/me", """{"avatar":3,"photo":""}""", t))
        assertEquals("null", cleared["photo"].toString())
        assertEquals(3, cleared["avatar"]!!.jsonPrimitive.int)
    }

    @Test
    fun changePasswordRevokesOtherSessions() = runApi {
        val t1 = registerToken("alice01")
        val t2 = loginToken("alice01")
        assertEquals("wrong_password", errorCode(post("/password", """{"oldPassword":"nope-nope","newPassword":"newpassword1"}""", t2)))
        assertEquals("invalid_password", errorCode(post("/password", """{"oldPassword":"password123","newPassword":"x"}""", t2)))
        assertEquals(HttpStatusCode.OK, post("/password", """{"oldPassword":"password123","newPassword":"newpassword1"}""", t2).status)
        assertEquals(HttpStatusCode.Unauthorized, get("/me", t1).status)
        assertEquals(HttpStatusCode.OK, get("/me", t2).status)
        assertEquals(HttpStatusCode.Unauthorized, login("alice01", "password123").status)
        assertEquals(HttpStatusCode.OK, login("alice01", "newpassword1").status)
    }

    @Test
    fun sessionsExpireAfter90DaysAndSlideWhenUsed() = runApi {
        val t = registerToken("alice01")
        val day = 24L * 3600 * 1000
        env.advance(60 * day)
        assertEquals(HttpStatusCode.OK, get("/me", t).status) // renews the expiry
        env.advance(60 * day)
        assertEquals(HttpStatusCode.OK, get("/me", t).status) // 120 days after creation, still valid
        env.advance(91 * day)
        assertEquals(HttpStatusCode.Unauthorized, get("/me", t).status)
    }

    @Test
    fun inviteCodeIsEnforcedWhenConfigured() = runApi(settings = testSettings(inviteCode = "secret-code")) {
        assertEquals(HttpStatusCode.Forbidden, register("alice01").status)
        assertEquals("bad_invite", errorCode(register("alice01", extra = ""","inviteCode":"wrong"""")))
        assertEquals(HttpStatusCode.Created, register("alice01", extra = ""","inviteCode":"secret-code"""").status)
    }

    @Test
    fun registerIsRateLimitedPerIp() = runApi(
        settings = testSettings(rate = RateSettings(ipBurst = 3, ipPerMinute = 0.001, userBurst = 100, userPerMinute = 100.0)),
    ) {
        repeat(3) { assertEquals(HttpStatusCode.Created, register("user$it").status) }
        val r = register("user9")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("rate_limited", errorCode(r))
        assertTrue(json(r)["message"]!!.jsonPrimitive.content.contains("频繁"))
    }

    @Test
    fun loginIsRateLimitedPerUsername() = runApi(
        settings = testSettings(rate = RateSettings(ipBurst = 1000, ipPerMinute = 1000.0, userBurst = 3, userPerMinute = 0.001)),
    ) {
        repeat(3) { assertEquals(HttpStatusCode.Unauthorized, login("victim", "wrong-pass-$it").status) }
        assertEquals(HttpStatusCode.TooManyRequests, login("VICTIM", "wrong-pass-9").status)
        // Another username is not affected.
        assertEquals(HttpStatusCode.Unauthorized, login("someoneelse", "x1234567").status)
    }

    @Test
    fun rateLimiterRefills() {
        val now = AtomicLongHolder()
        val rl = RateLimiter { now.v }
        assertTrue(rl.tryAcquire("k", 2, 1.0))
        assertTrue(rl.tryAcquire("k", 2, 1.0))
        assertTrue(!rl.tryAcquire("k", 2, 1.0))
        now.v += 1500
        assertTrue(rl.tryAcquire("k", 2, 1.0))
        assertTrue(!rl.tryAcquire("k", 2, 1.0))
    }

    private class AtomicLongHolder { var v = 1_000L }

    @Test
    fun profileEditsAreRateLimited() = runApi {
        val t = registerToken("alice03")
        repeat(10) { assertEquals(HttpStatusCode.OK, post("/me", """{"avatar":${it % 8}}""", t).status) }
        assertEquals("rate_limited", errorCode(post("/me", """{"avatar":1}""", t)))
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
    }
}
