package com.ledgerflow.user;

import com.ledgerflow.PostgresIntegrationTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class UserRepositoryTests extends PostgresIntegrationTest {

    @Autowired
    private UserRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void savesAndReloadsUserByEmail() {
        String email = testEmail();
        User saved = repository.saveAndFlush(new User("Alice", email, "test-only-hash"));
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isEqualTo(saved.getCreatedAt());

        entityManager.clear();

        User reloaded = repository.findByEmail(email).orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(saved.getId());
        assertThat(reloaded.getName()).isEqualTo("Alice");
        assertThat(reloaded.getEmail()).isEqualTo(email);
        assertThat(reloaded.getRole()).isEqualTo(Role.USER);
        assertThat(reloaded.getCreatedAt()).isEqualTo(saved.getCreatedAt());
        assertThat(reloaded.getUpdatedAt()).isEqualTo(saved.getUpdatedAt());
    }

    @Test
    void checksWhetherEmailExists() {
        String email = testEmail();
        assertThat(repository.findByEmail(email)).isEmpty();
        assertThat(repository.existsByEmail(email)).isFalse();

        repository.saveAndFlush(new User("Alice", email, "test-only-hash"));

        assertThat(repository.existsByEmail(email)).isTrue();
    }

    @Test
    void rejectsDuplicateEmail() {
        String email = testEmail();
        repository.saveAndFlush(new User("Alice", email, "test-only-hash"));

        assertThatThrownBy(() ->
                repository.saveAndFlush(new User("Bob", email, "test-only-hash")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasCauseInstanceOf(org.hibernate.exception.ConstraintViolationException.class)
                .cause()
                .extracting(error -> ((org.hibernate.exception.ConstraintViolationException) error)
                        .getConstraintName())
                .isEqualTo("users_email_unique");
    }

    private static String testEmail() {
        return UUID.randomUUID() + "@example.test";
    }
}
