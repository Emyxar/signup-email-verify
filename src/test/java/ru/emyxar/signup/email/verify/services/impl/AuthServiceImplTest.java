package ru.emyxar.signup.email.verify.services.impl;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import ru.emyxar.signup.email.verify.dto.RedisMailDto;
import ru.emyxar.signup.email.verify.entities.UserEntity;
import ru.emyxar.signup.email.verify.model.RegisterConfirmV1Request;
import ru.emyxar.signup.email.verify.model.RegisterResendV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Response;
import ru.emyxar.signup.email.verify.repositories.UserRepository;
import ru.emyxar.signup.email.verify.services.MailService;
import ru.emyxar.signup.email.verify.utils.JwtUtils;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    private static final String EMAIL = "user@test.com";
    private static final String FULL_NAME = "Test User";
    private static final String PASSWORD = "password123";
    private static final String FRONTEND_URL = "http://frontend/verify?token=";
    private static final long TOKEN_TTL_MS = 300_000L;
    private static final long RATE_LIMIT_SECONDS = 60L;

    @Mock
    private UserRepository userRepository;
    @Mock
    private TemplateEngine templateEngine;
    @Mock
    private MailService mailService;
    @Mock
    private JwtUtils jwtUtils;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(authService, "emailVerifyFrontendUrl", FRONTEND_URL);
        ReflectionTestUtils.setField(authService, "emailVerifyTokenExpiration", TOKEN_TTL_MS);
        ReflectionTestUtils.setField(authService, "resendRateLimitSeconds", RATE_LIMIT_SECONDS);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    /** Стабит цепочку sendVerificationEmail: генерация токена, парсинг jti, рендер шаблона. */
    private void stubEmailSending(String email, String jti) {
        String token = "token-" + jti;
        when(jwtUtils.generateEmailVerifyToken(email)).thenReturn(token);
        Claims claims = mock(Claims.class);
        lenient().when(claims.getId()).thenReturn(jti);
        when(jwtUtils.parseClaimsFromToken(token)).thenReturn(claims);
        when(templateEngine.process(eq("mail/verify-email"), any(Context.class))).thenReturn("<html/>");
    }

    private static RegisterV1Request registerRequest() {
        return new RegisterV1Request(EMAIL, FULL_NAME, PASSWORD, PASSWORD);
    }

    private static UserEntity inactiveUser() {
        UserEntity user = new UserEntity();
        user.setEmail(EMAIL);
        user.setFullName(FULL_NAME);
        user.setPassword(PASSWORD);
        user.setActive(false);
        return user;
    }

    @Nested
    @DisplayName("registration()")
    class Registration {

        @Test
        @DisplayName("Успех: пользователь сохраняется неактивным, письмо отправляется, jti пишется в Redis")
        void success_savesInactiveUserAndSendsEmail() {
            when(userRepository.existsUserByEmail(EMAIL)).thenReturn(false);
            stubEmailSending(EMAIL, "jti-1");

            RegisterV1Response response = authService.registration(registerRequest());

            ArgumentCaptor<UserEntity> userCaptor = ArgumentCaptor.forClass(UserEntity.class);
            verify(userRepository).saveAndFlush(userCaptor.capture());
            UserEntity saved = userCaptor.getValue();
            assertThat(saved.getEmail()).isEqualTo(EMAIL);
            assertThat(saved.getFullName()).isEqualTo(FULL_NAME);
            assertThat(saved.getPassword()).isEqualTo(PASSWORD);
            assertThat(saved.isActive()).isFalse();

            assertThat(response.getId()).isEqualTo(saved.getId().toString());

            ArgumentCaptor<Context> contextCaptor = ArgumentCaptor.forClass(Context.class);
            verify(templateEngine).process(eq("mail/verify-email"), contextCaptor.capture());
            assertThat(contextCaptor.getValue().getVariable("username")).isEqualTo(FULL_NAME);
            assertThat(contextCaptor.getValue().getVariable("verificationLink"))
                    .isEqualTo(FRONTEND_URL + "token-jti-1");

            verify(valueOperations).set(eq("EVC:" + EMAIL), eq("jti-1"), eq(Duration.ofMillis(TOKEN_TTL_MS)));

            ArgumentCaptor<RedisMailDto> mailDtoCaptor = ArgumentCaptor.forClass(RedisMailDto.class);
            verify(mailService).send(eq(EMAIL), eq("Подтверждение почты"), eq("<html/>"), mailDtoCaptor.capture());
            assertThat(mailDtoCaptor.getValue().key()).isEqualTo("EV:jti-1");
            assertThat(mailDtoCaptor.getValue().value()).isEqualTo("sent");
            assertThat(mailDtoCaptor.getValue().ttl()).isEqualTo(TOKEN_TTL_MS);
        }

        @Test
        @DisplayName("Email уже занят — исключение, пользователь и письмо не создаются")
        void duplicateEmail_throws() {
            when(userRepository.existsUserByEmail(EMAIL)).thenReturn(true);

            assertThatThrownBy(() -> authService.registration(registerRequest()))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Пользователь с таким email уже существует");

            verify(userRepository, never()).saveAndFlush(any());
            verifyNoInteractions(mailService, templateEngine, jwtUtils);
        }

        @Test
        @DisplayName("Ошибка БД при сохранении — оборачивается в общее исключение")
        void databaseError_throwsWrappedException() {
            when(userRepository.existsUserByEmail(EMAIL)).thenReturn(false);
            when(userRepository.saveAndFlush(any(UserEntity.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            assertThatThrownBy(() -> authService.registration(registerRequest()))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Произошла ошибка при создании пользователя");

            verifyNoInteractions(mailService);
        }
    }

    @Nested
    @DisplayName("registrationConfirm()")
    class RegistrationConfirm {

        private Claims stubValidClaims(String jti) {
            Claims claims = mock(Claims.class);
            when(claims.get("type", String.class)).thenReturn("emailVerify");
            lenient().when(claims.getSubject()).thenReturn(EMAIL);
            lenient().when(claims.getId()).thenReturn(jti);
            when(jwtUtils.parseClaimsFromToken(anyString())).thenReturn(claims);
            return claims;
        }

        @Test
        @DisplayName("Успех: пользователь активируется, ключи Redis очищаются")
        void success_activatesUserAndCleansRedis() {
            stubValidClaims("jti-1");
            when(valueOperations.get("EVC:" + EMAIL)).thenReturn("jti-1");
            UserEntity user = inactiveUser();
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));

            authService.registrationConfirm(new RegisterConfirmV1Request("valid-token"));

            assertThat(user.isActive()).isTrue();
            verify(userRepository).saveAndFlush(user);
            verify(redisTemplate).delete("EV:jti-1");
            verify(redisTemplate).delete("EVC:" + EMAIL);
        }

        @Test
        @DisplayName("Токен другого типа — исключение")
        void wrongTokenType_throws() {
            Claims claims = mock(Claims.class);
            when(claims.get("type", String.class)).thenReturn("access");
            when(jwtUtils.parseClaimsFromToken(anyString())).thenReturn(claims);

            assertThatThrownBy(() -> authService.registrationConfirm(new RegisterConfirmV1Request("token")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Неверный тип токена");

            verify(userRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("jti в Redis отличается (ссылка устарела) — исключение")
        void staleJti_throws() {
            stubValidClaims("jti-old");
            when(valueOperations.get("EVC:" + EMAIL)).thenReturn("jti-new");

            assertThatThrownBy(() -> authService.registrationConfirm(new RegisterConfirmV1Request("token")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Ссылка устарела, запросите новое письмо");

            verify(userRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("jti в Redis отсутствует (TTL истёк) — исключение")
        void missingJtiInRedis_throws() {
            stubValidClaims("jti-1");
            when(valueOperations.get("EVC:" + EMAIL)).thenReturn(null);

            assertThatThrownBy(() -> authService.registrationConfirm(new RegisterConfirmV1Request("token")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Ссылка устарела, запросите новое письмо");
        }

        @Test
        @DisplayName("Пользователь из токена не найден — исключение")
        void userNotFound_throws() {
            stubValidClaims("jti-1");
            when(valueOperations.get("EVC:" + EMAIL)).thenReturn("jti-1");
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.registrationConfirm(new RegisterConfirmV1Request("token")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Пользователь не найден");
        }

        @Test
        @DisplayName("Почта уже подтверждена — исключение, повторной активации нет")
        void alreadyActive_throws() {
            stubValidClaims("jti-1");
            when(valueOperations.get("EVC:" + EMAIL)).thenReturn("jti-1");
            UserEntity user = inactiveUser();
            user.setActive(true);
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> authService.registrationConfirm(new RegisterConfirmV1Request("token")))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Почта уже подтверждена");

            verify(userRepository, never()).saveAndFlush(any());
        }
    }

    @Nested
    @DisplayName("registrationResend()")
    class RegistrationResend {

        private final RegisterResendV1Request request = new RegisterResendV1Request(EMAIL);

        @Test
        @DisplayName("Успех: rate-limit ключ ставится, письмо уходит с новым jti")
        void success_sendsNewEmail() {
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(inactiveUser()));
            when(valueOperations.setIfAbsent(eq("RL:resend:" + EMAIL), eq("1"), eq(Duration.ofSeconds(RATE_LIMIT_SECONDS))))
                    .thenReturn(true);
            stubEmailSending(EMAIL, "jti-2");

            authService.registrationResend(request);

            verify(valueOperations).set(eq("EVC:" + EMAIL), eq("jti-2"), eq(Duration.ofMillis(TOKEN_TTL_MS)));
            verify(mailService).send(eq(EMAIL), eq("Подтверждение почты"), eq("<html/>"), any(RedisMailDto.class));
        }

        @Test
        @DisplayName("Пользователь не найден — исключение")
        void userNotFound_throws() {
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.registrationResend(request))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Пользователь не найден");

            verifyNoInteractions(mailService);
        }

        @Test
        @DisplayName("Почта уже подтверждена — исключение, письмо не отправляется")
        void alreadyActive_throws() {
            UserEntity user = inactiveUser();
            user.setActive(true);
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> authService.registrationResend(request))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("Почта уже подтверждена");

            verifyNoInteractions(mailService);
        }

        @Test
        @DisplayName("Rate-limit: повторная отправка раньше интервала — исключение")
        void rateLimited_throws() {
            when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(inactiveUser()));
            when(valueOperations.setIfAbsent(eq("RL:resend:" + EMAIL), eq("1"), eq(Duration.ofSeconds(RATE_LIMIT_SECONDS))))
                    .thenReturn(false);

            assertThatThrownBy(() -> authService.registrationResend(request))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("Повторная отправка возможна не чаще");

            verifyNoInteractions(mailService);
        }
    }
}
