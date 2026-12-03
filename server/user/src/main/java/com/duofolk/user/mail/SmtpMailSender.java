package com.duofolk.user.mail;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class SmtpMailSender implements MailDelivery {
    private static final Logger LOG = LoggerFactory.getLogger(SmtpMailSender.class);
    private final JavaMailSender sender;
    private final String from;

    public SmtpMailSender(JavaMailSender sender, String from) {
        if (from == null || from.isBlank()) {
            throw new IllegalArgumentException("SMTP_FROM is required when SMTP_HOST is set");
        }
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void send(String email, String purpose, String code, String language) {
        boolean reset = "resetPassword".equals(purpose);
        boolean chinese = "zh-CN".equals(language);
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(email);
        message.setSubject(
                chinese
                        ? (reset ? "[duofolk] 找回密码验证码" : "[duofolk] 注册验证码")
                        : (reset ? "[duofolk] Password reset code" : "[duofolk] Registration code"));
        message.setText(chinese ? chineseText(reset, code) : englishText(reset, code));
        var executor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("mail-send-", 0).factory());
        var delivery = executor.submit(() -> sender.send(message));
        try {
            delivery.get(20, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            delivery.cancel(true);
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.UNAVAILABLE, "Email delivery is temporarily unavailable");
        } catch (ExecutionException | TimeoutException failure) {
            delivery.cancel(true);
            LOG.warn("Email delivery failed", failure);
            throw new ApiException(ErrorCode.UNAVAILABLE, "Email delivery is temporarily unavailable");
        } finally {
            executor.shutdownNow();
        }
    }

    @Override
    public boolean development() {
        return false;
    }

    private static String chineseText(boolean reset, String code) {
        return """
                %s

                验证码：%s
                10 分钟内有效，请勿向他人泄露。
                %s
                """.formatted(
                        reset ? "你正在找回 duofolk 账号的密码。" : "你正在注册 duofolk 账号。",
                        code,
                        reset ? "如果你没有发起此操作，请忽略此邮件。" : "如果这不是你的操作，请忽略此邮件。");
    }

    private static String englishText(boolean reset, String code) {
        return """
                %s

                Verification code: %s
                It expires in 10 minutes. Do not share it with anyone.
                %s
                """.formatted(
                        reset
                                ? "You requested to reset the password for your duofolk account."
                                : "You are registering a duofolk account.",
                        code,
                        reset
                                ? "If you did not request this change, ignore this email."
                                : "If this was not you, ignore this email.");
    }
}
