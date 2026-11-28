package com.ledgerflow.auth;

import com.ledgerflow.user.UserResponse;

public record TokenResponse(String accessToken, String tokenType, long expiresIn, UserResponse user) {
    @Override
    public String toString() {
        return "TokenResponse";
    }
}
