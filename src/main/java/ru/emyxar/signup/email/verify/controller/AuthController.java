package ru.emyxar.signup.email.verify.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import ru.emyxar.signup.email.verify.api.DefaultApi;
import ru.emyxar.signup.email.verify.model.ApiRegisterConfirmV1Response;
import ru.emyxar.signup.email.verify.model.ApiRegisterResendV1Response;
import ru.emyxar.signup.email.verify.model.ApiRegisterV1Response;
import ru.emyxar.signup.email.verify.model.RegisterConfirmV1Request;
import ru.emyxar.signup.email.verify.model.RegisterResendV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Request;
import ru.emyxar.signup.email.verify.services.AuthService;

import java.time.OffsetDateTime;

@RestController
@RequiredArgsConstructor
public class AuthController implements DefaultApi {

    private final AuthService authService;

    @Override
    public ResponseEntity<ApiRegisterV1Response> v1RegistrationApi(RegisterV1Request registerV1Request) {
        var response = authService.registration(registerV1Request);
        var apiResponse = new ApiRegisterV1Response().status(true).data(response).timestamp(OffsetDateTime.now());
        return ResponseEntity.ok(apiResponse);
    }

    @Override
    public ResponseEntity<ApiRegisterConfirmV1Response> v1RegistrationConfirmApi(RegisterConfirmV1Request registerConfirmV1Request) {
        authService.registrationConfirm(registerConfirmV1Request);
        var apiResponse = new ApiRegisterConfirmV1Response().status(true).timestamp(OffsetDateTime.now());
        return ResponseEntity.ok(apiResponse);
    }

    @Override
    public ResponseEntity<ApiRegisterResendV1Response> v1RegistrationResendApi(RegisterResendV1Request registerResendV1Request) {
        authService.registrationResend(registerResendV1Request);
        var apiResponse = new ApiRegisterResendV1Response().status(true).timestamp(OffsetDateTime.now());
        return ResponseEntity.ok(apiResponse);
    }
}
