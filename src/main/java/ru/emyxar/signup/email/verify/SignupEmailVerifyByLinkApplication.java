package ru.emyxar.signup.email.verify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@EnableAsync
@SpringBootApplication
public class SignupEmailVerifyByLinkApplication {

	public static void main(String[] args) {
		SpringApplication.run(SignupEmailVerifyByLinkApplication.class, args);
	}

}
