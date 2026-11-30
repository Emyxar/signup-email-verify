package ru.emyxar.signup.email.verify.services;

import ru.emyxar.signup.email.verify.model.RegisterConfirmV1Request;
import ru.emyxar.signup.email.verify.model.RegisterResendV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Request;
import ru.emyxar.signup.email.verify.model.RegisterV1Response;

public interface AuthService {
    RegisterV1Response registration(RegisterV1Request request);
    void registrationConfirm(RegisterConfirmV1Request request);
    void registrationResend(RegisterResendV1Request request);
}
