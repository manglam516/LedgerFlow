package com.ledgerflow.admin;

import com.ledgerflow.user.Role;

import java.time.Instant;
import java.util.UUID;

record AdminUserResponse(UUID id, String name, String email, Role role, Instant createdAt) {
}
