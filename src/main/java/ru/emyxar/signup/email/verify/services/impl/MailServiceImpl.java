package ru.emyxar.signup.email.verify.services.impl;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import ru.emyxar.signup.email.verify.dto.RedisMailDto;
import ru.emyxar.signup.email.verify.services.MailService;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class MailServiceImpl implements MailService {

    @Value("${spring.mail.username}")
    private String username;

    private final JavaMailSender javaMailSender;
    private final StringRedisTemplate redisTemplate;

    // В идеале реализовать Outbox паттерн
    @Async
    @Override
    public void send(String emailTo, String subject, String htmlContent, RedisMailDto mailDto) {
        if (Boolean.TRUE.equals(redisTemplate.hasKey(mailDto.key()))){
            throw new RuntimeException("Письмо уже отправлено");
        }

        MimeMessage message = javaMailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");

        try {
            helper.setTo(emailTo);
            helper.setFrom(username);
            helper.setSubject(subject);
            helper.setText(htmlContent, true);
            redisTemplate.opsForValue().set(mailDto.key(), mailDto.value(), Duration.ofMillis(mailDto.ttl()));
            javaMailSender.send(message);
        } catch (MessagingException | MailException e) {
            log.error("Ошибка отправки письма {}", e.getMessage());
            redisTemplate.delete(mailDto.key());
            throw new RuntimeException("Ошибка отправки письма");
        }
    }
}
