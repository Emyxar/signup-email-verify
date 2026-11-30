package ru.emyxar.signup.email.verify.services;

import ru.emyxar.signup.email.verify.dto.RedisMailDto;

import java.util.Map;

public interface MailService {
    void send(String emailTo, String subject, String htmlContent, RedisMailDto mailDto);
}
