package com.ledgerflow.auth;

import com.ledgerflow.user.User;
import com.ledgerflow.user.UserRepository;
import com.ledgerflow.user.UserResponse;
import com.ledgerflow.wallet.WalletService;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Service
class AuthService {
    private final UserRepository users;
    private final WalletService wallets;
    private final PasswordEncoder passwords;
    private final RefreshSessionService sessions;
    private final String dummyHash;

    AuthService(UserRepository users, WalletService wallets, PasswordEncoder passwords, RefreshSessionService sessions) {
        this.users = users;
        this.wallets = wallets;
        this.passwords = passwords;
        this.sessions = sessions;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        validatePassword(request.password());
        if (request.name().indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid name");
        }
        var user = new User(request.name(), request.email(), passwords.encode(request.password()));
        try {
            // Flush the user insert first so duplicate email failures can be translated here.
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            if (exception.getCause() instanceof ConstraintViolationException violation
                    && "23505".equals(violation.getSQLState())
                    && "users_email_unique".equals(violation.getConstraintName())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered");
            }
            throw exception;
        }
        wallets.provision(user.getId());
        return UserResponse.from(user);
    }

    RefreshSessionService.Issued login(LoginRequest request, String previous) {
        validatePassword(request.password());
        User user = users.findByEmail(request.email()).orElse(null);
        String hash = user == null ? dummyHash : user.getPasswordHash();
        if (!passwords.matches(request.password(), hash) || user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        return sessions.open(user, previous);
    }

    private static void validatePassword(String password) {
        if (password.indexOf(0) >= 0 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid password format");
        }
    }
}
