package com.kc.board.server

import jakarta.mail.Authenticator
import jakarta.mail.Message
import jakarta.mail.PasswordAuthentication
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import java.util.Properties

/** Sends plain-text mail. Implementations may block; callers run them off the request path. */
fun interface Mailer {
    fun send(to: String, subject: String, body: String)
}

class SmtpMailer(private val cfg: SmtpSettings) : Mailer {
    private val session: Session by lazy {
        val p = Properties()
        p["mail.smtp.host"] = cfg.host
        p["mail.smtp.port"] = cfg.port.toString()
        p["mail.smtp.connectiontimeout"] = "10000"
        p["mail.smtp.timeout"] = "15000"
        p["mail.smtp.writetimeout"] = "15000"
        when (cfg.security) {
            "starttls" -> {
                p["mail.smtp.starttls.enable"] = "true"
                p["mail.smtp.starttls.required"] = "true"
                p["mail.smtp.ssl.checkserveridentity"] = "true"
            }
            "ssl" -> {
                p["mail.smtp.ssl.enable"] = "true"
                p["mail.smtp.ssl.checkserveridentity"] = "true"
            }
        }
        val user = cfg.user
        if (user != null) {
            p["mail.smtp.auth"] = "true"
            Session.getInstance(p, object : Authenticator() {
                override fun getPasswordAuthentication() = PasswordAuthentication(user, cfg.password ?: "")
            })
        } else {
            Session.getInstance(p)
        }
    }

    override fun send(to: String, subject: String, body: String) {
        val msg = MimeMessage(session)
        msg.setFrom(InternetAddress(cfg.from))
        msg.setRecipient(Message.RecipientType.TO, InternetAddress(to))
        msg.setSubject(subject, "UTF-8")
        msg.setText(body, "UTF-8")
        Transport.send(msg)
    }
}
