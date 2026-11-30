package ru.emyxar.signup.email.verify.dto;

public record RedisMailDto(String key, String value, Long ttl) { }
