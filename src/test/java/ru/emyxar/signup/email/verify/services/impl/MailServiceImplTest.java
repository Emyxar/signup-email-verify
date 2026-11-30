package ru.emyxar.signup.email.verify.services.impl;

import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import ru.emyxar.signup.email.verify.dto.RedisMailDto;

import java.time.Duration;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MailServiceImplTest {

    private static final String FROM = "noreply@test.com";
    private static final String EMAIL_TO = "user@test.com";
    private static final String SUBJECT = "Подтверждение почты";
    private static final String HTML = "<html><body>Подтвердите email</body></html>";
    private static final RedisMailDto MAIL_DTO = new RedisMailDto("EV:jti-1", "sent", 300_000L);

    @Mock
    private JavaMailSender javaMailSender;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private MailServiceImpl mailService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(mailService, "username", FROM);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(javaMailSender.createMimeMessage())
                .thenAnswer(invocation -> new MimeMessage(Session.getInstance(new Properties())));
    }

    @Test
    @DisplayName("Успех: письмо отправляется с нужными полями, ключ записывается в Redis")
    void send_success_sendsMailAndMarksKeyInRedis() throws Exception {
        when(redisTemplate.hasKey(MAIL_DTO.key())).thenReturn(false);

        mailService.send(EMAIL_TO, SUBJECT, HTML, MAIL_DTO);

        ArgumentCaptor<MimeMessage> messageCaptor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(javaMailSender).send(messageCaptor.capture());
        MimeMessage sent = messageCaptor.getValue();
        assertThat(sent.getRecipients(MimeMessage.RecipientType.TO))
                .containsExactly(new InternetAddress(EMAIL_TO));
        assertThat(sent.getFrom()).containsExactly(new InternetAddress(FROM));
        assertThat(sent.getSubject()).isEqualTo(SUBJECT);
        assertThat((String) sent.getContent()).contains("Подтвердите email");

        verify(valueOperations).set(MAIL_DTO.key(), MAIL_DTO.value(), Duration.ofMillis(MAIL_DTO.ttl()));
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    @DisplayName("Ключ уже есть в Redis (письмо отправлено) — исключение, отправки нет")
    void send_duplicateKey_throwsAndSkipsSending() {
        when(redisTemplate.hasKey(MAIL_DTO.key())).thenReturn(true);

        assertThatThrownBy(() -> mailService.send(EMAIL_TO, SUBJECT, HTML, MAIL_DTO))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Письмо уже отправлено");

        verify(javaMailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("Ошибка SMTP — ключ удаляется из Redis, выбрасывается исключение")
    void send_smtpFailure_deletesKeyAndThrows() {
        when(redisTemplate.hasKey(MAIL_DTO.key())).thenReturn(false);
        doThrow(new MailSendException("SMTP is down"))
                .when(javaMailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> mailService.send(EMAIL_TO, SUBJECT, HTML, MAIL_DTO))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Ошибка отправки письма");

        verify(redisTemplate).delete(MAIL_DTO.key());
    }
}
