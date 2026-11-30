package ru.emyxar.signup.email.verify.services.impl;

import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import ru.emyxar.signup.email.verify.dto.RedisMailDto;
import ru.emyxar.signup.email.verify.entities.UserEntity;
import ru.emyxar.signup.email.verify.model.RegisterConfirmV1Request;
import ru.emyxar.signup.email.verify.model.RegisterResendV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Response;
import ru.emyxar.signup.email.verify.repositories.UserRepository;
import ru.emyxar.signup.email.verify.services.AuthService;
import ru.emyxar.signup.email.verify.services.MailService;
import ru.emyxar.signup.email.verify.utils.JwtUtils;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final TemplateEngine templateEngine;
    private final MailService mailService;
    private final JwtUtils jwtUtils;
    private final StringRedisTemplate redisTemplate;

    @Value("${app.frontend.email-verify-url}")
    private String emailVerifyFrontendUrl;

    @Value("${jwt.email.verify.expiration}")
    private Long emailVerifyTokenExpiration;

    @Value("${app.resend.rate-limit-seconds:60}")
    private Long resendRateLimitSeconds;

    @Override
    @Transactional
    public RegisterV1Response registration(RegisterV1Request request) {
        if (userRepository.existsUserByEmail(request.getEmail())) {
            log.warn("Пользователь с email: {} уже существует", request.getEmail());
            throw new RuntimeException("Пользователь с таким email уже существует");
        }

        try {
            log.info("Выполняется запись пользователя в БД");
            UserEntity user = new UserEntity();
            user.setEmail(request.getEmail());
            user.setFullName(request.getFullName());
            // Без Spring Security нет шифрования пароля - реализация просто пример
            user.setPassword(request.getPassword());
            user.setActive(false);
            userRepository.saveAndFlush(user);

            sendVerificationEmail(user);

            log.info("Пользователь {} успешно зарегистрирован", user.getId());
            return new RegisterV1Response(user.getId().toString());
        } catch (Exception e) {
            log.error("Произошла ошибка при создании пользователя: {}", e.getMessage());
            throw new RuntimeException("Произошла ошибка при создании пользователя");
        }
    }

    @Override
    public void registrationConfirm(RegisterConfirmV1Request request) {
        Claims claims = jwtUtils.parseClaimsFromToken(request.getToken());

        if ("emailVerify".equals(claims.get("type", String.class))) {
            // Ссылка действительна, только если её jti — последний выданный для этого email
            String currentJti = redisTemplate.opsForValue().get("EVC:" + claims.getSubject());
            if (currentJti == null || !currentJti.equals(claims.getId())) {
                throw new RuntimeException("Ссылка устарела, запросите новое письмо");
            }

            UserEntity userEntity = userRepository.findByEmail(claims.getSubject()).orElseThrow(
                    () -> new RuntimeException("Пользователь не найден")
            );

            if (!userEntity.isActive()){
                userEntity.setActive(true);
                userRepository.saveAndFlush(userEntity);
                redisTemplate.delete("EV:" + claims.getId());
                redisTemplate.delete("EVC:" + claims.getSubject());
            } else {
                throw new RuntimeException("Почта уже подтверждена");
            }

        } else {
            throw new RuntimeException("Неверный тип токена");
        }
    }

    @Override
    public void registrationResend(RegisterResendV1Request request) {
        UserEntity user = userRepository.findByEmail(request.getEmail()).orElseThrow(
                () -> new RuntimeException("Пользователь не найден")
        );

        if (user.isActive()) {
            throw new RuntimeException("Почта уже подтверждена");
        }

        // Rate-limit: атомарный SET NX EX — один resend на email за интервал
        String rateLimitKey = "RL:resend:" + request.getEmail();
        Boolean allowed = redisTemplate.opsForValue()
                .setIfAbsent(rateLimitKey, "1", Duration.ofSeconds(resendRateLimitSeconds));
        if (Boolean.FALSE.equals(allowed)) {
            throw new RuntimeException(
                    "Повторная отправка возможна не чаще, чем раз в " + resendRateLimitSeconds + " сек."
            );
        }

        sendVerificationEmail(user);
        log.info("Повторное письмо с подтверждением отправлено пользователю {}", user.getId());
    }

    private void sendVerificationEmail(UserEntity user) {
        String verifyToken = jwtUtils.generateEmailVerifyToken(user.getEmail());
        Claims claims = jwtUtils.parseClaimsFromToken(verifyToken);

        Context context = new Context();
        context.setVariable("username", user.getFullName());
        context.setVariable("verificationLink", emailVerifyFrontendUrl + verifyToken);
        String htmlContent = templateEngine.process("mail/verify-email", context);

        String key = "EV:" + claims.getId();
        RedisMailDto redisMailDto = new RedisMailDto(key, "sent", emailVerifyTokenExpiration);
        // Фиксируем актуальный jti для email — все предыдущие ссылки становятся недействительными
        redisTemplate.opsForValue().set(
                "EVC:" + user.getEmail(), claims.getId(), Duration.ofMillis(emailVerifyTokenExpiration));
        mailService.send(user.getEmail(), "Подтверждение почты", htmlContent, redisMailDto);
    }
}
