package ru.emyxar.signup.email.verify.utils;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtUtilsTest {

    private static final String SECRET = "test-secret-key-for-jwt-signing-at-least-32-bytes!!";
    private static final String OTHER_SECRET = "another-secret-key-for-jwt-signing-32-bytes!!!";
    private static final long EXPIRATION_MS = 300_000L;
    private static final String EMAIL = "user@test.com";

    private JwtUtils jwtUtils;

    @BeforeEach
    void setUp() {
        jwtUtils = createJwtUtils(SECRET, EXPIRATION_MS);
    }

    private static JwtUtils createJwtUtils(String secret, long expirationMs) {
        JwtUtils utils = new JwtUtils();
        ReflectionTestUtils.setField(utils, "secret", secret);
        ReflectionTestUtils.setField(utils, "emailVerifyTokenExpiration", expirationMs);
        utils.init();
        return utils;
    }

    @Test
    @DisplayName("Сгенерированный токен парсится обратно: subject, type, jti и срок жизни корректны")
    void generateAndParse_roundTrip_returnsExpectedClaims() {
        long before = System.currentTimeMillis();

        String token = jwtUtils.generateEmailVerifyToken(EMAIL);
        Claims claims = jwtUtils.parseClaimsFromToken(token);

        assertThat(claims.getSubject()).isEqualTo(EMAIL);
        assertThat(claims.get("type", String.class)).isEqualTo("emailVerify");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getIssuedAt()).isNotNull();
        assertThat(claims.getExpiration())
                .isAfter(new Date(before))
                .isBeforeOrEqualTo(new Date(System.currentTimeMillis() + EXPIRATION_MS + 1000));
    }

    @Test
    @DisplayName("Два токена для одного email имеют разные jti")
    void generate_twice_producesDifferentJti() {
        String first = jwtUtils.generateEmailVerifyToken(EMAIL);
        String second = jwtUtils.generateEmailVerifyToken(EMAIL);

        assertThat(first).isNotEqualTo(second);
        assertThat(jwtUtils.parseClaimsFromToken(first).getId())
                .isNotEqualTo(jwtUtils.parseClaimsFromToken(second).getId());
    }

    @Test
    @DisplayName("Мусор вместо токена — RuntimeException с понятным сообщением")
    void parse_garbageToken_throwsRuntimeException() {
        assertThatThrownBy(() -> jwtUtils.parseClaimsFromToken("not-a-jwt-token"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Недействительный или истекший токен");
    }

    @Test
    @DisplayName("null и пустой токен — RuntimeException")
    void parse_nullOrBlankToken_throwsRuntimeException() {
        assertThatThrownBy(() -> jwtUtils.parseClaimsFromToken(null))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Недействительный или истекший токен");

        assertThatThrownBy(() -> jwtUtils.parseClaimsFromToken(""))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Недействительный или истекший токен");
    }

    @Test
    @DisplayName("Токен, подписанный другим ключом, не принимается")
    void parse_tokenSignedWithDifferentKey_throwsRuntimeException() {
        JwtUtils foreignUtils = createJwtUtils(OTHER_SECRET, EXPIRATION_MS);
        String foreignToken = foreignUtils.generateEmailVerifyToken(EMAIL);

        assertThatThrownBy(() -> jwtUtils.parseClaimsFromToken(foreignToken))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Недействительный или истекший токен");
    }

    @Test
    @DisplayName("Истекший токен не принимается")
    void parse_expiredToken_throwsRuntimeException() {
        JwtUtils shortLivedUtils = createJwtUtils(SECRET, -1000L);
        String expiredToken = shortLivedUtils.generateEmailVerifyToken(EMAIL);

        assertThatThrownBy(() -> shortLivedUtils.parseClaimsFromToken(expiredToken))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Недействительный или истекший токен");
    }
}
