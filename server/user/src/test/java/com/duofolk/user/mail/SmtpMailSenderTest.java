package com.duofolk.user.mail;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmtpMailSenderTest {
    @Test
    void sendsLocalizedRegistrationAndPasswordResetMessages() throws Exception {
        var smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
        smtp.start();
        try {
            var transport = new JavaMailSenderImpl();
            transport.setHost("127.0.0.1");
            transport.setPort(smtp.getSmtp().getPort());
            transport.setDefaultEncoding("UTF-8");
            var mail = new SmtpMailSender(transport, "no-reply@example.org");

            mail.send("register-zh@example.org", "register", "123456", "zh-CN");
            mail.send("reset-zh@example.org", "resetPassword", "654321", "zh-CN");
            mail.send("register-en@example.org", "register", "123456", "en");
            mail.send("reset-en@example.org", "resetPassword", "654321", "en");

            assertTrue(smtp.waitForIncomingEmail(3000, 4));
            var messages = smtp.getReceivedMessages();
            assertEquals("[duofolk] 注册验证码", messages[0].getSubject());
            assertEquals("""
                    你正在注册 duofolk 账号。

                    验证码：123456
                    10 分钟内有效，请勿向他人泄露。
                    如果这不是你的操作，请忽略此邮件。
                    """.stripTrailing(), normalize(messages[0].getContent()));
            assertEquals("[duofolk] 找回密码验证码", messages[1].getSubject());
            assertEquals("""
                    你正在找回 duofolk 账号的密码。

                    验证码：654321
                    10 分钟内有效，请勿向他人泄露。
                    如果你没有发起此操作，请忽略此邮件。
                    """.stripTrailing(), normalize(messages[1].getContent()));
            assertEquals("[duofolk] Registration code", messages[2].getSubject());
            assertEquals("""
                    You are registering a duofolk account.

                    Verification code: 123456
                    It expires in 10 minutes. Do not share it with anyone.
                    If this was not you, ignore this email.
                    """.stripTrailing(), normalize(messages[2].getContent()));
            assertEquals("[duofolk] Password reset code", messages[3].getSubject());
            assertEquals("""
                    You requested to reset the password for your duofolk account.

                    Verification code: 654321
                    It expires in 10 minutes. Do not share it with anyone.
                    If you did not request this change, ignore this email.
                    """.stripTrailing(), normalize(messages[3].getContent()));
            assertFalse(mail.development());
        } finally {
            smtp.stop();
        }
    }

    private static String normalize(Object content) {
        return content.toString().replace("\r\n", "\n").stripTrailing();
    }
}
