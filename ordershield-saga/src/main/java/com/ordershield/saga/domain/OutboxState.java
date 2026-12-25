package com.ordershield.saga.domain;

public enum OutboxState {
    PENDING,
    PROCESSING,
    PUBLISHED,
    DEAD_LETTER
}
