package ru.emyxar.signup.email.verify.repositories;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import ru.emyxar.signup.email.verify.entities.UserEntity;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class UserRepositoryIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestEntityManager entityManager;

    private static UserEntity user(String email, String fullName) {
        UserEntity user = new UserEntity();
        user.setEmail(email);
        user.setFullName(fullName);
        user.setPassword("password123");
        user.setActive(false);
        return user;
    }

    @Test
    @DisplayName("Сохранённый пользователь читается из БД со всеми полями")
    void save_persistsAllFields() {
        UserEntity saved = userRepository.saveAndFlush(user("user@test.com", "Test User"));
        entityManager.clear();

        UserEntity found = entityManager.find(UserEntity.class, saved.getId());

        assertThat(found).isNotNull();
        assertThat(found.getEmail()).isEqualTo("user@test.com");
        assertThat(found.getFullName()).isEqualTo("Test User");
        assertThat(found.getPassword()).isEqualTo("password123");
        assertThat(found.isActive()).isFalse();
        assertThat(found.getId()).isNotNull();
    }

    @Test
    @DisplayName("findByEmail находит пользователя и возвращает empty для неизвестного email")
    void findByEmail_foundAndNotFound() {
        userRepository.saveAndFlush(user("known@test.com", "Known User"));

        Optional<UserEntity> found = userRepository.findByEmail("known@test.com");
        Optional<UserEntity> missing = userRepository.findByEmail("unknown@test.com");

        assertThat(found).isPresent();
        assertThat(found.get().getFullName()).isEqualTo("Known User");
        assertThat(missing).isEmpty();
    }

    @Test
    @DisplayName("existsUserByEmail: true для существующего, false для нового email")
    void existsUserByEmail_trueAndFalse() {
        userRepository.saveAndFlush(user("exists@test.com", "Existing User"));

        assertThat(userRepository.existsUserByEmail("exists@test.com")).isTrue();
        assertThat(userRepository.existsUserByEmail("new@test.com")).isFalse();
    }

    @Test
    @DisplayName("Уникальный индекс по email: дубликат отклоняется БД")
    void duplicateEmail_violatesUniqueConstraint() {
        userRepository.saveAndFlush(user("dup@test.com", "First"));

        assertThatThrownBy(() -> {
            userRepository.saveAndFlush(user("dup@test.com", "Second"));
            entityManager.flush();
        }).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Активация пользователя сохраняется в БД")
    void activateUser_persistsFlag() {
        UserEntity user = userRepository.saveAndFlush(user("activate@test.com", "User"));

        user.setActive(true);
        userRepository.saveAndFlush(user);
        entityManager.clear();

        assertThat(userRepository.findByEmail("activate@test.com"))
                .get()
                .extracting(UserEntity::isActive)
                .isEqualTo(true);
    }
}
