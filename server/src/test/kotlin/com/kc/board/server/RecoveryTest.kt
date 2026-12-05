package com.kc.board.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecoveryTest {
    private val minute = 60_000L

    @Test
    fun forgotAndResetFlow() = runApi {
        val t1 = registerToken("alice01", extra = ""","email":"alice@example.com"""")
        val t2 = loginToken("alice01")

        val f = post("/forgot", """{"username":"alice01"}""")
        assertEquals(HttpStatusCode.OK, f.status)
        assertEquals(1, env.mails.size)
        val mail = env.mails[0]
        assertEquals("alice@example.com", mail.to)
        assertEquals(6, mail.code.length)

        val reset = post("/reset", """{"username":"alice01","code":"${mail.code}","newPassword":"brand-new-pass"}""")
        assertEquals(HttpStatusCode.OK, reset.status)
        // All sessions revoked, old password dead, new one works.
        assertEquals(HttpStatusCode.Unauthorized, get("/me", t1).status)
        assertEquals(HttpStatusCode.Unauthorized, get("/me", t2).status)
        assertEquals(HttpStatusCode.Unauthorized, login("alice01", "password123").status)
        assertEquals(HttpStatusCode.OK, login("alice01", "brand-new-pass").status)
        // The code is single use.
        val again = post("/reset", """{"username":"alice01","code":"${mail.code}","newPassword":"another-pass1"}""")
        assertEquals("invalid_code", errorCode(again))
    }

    @Test
    fun forgotAnswersTheSameForUnknownAndMaillessUsers() = runApi {
        registerToken("noemail")
        registerToken("withmail", extra = ""","email":"w@example.com"""")
        val known = post("/forgot", """{"username":"withmail"}""")
        val noMail = post("/forgot", """{"username":"noemail"}""")
        val unknown = post("/forgot", """{"username":"ghost"}""")
        assertEquals(HttpStatusCode.OK, known.status)
        assertEquals(known.bodyAsText(), noMail.bodyAsText())
        assertEquals(known.bodyAsText(), unknown.bodyAsText())
        assertEquals(1, env.mails.size) // only the user with an email got mail
    }

    @Test
    fun forgotReportsDisabledWhenSmtpNotConfigured() = runApi(withMailer = false) {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        val r = post("/forgot", """{"username":"alice01"}""")
        assertEquals(HttpStatusCode.ServiceUnavailable, r.status)
        assertEquals("mail_disabled", errorCode(r))
        assertEquals("服务器未开启邮件找回", json(r)["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun codeExpiresAfterTenMinutes() = runApi {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        post("/forgot", """{"username":"alice01"}""")
        val code = env.mails.single().code
        env.advance(10 * minute + 1000)
        val r = post("/reset", """{"username":"alice01","code":"$code","newPassword":"brand-new-pass"}""")
        assertEquals("invalid_code", errorCode(r))
        assertEquals(HttpStatusCode.OK, login("alice01", "password123").status)
    }

    @Test
    fun codeStillValidJustBeforeExpiry() = runApi {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        post("/forgot", """{"username":"alice01"}""")
        val code = env.mails.single().code
        env.advance(9 * minute)
        assertEquals(HttpStatusCode.OK, post("/reset", """{"username":"alice01","code":"$code","newPassword":"brand-new-pass"}""").status)
    }

    @Test
    fun fiveWrongAttemptsBurnTheCode() = runApi {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        post("/forgot", """{"username":"alice01"}""")
        val code = env.mails.single().code
        val wrong = if (code == "000000") "111111" else "000000"
        repeat(5) {
            assertEquals("invalid_code", errorCode(post("/reset", """{"username":"alice01","code":"$wrong","newPassword":"brand-new-pass"}""")))
        }
        // Even the right code no longer works.
        assertEquals("invalid_code", errorCode(post("/reset", """{"username":"alice01","code":"$code","newPassword":"brand-new-pass"}""")))
        assertEquals(HttpStatusCode.OK, login("alice01", "password123").status)
        // A fresh code can be requested afterwards.
        post("/forgot", """{"username":"alice01"}""")
        val fresh = env.mails.last().code
        assertEquals(HttpStatusCode.OK, post("/reset", """{"username":"alice01","code":"$fresh","newPassword":"brand-new-pass"}""").status)
    }

    @Test
    fun resetValidatesNewPasswordAndUnknownUser() = runApi {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        post("/forgot", """{"username":"alice01"}""")
        val code = env.mails.single().code
        assertEquals("invalid_password", errorCode(post("/reset", """{"username":"alice01","code":"$code","newPassword":"short"}""")))
        assertEquals("invalid_code", errorCode(post("/reset", """{"username":"ghost","code":"123456","newPassword":"brand-new-pass"}""")))
        // The failed validation did not consume the code.
        assertEquals(HttpStatusCode.OK, post("/reset", """{"username":"alice01","code":"$code","newPassword":"brand-new-pass"}""").status)
    }

    @Test
    fun forgotIsRateLimitedPerUser() = runApi(
        settings = testSettings(rate = RateSettings(ipBurst = 1000, ipPerMinute = 1000.0, forgotBurst = 2, forgotPerHour = 0.001)),
    ) {
        registerToken("alice01", extra = ""","email":"a@example.com"""")
        repeat(2) { assertEquals(HttpStatusCode.OK, post("/forgot", """{"username":"alice01"}""").status) }
        val r = post("/forgot", """{"username":"alice01"}""")
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertTrue(env.mails.size == 2)
    }
}
