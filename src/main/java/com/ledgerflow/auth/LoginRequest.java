package com.ledgerflow.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(max = 72) String password
) {
    public LoginRequest {
        email = RegisterRequest.normalizeEmail(email);
    }

    @Override
    public String toString() {
        return "LoginRequest";
    }
}
