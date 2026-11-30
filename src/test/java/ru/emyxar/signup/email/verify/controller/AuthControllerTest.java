package ru.emyxar.signup.email.verify.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import ru.emyxar.signup.email.verify.model.RegisterV1Response;
import ru.emyxar.signup.email.verify.services.AuthService;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Тест веб-слоя: AuthController с замоканным AuthService.
 * Проверяет HTTP-контракт эндпоинтов без БД, Redis и почты.
 */
@WebMvcTest(AuthController.class)
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @Test
    @DisplayName("POST /api/v1/auth/register — 200 и конверт {status, data.id, timestamp}")
    void register_returnsWrappedResponse() throws Exception {
        when(authService.registration(any())).thenReturn(new RegisterV1Response("user-id-123"));

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"user@test.com","fullName":"Test User",
                                 "password":"password123","confirmPassword":"password123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(true))
                .andExpect(jsonPath("$.data.id").value("user-id-123"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    @DisplayName("POST /api/v1/auth/register/confirm — 200 и status=true")
    void confirm_returnsSuccess() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"some-jwt-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(true))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    @DisplayName("POST /api/v1/auth/register/resend — 200 и status=true")
    void resend_returnsSuccess() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register/resend")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@test.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(true))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    @DisplayName("Ошибка бизнес-логики в сервисе пробрасывается наружу (в реальном контейнере — 500)")
    void register_serviceThrows_exceptionPropagates() {
        doThrow(new RuntimeException("Пользователь с таким email уже существует"))
                .when(authService).registration(any());

        // В приложении нет @RestControllerAdvice: MockMvc не эмулирует error-диспетчеризацию
        // контейнера на /error, поэтому исключение всплывает как ServletException.
        // HTTP-семантика 500 проверена в AuthFlowIntegrationTest на реальном сервере.
        assertThatThrownBy(() -> mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"user@test.com","fullName":"Test User",
                                 "password":"password123","confirmPassword":"password123"}
                                """)))
                .isInstanceOf(jakarta.servlet.ServletException.class)
                .rootCause()
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Пользователь с таким email уже существует");
    }
}
