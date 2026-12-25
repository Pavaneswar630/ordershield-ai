package com.ordershield.saga.domain;

public record UserAccount(
        String id,
        String email,
        String passwordHash,
        String fullName,
        UserRole role
) {
}
