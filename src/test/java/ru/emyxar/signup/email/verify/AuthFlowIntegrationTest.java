package ru.emyxar.signup.email.verify;

import com.jayway.jsonpath.JsonPath;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.emyxar.signup.email.verify.repositories.UserRepository;
import ru.emyxar.signup.email.verify.utils.JwtUtils;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;

/**
 * Сквозной интеграционный тест на реальном HTTP-сервере (RANDOM_PORT):
 * HTTP -> сервис -> H2 -> (in-memory) Redis -> (перехваченная) почта.
 * Реальные JWT, Thymeleaf-шаблон и бизнес-логика; JavaMailSender замокан,
 * StringRedisTemplate заменён in-memory картой.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class AuthFlowIntegrationTest {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("token=([A-Za-z0-9_\\-.]+)");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtUtils jwtUtils;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private StringRedisTemplate redisTemplate;

    private ValueOperations<String, String> valueOperations;

    /** In-memory замена Redis: jti токенов, ключи писем, rate-limit. */
    private Map<String, String> redisStore;

    /** Письма, «отправленные» через замоканный JavaMailSender (MailService работает @Async). */
    private List<MimeMessage> sentMessages;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userRepository.deleteAll();
        redisStore = new ConcurrentHashMap<>();
        sentMessages = new CopyOnWriteArrayList<>();
        valueOperations = org.mockito.Mockito.mock(ValueOperations.class);

        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(valueOperations.get(anyString()))
                .thenAnswer(inv -> redisStore.get(inv.getArgument(0)));
        lenient().doAnswer(inv -> {
                    redisStore.put(inv.getArgument(0), inv.getArgument(1));
                    return null;
                })
                .when(valueOperations).set(anyString(), anyString(), any(Duration.class));
        lenient().when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> redisStore.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        lenient().when(redisTemplate.delete(anyString()))
                .thenAnswer(inv -> redisStore.remove(inv.getArgument(0)) != null);
        lenient().when(redisTemplate.hasKey(anyString()))
                .thenAnswer(inv -> redisStore.containsKey(inv.getArgument(0)));

        lenient().when(javaMailSender.createMimeMessage())
                .thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        lenient().doAnswer(inv -> {
                    sentMessages.add(inv.getArgument(0));
                    return null;
                })
                .when(javaMailSender).send(any(MimeMessage.class));
    }

    // ---------- helpers ----------

    private static HttpEntity<String> json(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private ResponseEntity<String> register(String email) {
        return restTemplate.postForEntity("/api/v1/auth/register", json("""
                {"email":"%s","fullName":"Test User",
                 "password":"password123","confirmPassword":"password123"}
                """.formatted(email)), String.class);
    }

    private ResponseEntity<String> confirm(String token) {
        return restTemplate.postForEntity("/api/v1/auth/register/confirm",
                json("{\"token\":\"%s\"}".formatted(token)), String.class);
    }

    private ResponseEntity<String> resend(String email) {
        return restTemplate.postForEntity("/api/v1/auth/register/resend",
                json("{\"email\":\"%s\"}".formatted(email)), String.class);
    }

    private void awaitEmails(int count) {
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(sentMessages).hasSizeGreaterThanOrEqualTo(count));
    }

    private static String extractToken(MimeMessage message) {
        try {
            String html = (String) message.getContent();
            Matcher matcher = TOKEN_PATTERN.matcher(html);
            assertThat(matcher.find()).as("В письме должна быть ссылка с токеном").isTrue();
            return matcher.group(1);
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось прочитать письмо", e);
        }
    }

    private String jtiOf(String token) {
        return jwtUtils.parseClaimsFromToken(token).getId();
    }

    private boolean isActive(String email) {
        return userRepository.findByEmail(email).orElseThrow().isActive();
    }

    // ---------- tests ----------

    @Test
    @DisplayName("Полный цикл: регистрация -> письмо со ссылкой -> подтверждение -> пользователь активен")
    void fullFlow_registerConfirm_activatesUser() {
        String email = "flow@test.com";

        ResponseEntity<String> registerResponse = register(email);
        assertThat(registerResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(JsonPath.<Object>read(registerResponse.getBody(), "$.status")).isEqualTo(true);
        assertThat(JsonPath.<Object>read(registerResponse.getBody(), "$.data.id")).isInstanceOf(String.class);

        awaitEmails(1);
        assertThat(isActive(email)).isFalse();

        String token = extractToken(sentMessages.get(0));
        assertThat(redisStore).containsEntry("EVC:" + email, jtiOf(token));
        assertThat(redisStore).containsKey("EV:" + jtiOf(token));

        ResponseEntity<String> confirmResponse = confirm(token);
        assertThat(confirmResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(JsonPath.<Object>read(confirmResponse.getBody(), "$.status")).isEqualTo(true);

        assertThat(isActive(email)).isTrue();
        // Ключи подтверждения очищены — ссылку нельзя переиспользовать
        assertThat(redisStore).doesNotContainKey("EVC:" + email)
                .doesNotContainKey("EV:" + jtiOf(token));
    }

    @Test
    @DisplayName("Повторная регистрация с тем же email — 500")
    void register_duplicateEmail_returns500() {
        String email = "dup@test.com";
        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(1);

        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(userRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("Подтверждение с невалидным токеном — 500, пользователь остаётся неактивным")
    void confirm_invalidToken_returns500() {
        String email = "invalid-token@test.com";
        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(1);

        assertThat(confirm("definitely.not-a.jwt").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(isActive(email)).isFalse();
    }

    @Test
    @DisplayName("После resend старая ссылка недействительна (500), новая подтверждает почту")
    void resend_invalidatesOldLink_newLinkWorks() {
        String email = "resend-flow@test.com";
        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resend(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(2);

        String currentJti = redisStore.get("EVC:" + email);
        assertThat(currentJti).isNotNull();

        String currentToken = null;
        String staleToken = null;
        for (MimeMessage message : sentMessages) {
            String token = extractToken(message);
            if (jtiOf(token).equals(currentJti)) {
                currentToken = token;
            } else {
                staleToken = token;
            }
        }
        assertThat(staleToken).as("Старое письмо должно содержать другой jti").isNotNull();
        assertThat(currentToken).isNotNull();

        assertThat(confirm(staleToken).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(isActive(email)).isFalse();

        assertThat(confirm(currentToken).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(isActive(email)).isTrue();
    }

    @Test
    @DisplayName("Rate-limit: повторный resend сразу после первого — 500, письмо не уходит")
    void resend_rateLimited_returns500() throws InterruptedException {
        String email = "rate-limit@test.com";
        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(1);

        assertThat(resend(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(2);

        assertThat(resend(email).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        // Даём асинхронной отправке шанс проявиться: третьего письма быть не должно
        Thread.sleep(500);
        assertThat(sentMessages).hasSize(2);
    }

    @Test
    @DisplayName("Resend для неизвестного email — 500")
    void resend_unknownEmail_returns500() {
        assertThat(resend("nobody@test.com").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(sentMessages).isEmpty();
    }

    @Test
    @DisplayName("Resend для уже подтверждённой почты — 500")
    void resend_alreadyConfirmed_returns500() throws InterruptedException {
        String email = "confirmed@test.com";
        assertThat(register(email).getStatusCode()).isEqualTo(HttpStatus.OK);
        awaitEmails(1);
        assertThat(confirm(extractToken(sentMessages.get(0))).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(resend(email).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        Thread.sleep(500);
        assertThat(sentMessages).hasSize(1);
    }
}
