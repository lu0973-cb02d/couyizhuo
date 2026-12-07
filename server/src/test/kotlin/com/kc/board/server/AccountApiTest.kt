package com.kc.board.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountApiTest {
    @Test
    fun joinMeLogout() = runApi {
        val r = join("明明")
        assertEquals(HttpStatusCode.Created, r.status)
        val j = json(r)
        val token = j["token"]!!.jsonPrimitive.content
        assertTrue(token.length >= 43) // 32 bytes as base64url
        assertEquals("明明", j["user"]!!.let { (it as kotlinx.serialization.json.JsonObject)["nickname"]!!.jsonPrimitive.content })

        val me = json(get("/me", token))
        assertEquals("明明", me["nickname"]!!.jsonPrimitive.content)
        assertTrue(me["username"]!!.jsonPrimitive.content.startsWith("u")) // generated, never shown
        assertNull(me["email"])

        assertEquals(HttpStatusCode.OK, post("/logout", "{}", token).status)
        assertEquals(HttpStatusCode.Unauthorized, get("/me", token).status)
        assertEquals("unauthorized", errorCode(get("/me", token)))
    }

    @Test
    fun healthAdvertisesInviteAuth() = runApi {
        assertEquals("invite", json(get("/health"))["auth"]!!.jsonPrimitive.content)
    }

    @Test
    fun oldAccountEndpointsAreGone() = runApi {
        for (p in listOf("/register", "/login", "/forgot", "/reset", "/password")) {
            assertEquals(HttpStatusCode.NotFound, post(p, "{}").status, p)
        }
    }

    @Test
    fun passwordColumnCanNeverLogIn() = runApi {
        joinToken("alice01")
        val u = env.db.listMembers().single()
        assertEquals(Database.NO_PASSWORD, env.db.findUserById(u.id)!!.pwdHash)
    }

    @Test
    fun tokensAreStoredHashedOnly() = runApi {
        val token = joinToken("alice01")
        assertNotNull(env.db.findSession(AuthService.sha256Hex(token), env.now.get()))
        assertNull(env.db.findSession(token, env.now.get()))
    }

    @Test
    fun wrongOrMissingInviteIsRejected() = runApi {
        val bad = join("alice01", "wrong-code")
        assertEquals(HttpStatusCode.Forbidden, bad.status)
        assertEquals("bad_invite", errorCode(bad))
        assertEquals("bad_invite", errorCode(join("alice01", null)))
        assertEquals("bad_invite", errorCode(join("alice01", "")))
        assertEquals("bad_invite", errorCode(join("alice01", TEST_INVITE + "x")))
        assertEquals("bad_invite", errorCode(join("alice01", TEST_INVITE.dropLast(1))))
        assertEquals(0, env.db.countUsers())
        // Surrounding spaces from a paste are fine.
        assertEquals(HttpStatusCode.Created, join("alice01", "  $TEST_INVITE ").status)
    }

    @Test
    fun serverWithoutAnInviteCodeLetsNobodyIn() = runApi(settings = testSettings(inviteCode = "")) {
        assertEquals("bad_invite", errorCode(join("alice01", "")))
        assertEquals("bad_invite", errorCode(join("alice01", "anything")))
    }

    @Test
    fun startingWithoutAnInviteCodeIsRefused() {
        val none = Settings.from { null }
        assertEquals("", none.inviteCode)
        assertFailsWith<IllegalArgumentException> { none.requireInviteCode() }
        assertFailsWith<IllegalArgumentException> { Settings.from { if (it == "join.invite_code") "   " else null }.requireInviteCode() }
        assertFailsWith<IllegalArgumentException> { Settings.from { if (it == "join.invite_code") "short" else null }.requireInviteCode() }
        // The example config's placeholder is public knowledge.
        assertFailsWith<IllegalArgumentException> { Settings.from { if (it == "join.invite_code") "CHANGE_ME" else null }.requireInviteCode() }
        assertFailsWith<IllegalArgumentException> { Settings.from { if (it == "join.invite_code") " change_me " else null }.requireInviteCode() }
        val ok = Settings.from { if (it == "join.invite_code") "Abcdefgh2345" else null }
        ok.requireInviteCode()
        assertEquals("Abcdefgh2345", ok.inviteCode)
    }

    @Test
    fun nicknamesAreUniqueIgnoringCase() = runApi {
        val a = joinToken("Alice")
        val dup = join("aLICE")
        assertEquals(HttpStatusCode.Conflict, dup.status)
        assertEquals("nickname_taken", errorCode(dup))
        assertEquals("nickname_taken", errorCode(join(" ALICE ")))
        val b = joinToken("Bobby")
        // Renaming obeys the same rule, but keeping your own name (or changing its case) is fine.
        assertEquals("nickname_taken", errorCode(post("/me", """{"nickname":"alice"}""", b)))
        assertEquals(HttpStatusCode.OK, post("/me", """{"nickname":"ALICE"}""", a).status)
        assertEquals("Carol", json(post("/me", """{"nickname":"Carol"}""", b))["nickname"]!!.jsonPrimitive.content)
        // The freed name can be taken.
        assertEquals(HttpStatusCode.Created, join("Bobby").status)
    }

    @Test
    fun invalidInputsAreRejected() = runApi {
        assertEquals("invalid_nickname", errorCode(join("")))
        assertEquals("invalid_nickname", errorCode(join("   ")))
        assertEquals("invalid_nickname", errorCode(join("n".repeat(21))))
        assertEquals("invalid_nickname", errorCode(join("bad\u0007name")))
        assertEquals(HttpStatusCode.BadRequest, post("/join", "not json").status)
        assertEquals("bad_request", errorCode(post("/join", "[1,2]")))
        assertEquals(HttpStatusCode.PayloadTooLarge, post("/join", """{"nickname":"${"x".repeat(20000)}"}""").status)
        assertEquals(0, env.db.countUsers())
        assertEquals(HttpStatusCode.Created, join("n".repeat(20)).status)
        assertEquals(HttpStatusCode.Created, join("甲").status)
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
        val t = joinToken("alice01")
        val up = json(post("/me", """{"nickname":"  爱丽丝 ","avatar":7}""", t))
        assertEquals("爱丽丝", up["nickname"]!!.jsonPrimitive.content)
        assertEquals(7, up["avatar"]!!.jsonPrimitive.int)
        assertEquals("invalid_avatar", errorCode(post("/me", """{"avatar":999}""", t)))
        // An old client that still sends an email is ignored, nothing is stored.
        assertEquals(HttpStatusCode.OK, post("/me", """{"email":"a@b.com"}""", t).status)
        assertNull(env.db.findUserById(env.db.listMembers().single().id)!!.email)
        assertEquals(HttpStatusCode.Unauthorized, post("/me", "{}").status)
    }

    @Test
    fun photoTravelsWithTheAccount() = runApi {
        val t = joinToken("alice02")
        assertEquals("null", json(get("/me", t))["photo"].toString())
        val photo = testPhoto()
        assertTrue(com.kc.board.net.Avatars.valid(photo))
        val up = json(post("/me", "{\"photo\":\"$photo\"}", t))
        assertEquals(photo, up["photo"]!!.jsonPrimitive.content)
        // Another phone that took the identity over sees the same portrait.
        val t2 = json(importIdentity(t))["token"]!!.jsonPrimitive.content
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
    fun identityCodeMovesTheIdentityToAnotherPhone() = runApi {
        val t = joinToken("alice01")
        val imp = importIdentity(t)
        assertEquals(HttpStatusCode.OK, imp.status)
        val j = json(imp)
        assertEquals(t, j["token"]!!.jsonPrimitive.content) // the identity code is the token itself
        assertEquals("alice01", (j["user"] as kotlinx.serialization.json.JsonObject)["nickname"]!!.jsonPrimitive.content)
        assertEquals(1, env.db.countUsers()) // the same member, not a new one
        // Pasted with spaces around it is fine; garbage is not.
        assertEquals(HttpStatusCode.OK, importIdentity("  $t\n").status)
        val bad = importIdentity("x".repeat(43))
        assertEquals(HttpStatusCode.Forbidden, bad.status)
        assertEquals("bad_identity", errorCode(bad))
        assertEquals("bad_identity", errorCode(importIdentity("x".repeat(500))))
        // A new phone can also keep using it after the first phone logs out (same token is revoked, though).
        post("/logout", "{}", t)
        assertEquals("bad_identity", errorCode(importIdentity(t)))
    }

    @Test
    fun tokensNeverExpire() = runApi {
        val t = joinToken("alice01")
        assertEquals(AuthService.NEVER, json(join("bob01"))["expiresAt"]!!.jsonPrimitive.content.toLong())
        val day = 24L * 3600 * 1000
        env.advance(400 * day)
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
        env.advance(3000 * day)
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
    }

    @Test
    fun oldExpiringTokensBecomePermanentWhenUsed() = runApi {
        val t = joinToken("alice01")
        val hash = AuthService.sha256Hex(t)
        val uid = env.db.listMembers().single().id
        // A session as 1.5.0 wrote it: expires in 90 days.
        env.db.deleteSession(hash)
        env.db.insertSession(hash, uid, env.now.get(), env.now.get() + 90L * 24 * 3600 * 1000)
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
        assertEquals(AuthService.NEVER, env.db.findSession(hash, env.now.get())!!.expiresAt)
        env.advance(1000L * 24 * 3600 * 1000)
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
    }

    @Test
    fun removedMemberLosesTheIdentityAtOnce() = runApi {
        val a = joinToken("Alice")
        val b = joinToken("Bobby")
        val alice = env.db.findMembersByNickname("alice").single()
        assertTrue(env.db.removeMember(alice.id))
        assertEquals(HttpStatusCode.Unauthorized, get("/me", a).status)
        assertEquals("bad_identity", errorCode(importIdentity(a)))
        assertEquals(HttpStatusCode.OK, get("/me", b).status) // others are unaffected
        assertEquals(listOf("Bobby"), env.db.listMembers().map { it.nickname })
        assertEquals(HttpStatusCode.Created, join("Alice").status) // the name is free again, as a new person
        assertTrue(!env.db.removeMember(alice.id))
    }

    @Test
    fun membersListShowsLastActivity() = runApi {
        val t = joinToken("Alice")
        env.advance(3_600_000)
        get("/me", t)
        env.advance(3_600_000)
        val m = env.db.listMembers().single()
        assertEquals("Alice", m.nickname)
        assertEquals(1_700_000_000_000L, m.createdAt)
        assertEquals(1_700_000_000_000L + 3_600_000, m.lastActive)
    }

    @Test
    fun joinAttemptsAreRateLimitedPerIp() = runApi(
        settings = testSettings(rate = RateSettings(joinBurst = 10, joinPerHour = 10.0)),
    ) {
        // Wrong guesses count as well as right ones.
        repeat(10) { assertEquals(HttpStatusCode.Forbidden, join("guess$it", "wrong-$it").status) }
        val r = join("guess99", "wrong-99")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("rate_limited", errorCode(r))
        // Even the right code is refused now, and so is identity import.
        assertEquals("rate_limited", errorCode(join("real")))
        assertEquals("rate_limited", errorCode(importIdentity("x".repeat(43))))
        assertEquals(0, env.db.countUsers())
        // One hour later the bucket has refilled by ten attempts.
        env.advance(3_600_000)
        assertEquals(HttpStatusCode.Created, join("real").status)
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
        val t = joinToken("alice03")
        repeat(10) { assertEquals(HttpStatusCode.OK, post("/me", """{"avatar":${it % 8}}""", t).status) }
        assertEquals("rate_limited", errorCode(post("/me", """{"avatar":1}""", t)))
        assertEquals(HttpStatusCode.OK, get("/me", t).status)
    }

    @Test
    fun differentIdentitiesGetDifferentTokens() = runApi {
        assertNotEquals(joinToken("a1"), joinToken("a2"))
    }
}
